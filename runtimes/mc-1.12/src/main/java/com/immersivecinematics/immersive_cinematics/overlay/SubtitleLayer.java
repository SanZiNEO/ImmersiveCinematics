package com.immersivecinematics.immersive_cinematics.overlay;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.renderer.GlStateManager;
import org.lwjgl.opengl.GL11;

/**
 * 字幕覆盖层 —— 在屏幕上渲染文字。
 *
 * 统一参数：
 * x/y = 窗口归一化位置（0~1）—— 文字块（未缩放基准矩形）的中心，0.5 = 窗口正中；
 * anchor_x/anchor_y = 缩放绕点（元素自身归一化；0.5 = 绕文字块中心缩放）；
 * scale_x/scale_y = 相对素材原始像素尺寸的倍数（文本层素材 = font_scale 下的文字块像素）；
 * font_scale = 字号倍数（1.0 = 原版 9px，矩阵缩放实现，同 MC title 机制），决定文字块像素尺寸；
 * opacity = 透明度（0~1）。
 *
 * 基准尺寸 B = 文字块像素（font_scale 下）× k（k = 分辨率转义，见
 * {@link CanvasTransform#resolutionEscape}）；几何框与绘制尺寸同乘 k。几何全程在浮点比例域解算
 * （{@link CanvasTransform#element}），只在绘制那一步落到像素。
 */
public class SubtitleLayer implements OverlayLayer {

    /** 层归属（不透明 token = 建层方的播放实例引用）；{@code null} = 无主层。本层无渐出动画，归属只供实例退场兜底清理 */
    private final Object owner;

    private String text = "";
    /** 字段初值 0：未被关键帧驱动 = 不可见（脚本缺省 opacity = 1.0，由 OverlayTrackPlayer 补齐） */
    private float opacity = 0f;
    /** 窗口归一化位置（0~1，文字块中心） */
    private float x = CanvasTransform.DEFAULT_POSITION;
    private float y = CanvasTransform.DEFAULT_POSITION;
    /** 缩放绕点（元素自身归一化） */
    private float anchorX = CanvasTransform.DEFAULT_ANCHOR;
    private float anchorY = CanvasTransform.DEFAULT_ANCHOR;
    /** 字号倍数（1.0 = 原版 9px，矩阵缩放实现，同 MC title 机制） */
    private float fontScale = 1f;
    /** 相对文字块像素（font_scale 下）的缩放倍数（1.0 = 基准字号原尺寸） */
    private float scaleX = CanvasTransform.DEFAULT_SCALE;
    private float scaleY = CanvasTransform.DEFAULT_SCALE;
    /** 编辑基准分辨率（像素，k 的分子口径）：缺省 1920×1080，由 OverlayTrackPlayer 送入 */
    private float baseWidth = CanvasTransform.DEFAULT_BASE_WIDTH;
    private float baseHeight = CanvasTransform.DEFAULT_BASE_HEIGHT;
    private int zIndex = CanvasTransform.DEFAULT_Z_INDEX;

    public SubtitleLayer(Object owner) {
        this.owner = owner;
    }

    @Override
    public Object owner() {
        return owner;
    }

    @Override
    public void render(ScaledResolution resolution, int screenWidth, int screenHeight) {
        if (opacity <= 0.001f || text == null || text.isEmpty()) return;

        int alpha = (int) (opacity * 255);
        // ⚠️ MC 透明度补全坑（Font.renderString）：drawString 传入的颜色若 alpha 高 6 位为 0
        // （即 alpha 0~3，透明度 < 1.6%），会被 MC 视为"未指定 alpha"并强制补成 0xFF（完全不透明）——
        // 0x00FFFFFF → 0xFFFFFFFF，低透明度文字反而以满透明度渲染。
        // 规避：alpha < 4 时肉眼本不可见，直接跳过渲染（不要用 alpha=1~3 的"几乎透明"颜色走 Font）。
        // 注意：仅 Font.drawString 系列有此补全；ImageLayer 走纹理混合（GPU 混合）不受影响。
        // 未来实现任何走 Font 的 fade/文字动画时都必须避开该区间。
        if (alpha < 4) return;
        int color = (alpha << 24) | 0x00FFFFFF;

        FontRenderer font = Minecraft.getMinecraft().fontRenderer;
        String[] lines = text.split("\n", -1);
        int lineHeight = font.FONT_HEIGHT;

        // Compute total text block dimensions for anchor
        int maxLineWidth = 0;
        for (String line : lines) {
            int w = font.getStringWidth(line);
            if (w > maxLineWidth) maxLineWidth = w;
        }
        int totalHeight = lines.length * lineHeight;

        // 分辨率转义 k：在绘制空间（GUI 缩放空间）直接算 min(空间宽/W基, 空间高/H基)；退化 → 本帧不绘制
        float k = CanvasTransform.resolutionEscape(baseWidth, baseHeight, screenWidth, screenHeight);
        if (k <= 0f) return;

        // 元素框：基准 = 文字块像素（font_scale 下）× k；位置 = 窗口百分比（基准矩形中心），缩放绕 anchor
        CanvasTransform.Rect box = CanvasTransform.element(x, y, anchorX, anchorY,
                maxLineWidth * fontScale * k, totalHeight * fontScale * k,
                scaleX, scaleY, screenWidth, screenHeight);
        if (box.width() <= 0f || box.height() <= 0f) return;

        // 亚像素平滑：modelview 浮点平移（drawString 只收像素坐标，直接传整数会量化成阶梯移动）
        // 字号缩放：两级合成一次矩阵——fontScale（原版 title 同款矩阵缩放）× scaleX/Y（素材倍数）× k（分辨率转义）；
        // k 必须与元素框同乘，否则锚点 / 位置错位
        boolean prevBlend = GL11.glIsEnabled(GL11.GL_BLEND);
        boolean prevTexture = GL11.glIsEnabled(GL11.GL_TEXTURE_2D);
        boolean prevAlphaTest = GL11.glIsEnabled(GL11.GL_ALPHA_TEST);
        try {
            GlStateManager.enableBlend();
            GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                    GL11.GL_ONE, GL11.GL_ZERO);
            GlStateManager.enableTexture2D();
            GlStateManager.matrixMode(GL11.GL_MODELVIEW);
            GlStateManager.pushMatrix();
            try {
                GlStateManager.translate(box.x(), box.y(), 0.0F);
                GlStateManager.scale(fontScale * scaleX * k, fontScale * scaleY * k, 1.0F);
                for (int i = 0; i < lines.length; i++) {
                    font.drawString(lines[i], 0.0F, (float) (i * lineHeight), color, false);
                }
            } finally {
                GlStateManager.popMatrix();
            }
        } finally {
            if (prevTexture) GlStateManager.enableTexture2D(); else GlStateManager.disableTexture2D();
            if (prevBlend) GlStateManager.enableBlend(); else GlStateManager.disableBlend();
            if (prevAlphaTest) GlStateManager.enableAlpha(); else GlStateManager.disableAlpha();
        }
    }

    @Override
    public boolean isVisible() {
        return opacity > 0.001f;
    }

    /** 诊断用：当前字段不透明度，不参与渲染取值。 */
    @Override
    public float opacityForLog() {
        return opacity;
    }

    @Override
    public int getZIndex() {
        return zIndex;
    }

    @Override
    public void reset() {
        text = "";
        opacity = 0f;
        fontScale = 1f;
        scaleX = CanvasTransform.DEFAULT_SCALE;
        scaleY = CanvasTransform.DEFAULT_SCALE;
    }

    public void setText(String text) {
        this.text = text != null ? text : "";
    }

    public void setOpacity(float opacity) {
        this.opacity = opacity;
    }

    /** 设置窗口归一化位置（0~1，文字块中心） */
    public void setPosition(float x, float y) {
        this.x = x;
        this.y = y;
    }

    /** 设置缩放绕点（元素自身归一化，0.5 = 绕文字块中心缩放） */
    public void setAnchor(float anchorX, float anchorY) {
        this.anchorX = anchorX;
        this.anchorY = anchorY;
    }

    /** 设置字号倍数（1.0 = 原版 9px；矩阵缩放实现，同 MC title 机制） */
    public void setFontScale(float fontScale) {
        this.fontScale = fontScale;
    }

    /** 设置相对文字块像素（font_scale 下）的缩放倍数（1.0 = 基准字号原尺寸） */
    public void setScale(float scaleX, float scaleY) {
        this.scaleX = scaleX;
        this.scaleY = scaleY;
    }

    /** 设置编辑基准分辨率（像素）：k 的 W基/H基，≤ 0 = 退化（本层不绘制） */
    public void setBaseResolution(float width, float height) {
        this.baseWidth = width;
        this.baseHeight = height;
    }

    public void setZIndex(int zIndex) {
        this.zIndex = zIndex;
    }
}
