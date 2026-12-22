package com.immersivecinematics.immersive_cinematics.media.video;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 视频元数据快照（由 ffprobe 探测得到）。
 *
 * 1.12.2 / Java 8：原 record 改为不可变类，访问器签名保持
 * {@code path()} / {@code width()} / {@code height()} / {@code fps()} /
 * {@code durationSeconds()} / {@code hasAudio()}。
 *
 * @param path            视频文件路径
 * @param width           源视频像素宽（> 0）
 * @param height          源视频像素高（> 0）
 * @param fps             平均帧率（> 0；探测不出时回落 25）
 * @param durationSeconds 时长秒数；未知为 0
 * @param hasAudio        是否含至少一条音频流
 */
public final class VideoMetadata {

    private final Path path;
    private final int width;
    private final int height;
    private final double fps;
    private final double durationSeconds;
    private final boolean hasAudio;

    public VideoMetadata(Path path, int width, int height, double fps,
                         double durationSeconds, boolean hasAudio) {
        this.path = path;
        this.width = width;
        this.height = height;
        this.fps = fps;
        this.durationSeconds = durationSeconds;
        this.hasAudio = hasAudio;
    }

    /** 视频文件路径。 */
    public Path path() {
        return path;
    }

    /** 源视频像素宽（> 0）。 */
    public int width() {
        return width;
    }

    /** 源视频像素高（> 0）。 */
    public int height() {
        return height;
    }

    /** 平均帧率（> 0；探测不出时回落 25）。 */
    public double fps() {
        return fps;
    }

    /** 时长秒数；未知为 0。 */
    public double durationSeconds() {
        return durationSeconds;
    }

    /** 是否含至少一条音频流。 */
    public boolean hasAudio() {
        return hasAudio;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof VideoMetadata)) {
            return false;
        }
        VideoMetadata that = (VideoMetadata) other;
        return width == that.width
                && height == that.height
                && Double.compare(fps, that.fps) == 0
                && Double.compare(durationSeconds, that.durationSeconds) == 0
                && hasAudio == that.hasAudio
                && Objects.equals(path, that.path);
    }

    @Override
    public int hashCode() {
        return Objects.hash(path, width, height, fps, durationSeconds, hasAudio);
    }

    @Override
    public String toString() {
        return "VideoMetadata[path=" + path + ", width=" + width + ", height=" + height
                + ", fps=" + fps + ", durationSeconds=" + durationSeconds + ", hasAudio=" + hasAudio + "]";
    }
}
