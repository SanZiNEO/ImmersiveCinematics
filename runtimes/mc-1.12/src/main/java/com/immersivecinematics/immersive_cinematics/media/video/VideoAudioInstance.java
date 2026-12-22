package com.immersivecinematics.immersive_cinematics.media.video;

import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.audio.SoundHandler;
import net.minecraft.client.audio.SoundManager;
import paulscode.sound.SoundSystem;
import paulscode.sound.SoundSystemConfig;
import paulscode.sound.SoundSystemException;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 视频音轨实例：交给原版声音系统（1.12.2 为 Paulscode {@code SoundSystem}）播放，
 * PCM 来自外部 ffmpeg（{@link ProcessPcmStream}）。
 *
 * <p>1.12.2 适配：原版 1.12.2 没有 1.20+ 的 SoundEngine 自定义流接口（{@code AudioStream} /
 * {@code CustomStreamProvider}），也没有 {@code AbstractTickableSoundInstance}。这里改为直接向
 * 原版 {@link SoundManager} 内部的 Paulscode {@code SoundSystem} 提交流式源：注册自定义 PCM
 * {@link ProcessPcmStream.PcmCodec}，用 {@code newStreamingSource} 播放 ffmpeg 解码出的 PCM。
 * {@code SoundSystem} 是原版私有字段，按字段类型反射读取（不依赖混淆后的字段名）。</p>
 *
 * 与 AUDIO 轨的 {@code CinematicAudioInstance} 互不影响：本类固定主音量（source 音量 1.0，
 * 只受原版 MASTER 音量控制）、相对听者、无衰减，不参与脚本音量 / 淡入 / 空间化。
 * 每次 seek / 循环由 {@link VideoAudioTrack} 停掉旧实例并新建，因此本实例不可复用、无状态。
 *
 * 线程边界：构造与 {@link #play()} / {@link #stop()} 均在渲染线程调用；PCM 读取由
 * {@link ProcessPcmStream} 的后台 daemon 线程与原版 SoundSystem 流线程完成。
 */
public final class VideoAudioInstance {

    private static final String LOG_CATEGORY = "VideoAudio";
    private static final long LOG_INTERVAL_MS = 60_000L;

    /** 流式源名称唯一化：同名会覆盖原版 SoundSystem 里的其它源。 */
    private static final AtomicLong NEXT_SOURCE_ID = new AtomicLong();

    private static final Object CODEC_LOCK = new Object();
    private static volatile boolean codecRegistered;

    private final String sourceName;
    private final Path path;
    private final double startSeconds;

    private ProcessPcmStream stream;
    private boolean submitted;
    private boolean stopped;

    /**
     * @param path         视频文件路径（原样传给 ffmpeg）
     * @param startSeconds 起播位置（秒，负数按 0 处理）
     */
    public VideoAudioInstance(Path path, double startSeconds) {
        if (path == null) {
            throw new IllegalArgumentException("path == null");
        }
        this.path = path;
        this.startSeconds = Double.isFinite(startSeconds) ? Math.max(0.0, startSeconds) : 0.0;
        this.sourceName = "icvideo_" + NEXT_SOURCE_ID.incrementAndGet()
                + "_" + Integer.toHexString(System.identityHashCode(this));
    }

    /**
     * 启动 ffmpeg 音轨解码并交给原版声音系统流式播放（幂等；停止后无效）。
     *
     * <p>原版声音系统不可用（启动早期 / 无声音设备）或解码器注册失败时不抛异常，
     * 只限频告警，画面播放不受影响。</p>
     */
    public void play() {
        if (stopped || submitted) {
            return;
        }
        SoundSystem system = soundSystem();
        if (system == null) {
            ErrorLog.warnRateLimited(LOG_CATEGORY, "video-sound-system", LOG_INTERVAL_MS,
                    "原版声音系统不可用，视频音轨无法播放：" + path);
            return;
        }
        if (!ensureCodec()) {
            ErrorLog.warnRateLimited(LOG_CATEGORY, "video-codec", LOG_INTERVAL_MS,
                    "注册视频音轨 PCM 解码器失败，视频音轨无法播放：" + path);
            return;
        }

        ProcessPcmStream pcm = new ProcessPcmStream(path, startSeconds);
        stream = pcm;
        ProcessPcmStream.register(sourceName, pcm);
        try {
            URL url = new URL("file", null, ProcessPcmStream.urlPath(sourceName));
            // priority=true：视频音轨只有一条，避免被原版流式通道上限回收；
            // 相对听者、无衰减、音量 1.0（MASTER 音量由 SoundSystem 统一施加）。
            system.newStreamingSource(true, sourceName, url, sourceName + ".pcm", false,
                    0.0F, 0.0F, 0.0F, SoundSystemConfig.ATTENUATION_NONE, 1.0F);
            system.setVolume(sourceName, 1.0F);
            system.play(sourceName);
            submitted = true;
        } catch (MalformedURLException e) {
            ProcessPcmStream.unregister(sourceName);
            stream = null;
            pcm.close();
            ErrorLog.warnRateLimited(LOG_CATEGORY, "video-url:" + path, LOG_INTERVAL_MS,
                    "构造视频音轨地址失败：" + path + " — " + e);
        }
    }

    /** 幂等停止：关闭 ffmpeg 进程并移除原版声音系统中的流式源。 */
    public void stop() {
        if (stopped) {
            return;
        }
        stopped = true;
        ProcessPcmStream pcm = stream;
        stream = null;
        ProcessPcmStream.unregister(sourceName);
        if (pcm != null) {
            pcm.close();
        }
        if (submitted) {
            SoundSystem system = soundSystem();
            if (system != null) {
                system.stop(sourceName);
                system.removeSource(sourceName);
            }
        }
    }

    /** 向原版 Paulscode SoundSystem 注册 PCM 解码器（进程内一次）。 */
    private static boolean ensureCodec() {
        if (codecRegistered) {
            return true;
        }
        synchronized (CODEC_LOCK) {
            if (codecRegistered) {
                return true;
            }
            try {
                SoundSystemConfig.setCodec("pcm", ProcessPcmStream.PcmCodec.class);
                codecRegistered = true;
                return true;
            } catch (SoundSystemException e) {
                ErrorLog.warnRateLimited(LOG_CATEGORY, "video-codec-register", LOG_INTERVAL_MS,
                        "注册 PCM 音频解码器失败：" + e);
                return false;
            }
        }
    }

    /**
     * 取原版 {@link SoundManager} 内部的 {@code SoundSystem}。
     *
     * <p>1.12.2 的 {@code SoundHandler#sndManager} 与 {@code SoundManager#sndSystem} 都是私有字段，
     * 按字段类型（{@link SoundManager} / {@link SoundSystem}）反射查找，不依赖混淆后的字段名。
     * 客户端未初始化 / 字段缺失时返回 {@code null}，不抛异常。</p>
     */
    private static SoundSystem soundSystem() {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null) {
                return null;
            }
            SoundHandler handler = mc.getSoundHandler();
            if (handler == null) {
                return null;
            }
            Object manager = readField(handler, SoundHandler.class, SoundManager.class);
            if (manager == null) {
                return null;
            }
            Object system = readField(manager, SoundManager.class, SoundSystem.class);
            return system instanceof SoundSystem ? (SoundSystem) system : null;
        } catch (Throwable t) {
            // 专用服务器 / 极早期初始化 / 字段缺失：视为声音系统不可用
            ErrorLog.warnRateLimited(LOG_CATEGORY, "video-sound-reflect", LOG_INTERVAL_MS,
                    "读取原版声音系统失败：" + t);
            return null;
        }
    }

    /** 按字段类型读取私有实例字段（1.12.2 客户端运行于 Java 8，允许 setAccessible）。 */
    private static Object readField(Object target, Class<?> owner, Class<?> valueType)
            throws IllegalAccessException {
        for (Field field : owner.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            if (valueType.isAssignableFrom(field.getType())) {
                field.setAccessible(true);
                return field.get(target);
            }
        }
        return null;
    }
}
