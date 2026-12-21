package com.immersivecinematics.immersive_cinematics.overlay;

import com.immersivecinematics.immersive_cinematics.util.GifAnimation;
import com.immersivecinematics.immersive_cinematics.util.TextureLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 图片覆盖层 —— 在屏幕上渲染一张纹理。
 *
 * 统一参数：
 * x/y = 窗口归一化位置（0~1，未缩放基准矩形的中心，0.5 = 窗口正中）；
 * anchor_x/anchor_y = 缩放绕点（元素自身归一化，0.5 = 绕元素中心缩放）；
 * scale_x/scale_y = 相对素材原始像素尺寸的倍数（1 = 素材 1:1 像素）；
 * source = {x,y,w,h} 取材（素材归一化，原点 = 素材左上角，越界钳制到素材内）；
 * opacity = 透明度（0~1）。
 *
 * 基准尺寸 B = 裁切后素材像素 × k（k = 分辨率转义，见 {@link CanvasTransform#resolutionEscape}）；
 * 素材恒按元素框铺满（无独立适配参数）。几何全程在浮点比例域解算（{@link CanvasTransform#element}），
 * 只在绘制那一步落到像素。
 */
public class ImageLayer implements OverlayLayer {

    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/Overlay");

    /** 层归属（不透明 token = 建层方的播放实例引用）；{@code null} = 无主层。本层无渐出动画，归属只供实例退场兜底清理 */
    private final Object owner;

    /** 字段初值 0：未被关键帧驱动 = 不可见（脚本缺省 opacity = 1.0，由 OverlayTrackPlayer 补齐） */
    private float opacity = 0f;
    /** 窗口归一化位置（0~1，未缩放基准矩形中心） */
    private float x = CanvasTransform.DEFAULT_POSITION;
    private float y = CanvasTransform.DEFAULT_POSITION;
    /** 缩放绕点（元素自身归一化，0 = 左/上缘，1 = 右/下缘） */
    private float anchorX = CanvasTransform.DEFAULT_ANCHOR;
    private float anchorY = CanvasTransform.DEFAULT_ANCHOR;
    /** 相对素材原始像素尺寸的缩放倍数（1 = 素材 1:1 像素） */
    private float scaleX = CanvasTransform.DEFAULT_SCALE;
    private float scaleY = CanvasTransform.DEFAULT_SCALE;
    /** 取材（素材归一化 0~1）：裁出的子矩形，缺省整幅 */
    private float sourceX = 0f;
    private float sourceY = 0f;
    private float sourceW = 1f;
    private float sourceH = 1f;
    /** 编辑基准分辨率（像素，k 的分子口径）：缺省 1920×1080，由 OverlayTrackPlayer 送入 */
    private float baseWidth = CanvasTransform.DEFAULT_BASE_WIDTH;
    private float baseHeight = CanvasTransform.DEFAULT_BASE_HEIGHT;
    private ResourceLocation texture = null;
    private String fileName = null;
    private GifAnimation gif = null;
    /** 当前全局时间（秒，double：与运行时时间口径一致；GIF 帧索引按 float 取整不影响语义） */
    private double time = 0.0;
    private int zIndex = CanvasTransform.DEFAULT_Z_INDEX;
    /** 诊断：位置日志节流 */
    private long lastPosLog;

    public ImageLayer(Object owner) {
        this.owner = owner;
    }

    @Override
    public Object owner() {
        return owner;
    }

    @Override
    public void render(ScaledResolution resolution, int screenWidth, int screenHeight) {
        if (opacity <= 0.001f || texture == null) return;

        // 帧索引由 GifAnimation 内部按 double 秒取整（帧间隔 ≥ 10ms，取整不影响语义），运行时不窄化
        if (gif != null) gif.update(time);

        int[] texSize = TextureLoader.getTextureSize(fileName);
        if (texSize == null || texSize[0] <= 0 || texSize[1] <= 0) return;
        int texW = texSize[0];
        int texH = texSize[1];

        // 取材：素材归一化 → 纹理像素（越界钳制到素材内），裁出子矩形
        float u0 = clamp01(sourceX);
        float v0 = clamp01(sourceY);
        float srcW = (clamp01(sourceX + sourceW) - u0) * texW;
        float srcH = (clamp01(sourceY + sourceH) - v0) * texH;
        if (srcW <= 0f || srcH <= 0f) return;

        // 元素框：分辨率转义 k + 基准 B = 裁切后素材像素 × k + 缩放绕 anchor（与视频层共用同一套数学）
        ImageGeometry.Rect box = ImageGeometry.compute(x, y, anchorX, anchorY,
                srcW, srcH, scaleX, scaleY, baseWidth, baseHeight, screenWidth, screenHeight);
        if (box.width() <= 0f || box.height() <= 0f) return;

        // 最终绘制：唯一一次落到像素；素材恒按元素框铺满
        int dispW = Math.round(box.width());
        int dispH = Math.round(box.height());
        if (dispW <= 0 || dispH <= 0) return;

        // 诊断：屏幕尺寸 + 图片几何（节流 1s，控制台可见）
        long now = System.currentTimeMillis();
        if (now - lastPosLog >= 1000) {
            lastPosLog = now;
            float k = CanvasTransform.resolutionEscape(baseWidth, baseHeight, screenWidth, screenHeight);
            LOGGER.info("OVERLAY image: screen={}x{} k={} pos=({}, {}) size={}x{} scale=({}, {}) opacity={}",
                    screenWidth, screenHeight, k, box.x(), box.y(), box.width(), box.height(),
                    scaleX, scaleY, opacity);
        }

        // 1.12.2 blit 语义：UV 起点取裁切起点 / 纹理尺寸，UV 终点含截断到整像素的裁切尺寸，
        // 绘制尺寸取 round(元素框宽高)，位置保留元素框浮点坐标（亚像素平滑）。
        float uMin = u0;
        float vMin = v0;
        float uMax = (u0 * texW + (int) srcW) / texW;
        float vMax = (v0 * texH + (int) srcH) / texH;
        float x0 = box.x();
        float y0 = box.y();
        float x1 = x0 + dispW;
        float y1 = y0 + dispH;

        int prevActiveTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        boolean prevBlend = GL11.glIsEnabled(GL11.GL_BLEND);
        boolean prevAlphaTest = GL11.glIsEnabled(GL11.GL_ALPHA_TEST);
        GlStateManager.setActiveTexture(GL13.GL_TEXTURE0);
        boolean prevTexture = GL11.glIsEnabled(GL11.GL_TEXTURE_2D);
        try {
            GlStateManager.enableBlend();
            GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                    GL11.GL_ONE, GL11.GL_ZERO);
            GlStateManager.enableTexture2D();
            if (prevAlphaTest) GlStateManager.disableAlpha();
            Minecraft.getMinecraft().getTextureManager().bindTexture(texture);
            GlStateManager.color(1.0F, 1.0F, 1.0F, opacity);

            Tessellator tessellator = Tessellator.getInstance();
            BufferBuilder buffer = tessellator.getBuffer();
            buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX);
            buffer.pos(x0, y1, 0.0).tex(uMin, vMax).endVertex();
            buffer.pos(x1, y1, 0.0).tex(uMax, vMax).endVertex();
            buffer.pos(x1, y0, 0.0).tex(uMax, vMin).endVertex();
            buffer.pos(x0, y0, 0.0).tex(uMin, vMin).endVertex();
            tessellator.draw();

            GlStateManager.color(1.0F, 1.0F, 1.0F, 1.0F);
        } finally {
            if (prevTexture) GlStateManager.enableTexture2D(); else GlStateManager.disableTexture2D();
            GlStateManager.setActiveTexture(prevActiveTexture);
            if (prevBlend) GlStateManager.enableBlend(); else GlStateManager.disableBlend();
            if (prevAlphaTest) GlStateManager.enableAlpha(); else GlStateManager.disableAlpha();
        }
    }

    private static float clamp01(float value) {
        return value < 0f ? 0f : (value > 1f ? 1f : value);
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
        opacity = 0f;
        texture = null;
        gif = null;
    }

    public void setTexture(String fileName, ResourceLocation texture) {
        this.fileName = fileName;
        this.texture = texture;
        this.gif = TextureLoader.getGif(fileName);
    }

    /** 设置当前片段局部时间（秒），GIF 层据此计算帧索引；调用方时间按 double 传入（float 存储侧自动宽化）。 */
    @Override
    public void setTime(double localTime) {
        this.time = localTime;
    }

    public void setOpacity(float opacity) {
        this.opacity = opacity;
    }

    /** 设置窗口归一化位置（0~1，未缩放基准矩形中心） */
    public void setPosition(float x, float y) {
        this.x = x;
        this.y = y;
    }

    /** 设置缩放绕点（元素自身归一化，0.5 = 绕元素中心缩放） */
    public void setAnchor(float anchorX, float anchorY) {
        this.anchorX = anchorX;
        this.anchorY = anchorY;
    }

    /** 设置相对素材原始像素尺寸的缩放倍数（1 = 素材 1:1 像素） */
    public void setScale(float scaleX, float scaleY) {
        this.scaleX = scaleX;
        this.scaleY = scaleY;
    }

    /** 设置取材（素材归一化 0~1，裁出子矩形）：缺省 {0, 0, 1, 1} 整幅 */
    public void setSource(float x, float y, float width, float height) {
        this.sourceX = x;
        this.sourceY = y;
        this.sourceW = width;
        this.sourceH = height;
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
