package com.immersivecinematics.immersive_cinematics.overlay;

import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderType;
import org.joml.Matrix4f;

/**
 * 画幅层（letterbox）—— 上下或左右黑边。
 *
 * 画幅层无素材、铺满窗口，故 x/y/anchor/scale 对它不生效；opacity 有效（黑边整体透明度，
 * 见 {@link #setOpacity}）。黑边由窗口尺寸与目标画幅比（{@code aspect_ratio}）决定，不乘 k
 * （分辨率转义只作用于有素材的层）。
 *
 * 按目标画幅比与窗口宽高比的关系画一种黑边（两者相等时一条不画）：
 * 目标画幅比更宽（如 2.35:1 电影黑边）→ 上下黑边，{@code contentHeight = 窗口宽 / ratio < 窗口高}；
 * 目标画幅比更窄（如 16:9 窗口设 1.0）→ 左右黑边（pillarbox），{@code contentWidth = 窗口高 · ratio}。
 *
 * z = 0（最底层；唯一写死 z 的内置层，不在脚本 {@code z_index} 口径内）。
 * 每个 LETTERBOX 轨道各持一层（构造时 {@code addLayer}、{@code onStop} 移除），多实例互不覆盖。
 */
public class LetterboxLayer implements OverlayLayer {

    private static final int Z_INDEX = 0;

    /** 渐出时长（秒，double：与真实帧间隔累加，避免固定帧长下的舍入累积）——内部常量速率，不做脚本字段 */
    private static final double FADE_OUT_SECONDS = 0.5;

    /** 层归属（不透明 token = 建层方的播放实例引用）；{@code null} = 无主层 */
    private final Object owner;

    private float targetAspectRatio = 0.0f;
    /** 黑边不透明度（0~1）：默认 1 = 纯黑边 */
    private float opacity = 1f;
    /** 渐出进度（秒）；{@code <0} = 未在渐出 */
    private double fadeOutElapsed = -1.0;

    public LetterboxLayer(Object owner) {
        this.owner = owner;
    }

    @Override
    public Object owner() {
        return owner;
    }

    @Override
    public void render(GuiGraphics guiGraphics, int screenWidth, int screenHeight) {
        if (targetAspectRatio <= 0f) return;
        int alpha = (int) (opacity * fadeOutFactor() * 255);
        if (alpha <= 0) return;

        Window window = Minecraft.getInstance().getWindow();
        double guiScale = window.getGuiScale();
        if (guiScale <= 0.0) guiScale = 1.0;
        int widthPhys = window.getWidth();
        int heightPhys = window.getHeight();
        if (widthPhys <= 0 || heightPhys <= 0) return;

        // GUI 投影使用帧缓冲尺寸除以缩放倍率；传入的 GUI 尺寸已向上取整。
        double widthGui = widthPhys / guiScale;
        double heightGui = heightPhys / guiScale;
        double contentHeight = widthGui / targetAspectRatio;
        if (contentHeight < heightGui) {
            renderBars(guiGraphics, true, (float) widthGui, heightPhys,
                    (heightGui - contentHeight) / 2.0, guiScale, alpha);
        } else if (contentHeight > heightGui) {
            double contentWidth = heightGui * targetAspectRatio;
            renderBars(guiGraphics, false, (float) heightGui, widthPhys,
                    (widthGui - contentWidth) / 2.0, guiScale, alpha);
        }
    }

    private static void renderBars(GuiGraphics guiGraphics, boolean horizontal, float crossSize,
                                   int screenPhys, double barGui, double guiScale, int alpha) {
        double barPhys = Math.max(0.0, Math.min(barGui * guiScale, screenPhys / 2.0));
        int fullPhys = (int) Math.floor(barPhys);
        double frac = barPhys - fullPhys;
        // 只剩一个中心像素时，两侧合并覆盖率并只画一次，避免重复叠加透明度。
        boolean sharedCenter = screenPhys - 2 * fullPhys == 1;
        int edgeAlpha = (int) Math.round(alpha * (sharedCenter ? 2.0 * frac : frac));
        if (fullPhys == 0 && edgeAlpha == 0) return;

        float nearInner = (float) (fullPhys / guiScale);
        float farInner = (float) ((screenPhys - fullPhys) / guiScale);
        Matrix4f pose = guiGraphics.pose().last().pose();
        VertexConsumer buffer = guiGraphics.bufferSource().getBuffer(RenderType.gui());
        if (fullPhys > 0) {
            fillBar(buffer, pose, horizontal, crossSize, 0.0f, nearInner, alpha);
            fillBar(buffer, pose, horizontal, crossSize, farInner, (float) (screenPhys / guiScale), alpha);
        }
        if (edgeAlpha > 0) {
            fillBar(buffer, pose, horizontal, crossSize, nearInner, (float) ((fullPhys + 1) / guiScale), edgeAlpha);
            if (!sharedCenter) {
                fillBar(buffer, pose, horizontal, crossSize,
                        (float) ((screenPhys - fullPhys - 1) / guiScale), farInner, edgeAlpha);
            }
        }
        // 与 GuiGraphics.fill 一样通过 flush 提交 GUI 批次，保持覆盖层绘制顺序。
        guiGraphics.flush();
    }

    private static void fillBar(VertexConsumer buffer, Matrix4f pose, boolean horizontal, float crossSize,
                                float start, float end, int alpha) {
        float minX = horizontal ? 0.0f : start;
        float minY = horizontal ? start : 0.0f;
        float maxX = horizontal ? crossSize : end;
        float maxY = horizontal ? end : crossSize;
        // GuiGraphics.fill 顶点顺序：右下、右上、左上、左下；颜色为黑色 RGBA。
        buffer.vertex(pose, maxX, maxY, 0.0f).color(0, 0, 0, alpha).endVertex();
        buffer.vertex(pose, maxX, minY, 0.0f).color(0, 0, 0, alpha).endVertex();
        buffer.vertex(pose, minX, minY, 0.0f).color(0, 0, 0, alpha).endVertex();
        buffer.vertex(pose, minX, maxY, 0.0f).color(0, 0, 0, alpha).endVertex();
    }

    @Override
    public boolean isVisible() {
        return targetAspectRatio > 0f && opacity * fadeOutFactor() > 0.001f;
    }

    /** 诊断用：当前字段不透明度（不含渐出系数），不参与渲染取值。 */
    @Override
    public float opacityForLog() {
        return opacity;
    }

    @Override
    public int getZIndex() {
        return Z_INDEX;
    }

    @Override
    public void reset() {
        targetAspectRatio = 0f;
        opacity = 1f;
        fadeOutElapsed = -1.0;
    }

    @Override
    public void tick(double deltaTime) {
        if (!isAnimating()) return;
        fadeOutElapsed = Math.min(FADE_OUT_SECONDS, fadeOutElapsed + deltaTime);
    }

    /** 启动渐出：黑边整体 alpha 从当前值线性降到 0（画幅比不动）；重复调用幂等。 */
    @Override
    public void startFadeOut() {
        if (fadeOutElapsed >= 0.0) return;
        fadeOutElapsed = 0.0;
    }

    /** 渐出中（未启动 / 已走完 = false → 帧驱动随即硬停本实例）。 */
    @Override
    public boolean isAnimating() {
        return fadeOutElapsed >= 0.0 && fadeOutElapsed < FADE_OUT_SECONDS;
    }

    /** 渐出系数（1 → 0）；未在渐出时恒为 1。系数在 double 上算，只在落到 alpha 时收成整数。 */
    private double fadeOutFactor() {
        if (fadeOutElapsed < 0.0) return 1.0;
        return 1.0 - Math.min(1.0, fadeOutElapsed / FADE_OUT_SECONDS);
    }

    public void setAspectRatio(float ratio) {
        this.targetAspectRatio = ratio;
    }

    /** 设置黑边不透明度（0~1，默认 1）：黑边整体（上下 / 左右）的 alpha */
    public void setOpacity(float opacity) {
        this.opacity = opacity;
    }
}
