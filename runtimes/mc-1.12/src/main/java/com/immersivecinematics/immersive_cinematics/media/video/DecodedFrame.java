package com.immersivecinematics.immersive_cinematics.media.video;

import java.util.Objects;

/**
 * 一帧解码结果。
 *
 * 像素格式固定 RGBA8，{@code rgba.length == decodeWidth * decodeHeight * 4}；
 * 行序自顶向下（第 0 行 = 画面顶部），可直接作为 OpenGL 纹理上传源（上传由上层负责）。
 *
 * 1.12.2 / Java 8：原 record 改为不可变类，访问器签名保持 {@code index()} / {@code rgba()}。
 *
 * @param index 全局帧号：{@code round(localTimeSeconds * fps) + 本轮第 n 帧}
 * @param rgba  RGBA8 像素缓冲（每帧独立数组，调用方可安全持有）
 */
public final class DecodedFrame {

    private final long index;
    private final byte[] rgba;

    public DecodedFrame(long index, byte[] rgba) {
        this.index = index;
        this.rgba = rgba;
    }

    /** 全局帧号：{@code round(localTimeSeconds * fps) + 本轮第 n 帧}。 */
    public long index() {
        return index;
    }

    /** RGBA8 像素缓冲（每帧独立数组，调用方可安全持有）。 */
    public byte[] rgba() {
        return rgba;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof DecodedFrame)) {
            return false;
        }
        DecodedFrame that = (DecodedFrame) other;
        return index == that.index && Objects.equals(rgba, that.rgba);
    }

    @Override
    public int hashCode() {
        return Objects.hash(index, rgba);
    }

    @Override
    public String toString() {
        return "DecodedFrame[index=" + index + ", rgbaBytes=" + (rgba == null ? "null" : rgba.length) + "]";
    }
}
