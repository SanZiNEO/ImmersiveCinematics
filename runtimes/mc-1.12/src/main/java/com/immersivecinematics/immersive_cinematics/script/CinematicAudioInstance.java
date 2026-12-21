package com.immersivecinematics.immersive_cinematics.script;

import com.immersivecinematics.immersive_cinematics.media.audio.AudioAssetException;
import com.immersivecinematics.immersive_cinematics.media.audio.VorbisAudioAssets;
import com.immersivecinematics.immersive_cinematics.media.audio.VorbisAudioStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.AbstractSoundInstance;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.resources.sounds.TickableSoundInstance;
import net.minecraft.client.audio.SoundHandler;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.SoundBufferLibrary;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.SoundCategory;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.valueproviders.ConstantFloat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sound.sampled.AudioFormat;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * AUDIO 轨道实例：由原版 SoundEngine 统一管理空间 / 衰减 / 分类音量 / 单声道暂停。
 *
 * <p><b>文件音源</b>：先用 {@link #prepare(Path)} 在渲染线程外转成「可直接流式读取的 Vorbis」，
 * 再由渲染线程调用 {@link #submit(SoundManager, PreparedAudio)} 提交；{@link #getStream} 直接流式
 * 读取 Vorbis，不再整段解码 PCM。</p>
 *
 * <p><b>minecraft 音源</b>：保留原构造调用与基线合成 {@link Sound} 入口，不经过 FFmpeg；构造后以
 * {@code submit(manager, null)} 提交，{@code resolve} 返回合成 {@link WeighedSoundEvents}，
 * {@code getStream} 直接按原始 resource path 交还原版 {@link SoundBufferLibrary} 流式读取。</p>
 *
 * <p>生命周期：{@link #submit} 每实例最多一次且停止后不生效；{@link #pause()} / {@link #resume()}
 * 通过同包 {@link CinematicAudioChannels} 只操作本实例精确的声道；{@link #stop()} 幂等、永久关闭
 * 实例并精确停止自己的提交。准备 future 的取舍（未终止、未暂停、仍属本轮）由调用方负责。</p>
 */
public class CinematicAudioInstance extends AbstractSoundInstance
        implements TickableSoundInstance, CustomStreamProvider {

    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/Audio");

    private static final ByteBuffer EMPTY_BUFFER = ByteBuffer.allocateDirect(0);
    private static final AudioStream EMPTY_STREAM = new AudioStream() {
        private final AudioFormat format = new AudioFormat(48_000f, 16, 2, true, false);

        @Override
        public AudioFormat getFormat() {
            return format;
        }

        @Override
        public ByteBuffer read(int size) {
            return EMPTY_BUFFER;
        }

        @Override
        public void close() {
        }
    };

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

    private volatile boolean valid = true;
    private volatile boolean submitted;
    private volatile boolean started;
    private volatile boolean paused;
    private volatile boolean stopped;

    private volatile PreparedAudio prepared;
    private volatile SoundHandler manager;
    private volatile float duration;

    /**
     * 建立实例（不读文件、不解码；准备与提交分两步）。
     *
     * @param fileName   文件名（{@code sourceType=minecraft} 时为资源 id，否则为资源目录下的相对路径）
     * @param sourceType {@code "minecraft"} = 原版资源包 OGG，其余 = 本地文件
     * @param loop       是否循环
     * @param pitch      音调倍率（1 = 原值）
     * @param category   声音分类（分类音量 / 静音随原版走）
     */
    public CinematicAudioInstance(String fileName, String sourceType, boolean loop, float pitch,
                                  SoundCategory category) {
        super(SoundEvent.createVariableRangeEvent(new ResourceLocation(
                        "immersive_cinematics",
                        "audio_" + Integer.toHexString(Objects.hash(fileName, sourceType)))),
                category, SoundInstance.createUnseededRandom());
        this.fileName = Objects.requireNonNull(fileName, "fileName");
        this.minecraftSource = "minecraft".equals(sourceType);
        this.pitch = pitch;
        this.looping = loop;
        this.volume = 1.0f;
        this.relative = false;
        this.attenuation = SoundInstance.Attenuation.LINEAR;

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
     * 提交到原版 SoundEngine（渲染线程；每实例最多一次，停止后不生效）。
     *
     * @param manager  原版 SoundManager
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
            // 原版直读资源路径：缺少资源时在提交阶段给出具体素材错误，而不是静默空流。
            Minecraft minecraft = Minecraft.getMinecraft();
            boolean missing = minecraft == null;
            if (!missing) {
                try {
                    missing = minecraft.getResourceManager().getResource(
                            new ResourceLocation(sourceLocation.getNamespace(), sourceLocation.getPath())) == null;
                } catch (IOException e) {
                    throw new IllegalStateException("Minecraft 音频资源不存在: " + sourceLocation, e);
                }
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

    /** 暂停本实例精确的声道（幂等；尚未提交时只记状态，不会自行起播）。 */
    public void pause() {
        if (stopped || paused) {
            return;
        }
        paused = true;
        SoundHandler current = manager;
        if (started && current != null) {
            CinematicAudioChannels.pause(current, this);
        }
    }

    /** 继续本实例精确的声道（幂等；暂停早于提交时在恢复时起播）。 */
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
        SoundHandler current = manager;
        if (current != null) {
            CinematicAudioChannels.resume(current, this);
        }
    }

    /** 永久关闭实例（幂等）：停止自己的提交，之后 submit / pause / resume 均不再生效。 */
    public void stop() {
        if (stopped) {
            return;
        }
        stopped = true;
        valid = false;
        paused = false;
        SoundHandler current = manager;
        if (current != null) {
            current.stopSound(this);
        }
    }

    private void startPlayback() {
        if (started || stopped || !submitted || paused) {
            return;
        }
        SoundHandler current = manager;
        if (current == null) {
            return;
        }
        started = true;
        current.playSound(this);
    }

    // ===== 原版 SoundEngine 集成 =====

    @Override
    public boolean canPlaySound() {
        return valid && !stopped && submitted;
    }

    @Override
    public boolean canStartSilent() {
        // 淡入从 0 音量开始：原版遇 0 音量会直接跳过播放，必须允许静音启动
        return true;
    }

    public WeighedSoundEvents resolve(SoundHandler manager) {
        // 与基线一致：合成 Sound 声音，不经过 sounds.json / getSoundEvent 的 id→路径变换。
        // minecraft 源的实际资源路径由 getStream 直接交给 SoundBufferLibrary。
        WeighedSoundEvents events = new WeighedSoundEvents(getLocation(), null);
        this.sound = new Sound(getLocation().toString(), ConstantFloat.of(1.0F), ConstantFloat.of(1.0F), 1,
                Sound.Type.FILE, true, false, 16);
        events.addSound(this.sound);
        return events;
    }

    @Override
    public CompletableFuture<AudioStream> getStream(SoundBufferLibrary soundBuffers, Sound sound, boolean looping) {
        if (stopped || !submitted) {
            return CompletableFuture.completedFuture(EMPTY_STREAM);
        }
        if (minecraftSource) {
            // 基线 decodeOggFromMinecraft 直接读取裸资源包 OGG 路径；这里用同一 resource path 流式读取，
            // 不经过 Sound.getPath() 的 "sounds/" + ".ogg" 变换。
            return soundBuffers.getStream(sourceLocation, looping);
        }

        PreparedAudio current = prepared;
        if (current == null || current.vorbisPath() == null) {
            return CompletableFuture.completedFuture(EMPTY_STREAM);
        }
        // 流对象惰性打开：声道在附加前被停止时不会留下文件 / native 句柄。
        return CompletableFuture.completedFuture(new VorbisAudioStream(current.vorbisPath(), looping));
    }

    @Override
    public void tick() {
        // 位置 / 音量由 AUDIO 轨道每帧写入字段，原版自行读取。
    }

    @Override
    public boolean isStopped() {
        return stopped;
    }

    // ===== 元数据与音量 / 位置 =====

    /** 设置音量（0~1，原版据此乘分类音量 / 衰减）。 */
    public void setVolume(float vol) {
        this.volume = vol;
    }

    /** 设置世界坐标位置（空间音源由原版按听者距离衰减）。 */
    public void setPosition(Vec3d pos) {
        this.x = pos.x;
        this.y = pos.y;
        this.z = pos.z;
    }

    /**
     * 设置衰减模式。
     *
     * @param mode     {@code "none"} = 无衰减，其它值 = 线性衰减
     * @param distance 距离参数（当前实现不使用，由原版按音量曲线计算）
     */
    public void setAttenuation(String mode, float distance) {
        this.attenuation = "none".equals(mode)
                ? SoundInstance.Attenuation.NONE
                : SoundInstance.Attenuation.LINEAR;
    }

    /** 设置衰减模式（{@code "none"} = 无衰减，其它值 = 线性衰减）。 */
    public void setAttenuation(String mode) {
        setAttenuation(mode, 16f);
    }

    /** 背景音（music）强制相对听者、无空间性。 */
    public void setRelative(boolean rel) {
        this.relative = rel;
    }

    /** 已提交素材的可知时长（秒）；{@code minecraft} 源或时长未知时为 0。 */
    public float getDuration() {
        return duration;
    }
}
