package com.immersivecinematics.immersive_cinematics.util;

import net.minecraft.client.renderer.texture.DynamicTexture;

import java.util.List;

/**
 * GIF 动图数据：拆帧后持有全部帧的 ARGB 像素与每帧延迟（毫秒）。
 *
 * 1.12.2 适配：1.12 无 {@code NativeImage} / STB，帧像素按 {@code DynamicTexture#getTextureData()}
 * 的 ARGB int[] 布局保存；渲染时按时间计算帧索引，把目标帧写进同一个 DynamicTexture 并上传，显存只占一帧。
 */
public class GifAnimation {

    private final List<int[]> frames;
    private final int[] delays;
    private final int width;
    private final int height;
    private final DynamicTexture texture;
    private int currentFrame = -1;

    public GifAnimation(List<int[]> frames, int[] delays, int width, int height, DynamicTexture texture) {
        this.frames = frames;
        this.delays = delays;
        this.width = width;
        this.height = height;
        this.texture = texture;
    }

    public int getWidth() {
        return width;
    }

    public int getHeight() {
        return height;
    }

    /** 按全局时间推进到对应帧；帧变化时才写像素 + upload */
    public void update(double globalTime) {
        if (frames.isEmpty()) return;
        int frame = frameIndex(globalTime);
        if (frame == currentFrame) return;
        currentFrame = frame;
        int[] source = frames.get(frame);
        int[] target = texture.getTextureData();
        if (target != null) {
            System.arraycopy(source, 0, target, 0, Math.min(source.length, target.length));
            texture.updateDynamicTexture();
        }
    }

    private int frameIndex(double globalTime) {
        if (frames.size() <= 1) return 0;
        long total = 0;
        for (int delay : delays) total += Math.max(1, delay);
        long t = (long)(globalTime * 1000.0) % total;
        long acc = 0;
        for (int i = 0; i < frames.size(); i++) {
            acc += Math.max(1, delays[i]);
            if (t < acc) return i;
        }
        return frames.size() - 1;
    }

    public void close() {
        frames.clear();
        texture.deleteGlTexture();
    }
}
