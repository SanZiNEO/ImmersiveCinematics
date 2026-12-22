package com.immersivecinematics.immersive_cinematics.script;

import com.immersivecinematics.immersive_cinematics.media.audio.AudioAssetException;
import com.immersivecinematics.immersive_cinematics.media.audio.VorbisAudioAssets;
import com.immersivecinematics.immersive_cinematics.media.audio.VorbisAudioStream;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.audio.SoundHandler;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.SoundCategory;
import net.minecraft.util.math.Vec3d;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import paulscode.sound.ICodec;
import paulscode.sound.ListenerData;
import paulscode.sound.SoundBuffer;
import paulscode.sound.SoundSystem;
import paulscode.sound.SoundSystemConfig;
import paulscode.sound.SoundSystemException;

import javax.sound.sampled.AudioFormat;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

/**
 * AUDIO 轨道实例：1.12.2 由原版 Paulscode {@code SoundSystem} 管理空间 / 衰减 / 单声道暂停，
 * 分类音量与 Master 音量由本类按原版 {@code GameSettings} 折算。
 *
 * <p><b>文件音源</b>：先用 {@link #prepare(Path)} 在渲染线程外转成「可直接流式读取的 Vorbis」，
 * 渲染线程调用 {@link #submit(SoundHandler, PreparedAudio)} 后经 {@link #sourceName} 提交为
 * SoundSystem 流式源；URL 指向准备后的 Vorbis 文件，标识以 {@code .icvorbis} 结尾，
 * 由注册的 {@link VorbisPcmCodec} 直接读取 {@link VorbisAudioStream} 推流解码。</p>
 *
 * <p><b>minecraft 音源</b>：不经过 FFmpeg；提交前确认资源存在，流式源 URL 直接打开资源管理器
 * 中的原始 resource path OGG，标识以 {@code .ogg} 结尾交还原版 {@code CodecJOrbis} 播放。</p>
 *
 * <p>生命周期：{@link #submit(SoundHandler, PreparedAudio)} 每实例最多一次且停止后不生效；
 * {@link #pause()} / {@link #resume()} 只操作本实例自己的 SoundSystem 源（不暂停全局声音引擎）；
 * {@link #stop()} 幂等、永久关闭实例并移除自己的流式源。循环通过 SoundSystem 流式源的循环标记
 * 实现：EOF 时由原版流线程重新打开解码器。</p>
 */
public class CinematicAudioInstance implements CustomStreamProvider {

    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/Audio");

    private static final String LOG_CATEGORY = "Audio";
    private static final long WARN_INTERVAL_MS = 60_000L;
    private static final String VORBIS_EXTENSION = "icvorbis";
    private static final String VORBIS_IDENTIFIER_SUFFIX = "." + VORBIS_EXTENSION;
    private static final float DEFAULT_ATTENUATION_DISTANCE = 16.0f;

    /** 流式源名称唯一化：同名会在 SoundSystem 中覆盖其它源。 */
    private static final AtomicLong NEXT_SOURCE_ID = new AtomicLong();

    private static final Object CODEC_LOCK = new Object();
    private static volatile boolean vorbisCodecRegistered;

    /** 公开准备结果：Vorbis 路径 + 可知的正实际时长（不可知为 {@link Double#NaN}）。 */
    public static final class PreparedAudio {
        private final Path vorbisPath;
        private final double durationSeconds;

        public PreparedAudio(Path vorbisPath, double durationSeconds) {
            this.vorbisPath = vorbisPath;
            this.durationSeconds = durationSeconds;
        }

        public Path vorbisPath() {
            return vorbisPath;
        }

        public double durationSeconds() {
            return durationSeconds;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof PreparedAudio)) {
                return false;
            }
            PreparedAudio that = (PreparedAudio) other;
            return Double.compare(durationSeconds, that.durationSeconds) == 0
                    && Objects.equals(vorbisPath, that.vorbisPath);
        }

        @Override
        public int hashCode() {
            return Objects.hash(vorbisPath, durationSeconds);
        }

        @Override
        public String toString() {
            return "PreparedAudio[vorbisPath=" + vorbisPath + ", durationSeconds=" + durationSeconds + "]";
        }
    }

    private final String fileName;
    private final boolean minecraftSource;
    private final ResourceLocation sourceLocation;
    private final SoundCategory category;
    private final boolean loop;
    private final float pitch;
    private final String sourceName;

    private volatile boolean submitted;
    private volatile boolean started;
    private volatile boolean paused;
    private volatile boolean stopped;

    private volatile PreparedAudio prepared;
    private volatile SoundHandler manager;
    private volatile SoundSystem system;
    private volatile float duration;

    private volatile float volume = 1.0f;
    private volatile float x;
    private volatile float y;
    private volatile float z;
    private volatile boolean relative;
    private volatile int attenuationModel = SoundSystemConfig.ATTENUATION_LINEAR;
    private volatile float attenuationDistance = DEFAULT_ATTENUATION_DISTANCE;

    /** 已下发给 SoundSystem 的等效参数（渲染线程串行更新，用于跳过多余命令）。 */
    private float appliedVolume = Float.NaN;
    private float appliedX = Float.NaN;
    private float appliedY = Float.NaN;
    private float appliedZ = Float.NaN;

    /**
     * 建立实例（不读文件、不解码；准备与提交分两步）。
     *
     * @param fileName   文件名（{@code sourceType=minecraft} 时为资源 id，否则为资源目录下的相对路径）
     * @param sourceType {@code "minecraft"} = 原版资源包 OGG，其余 = 本地文件
     * @param loop       是否循环
     * @param pitch      音调倍率（1 = 原值，按原版 SoundSystem 范围钳制到 0.5~2.0）
     * @param category   声音分类（分类音量 / 静音按原版 GameSettings 走）
     */
    public CinematicAudioInstance(String fileName, String sourceType, boolean loop, float pitch,
                                  SoundCategory category) {
        this.fileName = Objects.requireNonNull(fileName, "fileName");
        this.category = Objects.requireNonNull(category, "category");
        this.minecraftSource = "minecraft".equals(sourceType);
        this.loop = loop;
        this.pitch = clampPitch(pitch);
        this.sourceName = "icaudio_" + NEXT_SOURCE_ID.incrementAndGet()
                + "_" + Integer.toHexString(System.identityHashCode(this));

        ResourceLocation location = null;
        if (this.minecraftSource) {
            try {
                location = new ResourceLocation(fileName);
            } catch (RuntimeException e) {
                throw new RuntimeException("Minecraft 音频 id 无效: " + fileName, e);
            }
        }
        this.sourceLocation = location;

        if (!fileName.chars().allMatch(c -> c < 128)) {
            LOGGER.warn("音频文件名包含非 ASCII 字符: {} — Windows 下可能无法读取，建议使用英文命名", fileName);
        }
    }

    /**
     * 在渲染线程外准备文件音源：源本身为 Vorbis 直接返回源路径，其余格式由 FFmpeg 转成 Vorbis 缓存。
     *
     * @param source 文件音源
     * @return 成功 = 可直接流式读取的 Vorbis；失败 = {@link AudioAssetException} 异常完成
     */
    public static CompletableFuture<PreparedAudio> prepare(Path source) {
        return VorbisAudioAssets.prepare(source)
                .thenApply(prepared -> new PreparedAudio(prepared.path(), prepared.durationSeconds()));
    }

    // ===== 生命周期 =====

    /**
     * 提交到原版声音系统（渲染线程；每实例最多一次，停止后不生效）。
     *
     * @param manager  原版 SoundHandler（用于定位内部 SoundSystem）
     * @param prepared 文件音源的准备结果；{@code source=minecraft} 时为 {@code null}
     */
    public void submit(SoundHandler manager, PreparedAudio prepared) {
        if (manager == null) {
            throw new IllegalArgumentException("SoundHandler == null");
        }
        if (stopped || submitted) {
            return;
        }
        if (minecraftSource) {
            if (prepared != null) {
                throw new IllegalArgumentException("source=minecraft 不接受 PreparedAudio: " + fileName);
            }
            // 原版直读资源路径：缺少资源时在提交阶段给出具体素材错误，而不是静默无声音。
            Minecraft minecraft = Minecraft.getMinecraft();
            if (minecraft == null) {
                throw new IllegalStateException("Minecraft 音频资源不存在: " + sourceLocation);
            }
            boolean missing;
            try {
                missing = minecraft.getResourceManager().getResource(
                        new ResourceLocation(sourceLocation.getNamespace(), sourceLocation.getPath())) == null;
            } catch (IOException e) {
                throw new IllegalStateException("Minecraft 音频资源不存在: " + sourceLocation, e);
            }
            if (missing) {
                throw new IllegalStateException("Minecraft 音频资源不存在: " + sourceLocation);
            }
        } else {
            if (prepared == null) {
                throw new IllegalArgumentException("文件音源缺少 PreparedAudio: " + fileName);
            }
            if (prepared.vorbisPath() == null) {
                throw new IllegalArgumentException("PreparedAudio.vorbisPath == null: " + fileName);
            }
            this.prepared = prepared;
            double seconds = prepared.durationSeconds();
            this.duration = Double.isFinite(seconds) && seconds > 0.0 ? (float) seconds : 0f;
        }

        this.manager = manager;
        this.submitted = true;
        if (!paused) {
            startPlayback();
        }
    }

    /** 暂停本实例自己的 SoundSystem 源（幂等；尚未起播时只记状态，不会自行起播）。 */
    public void pause() {
        if (stopped || paused) {
            return;
        }
        paused = true;
        SoundSystem current = system;
        if (started && current != null) {
            current.pause(sourceName);
        }
    }

    /** 继续本实例自己的 SoundSystem 源（幂等；暂停早于提交时在恢复时起播）。 */
    public void resume() {
        if (stopped || !paused) {
            return;
        }
        paused = false;
        if (!submitted) {
            return;
        }
        if (!started) {
            startPlayback();
            return;
        }
        SoundSystem current = system;
        if (current != null) {
            current.play(sourceName);
        }
    }

    /** 永久关闭实例（幂等）：停止并移除自己的流式源，之后 submit / pause / resume 均不再生效。 */
    public void stop() {
        if (stopped) {
            return;
        }
        stopped = true;
        paused = false;
        if (started) {
            started = false;
            SoundSystem current = system;
            if (current != null) {
                current.stop(sourceName);
                current.removeSource(sourceName);
            }
        }
        system = null;
    }

    private void startPlayback() {
        if (started || stopped || !submitted || paused) {
            return;
        }
        SoundHandler currentManager = manager;
        if (currentManager == null) {
            return;
        }
        SoundSystem current = CinematicAudioChannels.soundSystem(currentManager);
        if (current == null) {
            ErrorLog.warnRateLimited(LOG_CATEGORY, "sound-system:" + fileName, WARN_INTERVAL_MS,
                    "原版声音系统不可用，AUDIO 无法播放：" + fileName);
            return;
        }
        if (!minecraftSource && !ensureVorbisCodec()) {
            throw new IllegalStateException("注册 Vorbis 流式解码器失败: " + fileName);
        }

        system = current;
        started = true;
        try {
            current.newStreamingSource(true, sourceName, streamUrl(), streamIdentifier(), loop,
                    x, y, z, attenuationModel, attenuationDistance);
            float initialVolume = effectiveVolume();
            current.setVolume(sourceName, initialVolume);
            appliedVolume = initialVolume;
            current.setPitch(sourceName, pitch);
            appliedX = x;
            appliedY = y;
            appliedZ = z;
            syncPosition(current);
            current.play(sourceName);
        } catch (RuntimeException e) {
            started = false;
            system = null;
            try {
                current.stop(sourceName);
                current.removeSource(sourceName);
            } catch (RuntimeException ignored) {
                // 提交失败的清理不应掩盖原始错误
            }
            throw new IllegalStateException("提交 AUDIO 流式源失败: " + fileName, e);
        }
    }

    private static boolean ensureVorbisCodec() {
        if (vorbisCodecRegistered) {
            return true;
        }
        synchronized (CODEC_LOCK) {
            if (vorbisCodecRegistered) {
                return true;
            }
            try {
                SoundSystemConfig.setCodec(VORBIS_EXTENSION, VorbisPcmCodec.class);
                vorbisCodecRegistered = true;
                return true;
            } catch (SoundSystemException e) {
                LOGGER.error("注册 Vorbis 流式解码器失败", e);
                return false;
            }
        }
    }

    // ===== CustomStreamProvider =====

    @Override
    public URL streamUrl() {
        if (minecraftSource) {
            return resourceUrl(sourceLocation);
        }
        PreparedAudio current = prepared;
        if (current == null || current.vorbisPath() == null) {
            throw new IllegalStateException("文件音源尚未准备: " + fileName);
        }
        try {
            return current.vorbisPath().toUri().toURL();
        } catch (MalformedURLException e) {
            throw new IllegalStateException("文件音源路径无法转成 URL: " + current.vorbisPath(), e);
        }
    }

    @Override
    public String streamIdentifier() {
        return sourceName + (minecraftSource ? ".ogg" : VORBIS_IDENTIFIER_SUFFIX);
    }

    @Override
    public boolean isLooping() {
        return loop;
    }

    private static URL resourceUrl(final ResourceLocation location) {
        try {
            return new URL(null, "icres:" + location.getNamespace() + ":" + location.getPath() + ".ogg",
                    new URLStreamHandler() {
                        @Override
                        protected URLConnection openConnection(URL url) {
                            return new URLConnection(url) {
                                @Override
                                public void connect() {
                                }

                                @Override
                                public InputStream getInputStream() throws IOException {
                                    Minecraft minecraft = Minecraft.getMinecraft();
                                    if (minecraft == null) {
                                        throw new IOException("Minecraft 客户端未初始化");
                                    }
                                    return minecraft.getResourceManager().getResource(location).getInputStream();
                                }
                            };
                        }
                    });
        } catch (MalformedURLException e) {
            throw new IllegalStateException("构造 Minecraft 音频资源 URL 失败: " + location, e);
        }
    }

    // ===== 元数据与音量 / 位置 =====

    /** 设置音量（0~1，提交时乘分类音量；Master 音量由 SoundSystem 统一施加）。 */
    public void setVolume(float vol) {
        this.volume = vol;
        SoundSystem current = system;
        if (started && current != null) {
            float effective = effectiveVolume();
            if (Float.compare(effective, appliedVolume) != 0) {
                current.setVolume(sourceName, effective);
                appliedVolume = effective;
            }
        }
    }

    /** 设置世界坐标位置（空间音源由原版按听者距离衰减）。 */
    public void setPosition(Vec3d pos) {
        Vec3d target = Objects.requireNonNull(pos, "pos");
        this.x = (float) target.x;
        this.y = (float) target.y;
        this.z = (float) target.z;
        SoundSystem current = system;
        if (started && current != null) {
            syncPosition(current);
        }
    }

    /**
     * 设置衰减模式。
     *
     * @param mode     {@code "none"} = 无衰减，其它值 = 线性衰减
     * @param distance 线性衰减距离（{@code <= 0} / 非有限值回落默认 16）
     */
    public void setAttenuation(String mode, float distance) {
        int model = "none".equals(mode)
                ? SoundSystemConfig.ATTENUATION_NONE
                : SoundSystemConfig.ATTENUATION_LINEAR;
        float normalizedDistance = Float.isFinite(distance) && distance > 0.0f
                ? distance
                : DEFAULT_ATTENUATION_DISTANCE;
        boolean changed = model != attenuationModel
                || Float.compare(normalizedDistance, attenuationDistance) != 0;
        this.attenuationModel = model;
        this.attenuationDistance = normalizedDistance;
        SoundSystem current = system;
        if (changed && started && current != null) {
            current.setAttenuation(sourceName, model);
            current.setDistOrRoll(sourceName, normalizedDistance);
        }
    }

    /** 设置衰减模式（{@code "none"} = 无衰减，其它值 = 线性衰减）。 */
    public void setAttenuation(String mode) {
        setAttenuation(mode, DEFAULT_ATTENUATION_DISTANCE);
    }

    /** 背景音（music）强制相对听者、无空间性：位置跟随实际听者，避免方向偏移。 */
    public void setRelative(boolean rel) {
        if (relative == rel) {
            return;
        }
        this.relative = rel;
        SoundSystem current = system;
        if (started && current != null) {
            syncPosition(current);
        }
    }

    /**
     * 同步分类音量 / 相对位置到 SoundSystem（供逐帧驱动；未提交或未起播时无操作）。
     *
     * <p>1.12.2 的 SoundSystem 不会像 1.20 SoundEngine 那样每 tick 回读实例字段；
     * 分类音量变化或听者移动时由本方法（或 {@link #setVolume}/{@link #setPosition}）补发。</p>
     */
    public void tick() {
        SoundSystem current = system;
        if (!started || current == null) {
            return;
        }
        float effective = effectiveVolume();
        if (Float.compare(effective, appliedVolume) != 0) {
            current.setVolume(sourceName, effective);
            appliedVolume = effective;
        }
        syncPosition(current);
    }

    /** 已提交素材的可知时长（秒）；{@code minecraft} 源或时长未知时为 0。 */
    public float getDuration() {
        return duration;
    }

    private float effectiveVolume() {
        float categoryVolume = 1.0f;
        Minecraft minecraft = Minecraft.getMinecraft();
        if (category != SoundCategory.MASTER && minecraft != null && minecraft.gameSettings != null) {
            categoryVolume = minecraft.gameSettings.getSoundLevel(category);
        }
        float effective = volume * categoryVolume;
        if (!(effective > 0.0f)) {
            return 0.0f;
        }
        return effective > 1.0f ? 1.0f : effective;
    }

    private static float clampPitch(float pitch) {
        if (Float.isNaN(pitch)) {
            return 1.0f;
        }
        return Math.max(0.5f, Math.min(2.0f, pitch));
    }

    private void syncPosition(SoundSystem target) {
        float px = x;
        float py = y;
        float pz = z;
        if (relative) {
            try {
                ListenerData listener = target.getListenerData();
                if (listener != null && listener.position != null) {
                    px = listener.position.x;
                    py = listener.position.y;
                    pz = listener.position.z;
                }
            } catch (RuntimeException ignored) {
                // 听者尚未初始化时退回实例坐标，下一帧再同步
            }
        }
        if (Float.compare(px, appliedX) == 0
                && Float.compare(py, appliedY) == 0
                && Float.compare(pz, appliedZ) == 0) {
            return;
        }
        target.setPosition(sourceName, px, py, pz);
        appliedX = px;
        appliedY = py;
        appliedZ = pz;
    }

    /**
     * Vorbis 文件流式源解码器（Paulscode {@link ICodec}）：直接以 {@link VorbisAudioStream}
     * 从准备后的 Vorbis 文件解码 16 位小端 PCM，按 SoundSystem 流线程请求的块大小交付。
     *
     * <p>由 {@code SoundSystemConfig.setCodec("icvorbis", VorbisPcmCodec.class)} 注册，
     * SoundSystem 通过反射无参构造，必须保持 public 与 public 无参构造。{@link #initialize(URL)}
     * 按文件 URL 重新打开流：首次初始化、循环 EOF 后由原版流线程重新初始化均走同一路径。</p>
     */
    public static final class VorbisPcmCodec implements ICodec {

        private VorbisAudioStream stream;
        private AudioFormat format;
        private boolean initialized;
        private boolean endOfStream;
        private boolean reverse;
        private String sourceUrl;

        public VorbisPcmCodec() {
        }

        @Override
        public void reverseByteOrder(boolean reverse) {
            this.reverse = reverse;
        }

        @Override
        public boolean initialize(URL url) {
            cleanup();
            this.endOfStream = false;
            this.sourceUrl = url == null ? null : url.toString();
            if (url == null || !"file".equalsIgnoreCase(url.getProtocol())) {
                return false;
            }
            Path path;
            try {
                URI uri = url.toURI();
                path = Paths.get(uri);
            } catch (URISyntaxException | IllegalArgumentException e) {
                LOGGER.warn("Vorbis 流式源 URL 无效: {}", sourceUrl, e);
                return false;
            }
            VorbisAudioStream opened = new VorbisAudioStream(path, false);
            this.stream = opened;
            this.format = opened.getFormat();
            this.initialized = true;
            return true;
        }

        @Override
        public boolean initialized() {
            return initialized;
        }

        @Override
        public SoundBuffer read() {
            if (!initialized || endOfStream || stream == null) {
                return null;
            }
            int target = SoundSystemConfig.getStreamingBufferSize();
            if (target <= 0) {
                target = 16_384;
            }
            byte[] data = null;
            while (data == null || data.length < target) {
                int requested = target - (data == null ? 0 : data.length);
                ByteBuffer chunk;
                try {
                    chunk = stream.read(requested);
                } catch (IOException | RuntimeException e) {
                    ErrorLog.warnRateLimited(LOG_CATEGORY, "vorbis-read:" + sourceUrl, WARN_INTERVAL_MS,
                            "Vorbis 流读取失败：" + sourceUrl + " — " + e);
                    endOfStream = true;
                    break;
                }
                int available = chunk.remaining();
                if (available <= 0) {
                    // loop=false 的 VorbisAudioStream 返回空缓冲即到达文件尾
                    endOfStream = true;
                    break;
                }
                byte[] part = new byte[available];
                chunk.get(part);
                if (data == null) {
                    data = part;
                } else {
                    byte[] merged = new byte[data.length + available];
                    System.arraycopy(data, 0, merged, 0, data.length);
                    System.arraycopy(part, 0, merged, data.length, available);
                    data = merged;
                }
            }
            if (data == null || data.length == 0) {
                return null;
            }
            if (reverse) {
                reverseSampleBytes(data);
            }
            return new SoundBuffer(data, format);
        }

        @Override
        public SoundBuffer readAll() {
            if (!initialized) {
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            while (!endOfStream) {
                SoundBuffer buffer = read();
                if (buffer == null) {
                    break;
                }
                if (buffer.audioData != null) {
                    out.write(buffer.audioData, 0, buffer.audioData.length);
                }
            }
            byte[] all = out.toByteArray();
            return all.length == 0 ? null : new SoundBuffer(all, format);
        }

        @Override
        public boolean endOfStream() {
            return endOfStream;
        }

        @Override
        public void cleanup() {
            VorbisAudioStream current = stream;
            stream = null;
            initialized = false;
            endOfStream = true;
            format = null;
            if (current != null) {
                try {
                    current.close();
                } catch (IOException e) {
                    LOGGER.warn("关闭 Vorbis 流失败: {}", sourceUrl, e);
                }
            }
        }

        @Override
        public AudioFormat getAudioFormat() {
            return format;
        }

        /** 16 位样本字节序反转（仅在 SoundSystemConfig 要求大端时启用）。 */
        private static void reverseSampleBytes(byte[] data) {
            for (int i = 0; i + 1 < data.length; i += 2) {
                byte tmp = data[i];
                data[i] = data[i + 1];
                data[i + 1] = tmp;
            }
        }
    }
}
