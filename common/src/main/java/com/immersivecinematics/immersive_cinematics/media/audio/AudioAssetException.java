package com.immersivecinematics.immersive_cinematics.media.audio;

import java.nio.file.Path;

/**
 * 音频素材准备失败：带具体素材路径与原因，供调用方在游戏可见处原样展示。
 *
 * <p>只有「可直接流式读取的 Vorbis」才会作为成功结果返回；FFmpeg 缺失、缺少 Vorbis 编码器、
 * 转换失败、缓存残缺/过期都不会降级为静音或空结果，而是以本异常异常完成
 * {@code CinematicAudioInstance.prepare(...)} 的 future。</p>
 */
public final class AudioAssetException extends RuntimeException {

    private final Path source;
    private final String reason;

    public AudioAssetException(Path source, String reason) {
        super(message(source, reason));
        this.source = source;
        this.reason = reason == null ? "未知原因" : reason;
    }

    public AudioAssetException(Path source, String reason, Throwable cause) {
        super(message(source, reason), cause);
        this.source = source;
        this.reason = reason == null ? "未知原因" : reason;
    }

    /** 失败的具体素材；可能为 {@code null}（调用方传入空路径时）。 */
    public Path source() {
        return source;
    }

    /** 失败原因（不含素材路径前缀）。 */
    public String reason() {
        return reason;
    }

    private static String message(Path source, String reason) {
        return "音频素材准备失败：" + (source == null ? "<未知素材>" : source)
                + " — " + (reason == null ? "未知原因" : reason);
    }
}
