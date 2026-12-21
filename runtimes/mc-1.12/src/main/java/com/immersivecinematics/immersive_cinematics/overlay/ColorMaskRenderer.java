package com.immersivecinematics.immersive_cinematics.overlay;

import com.immersivecinematics.immersive_cinematics.script.ColorMaskSpec;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * fade 高级颜色遮罩的 GPU 渲染器。
 *
 * 能力面：纯色 / 多 stops 线性与径向渐变、full / rect / circle 覆盖范围、normal / multiply / screen /
 * soft_light / overlay 五种混合。纯色 + full + normal 不走这里（{@link FadeLayer} 保留
 * 全屏矩形的快路径）；其余形态由 {@code ic_color_mask} core shader 完成。
 *
 * 每个高级 {@link FadeLayer} 持有一个实例；构造只登记共享资源引用计数，GL 资源按需创建。
 * {@link #close()} 释放本层 LUT，并在最后一个实例关闭时释放共享 shader / dummy / scratch。
 * 资源重载由 {@link #invalidate()} 接入：跨线程调用经 Minecraft 调度队列排队到渲染线程，
 * 绝不在 reload 线程直接碰 GL。
 *
 * 1.12.2 适配：没有 {@code ShaderInstance} / {@code RenderSystem} / JOML。着色器由本类直接经 GL20 从
 * {@code assets/minecraft/shaders/core/ic_color_mask.{vsh,fsh}} 读取、编译、链接；矩阵以列主序
 * 直接上传（投影 0..W, H..0；模型视图 translate(0, 0, -2000)）；全屏四边用客户端顶点数组 + {@code glDrawArrays}
 * 提交，属性位置绑定 Position = 0 / UV0 = 1；主 framebuffer 与 scratch 使用 1.12 的 {@link Framebuffer} /
 * {@link OpenGlHelper}。传入的 screenWidth / screenHeight 为 GUI 缩放空间尺寸，与 GUI 投影口径一致。
 *
 * 绘制状态契约：入口先保存随后需要改动 / 读取的所有 GL 状态；所有改动都在 finally 还原。
 * 主 framebuffer 的 alpha 始终不写（colorMask 关 alpha）。非 normal 先把主 framebuffer 复制到同尺寸 scratch
 * （{@code glBlitFramebuffer}，同像素、不翻 y），shader 用 {@code texelFetch} 精确读取 base，不会同时读写同一纹理。
 */
public final class ColorMaskRenderer {

    /** core shader 名：{@code assets/minecraft/shaders/core/ic_color_mask.{vsh,fsh}}。 */
    private static final String SHADER_NAME = "ic_color_mask";

    /** 顶点属性位置：与 1.21 版 {@code ic_color_mask.json} 的 attributes 顺序一致。 */
    private static final int ATTRIB_POSITION = 0;
    private static final int ATTRIB_UV = 1;

    /** 渐变 LUT 宽度（端点对齐：t=0 → texel 0，t=1 → texel 1023）。 */
    private static final int LUT_SIZE = 1024;

    private static final int SHAPE_FULL = 0;
    private static final int SHAPE_RECT = 1;
    private static final int SHAPE_CIRCLE = 2;

    private static final int GRADIENT_NONE = 0;
    private static final int GRADIENT_LINEAR = 1;
    private static final int GRADIENT_RADIAL = 2;

    private static final int BLEND_NORMAL = 0;
    private static final int BLEND_MULTIPLY = 1;
    private static final int BLEND_SCREEN = 2;
    private static final int BLEND_SOFT_LIGHT = 3;
    private static final int BLEND_OVERLAY = 4;

    /** 共享 shader 必须提供的 uniform（缺任何一个 = 资源 / JSON 不一致，整层跳过并报错）。 */
    private static final String[] REQUIRED_UNIFORMS = {
            "ModelViewMat", "ProjMat",
            "MaskCenter", "MaskHalfSize", "MaskShape", "MaskRadius",
            "GradientType", "GradientDir", "GradientCenter", "GradientExtent",
            "Color", "Opacity", "BlendMode"
    };

    /** 共享 shader 必须提供的采样器（缺任何一个 = 资源不一致，整层跳过并报错）。 */
    private static final String[] REQUIRED_SAMPLERS = {
            "Sampler0", "GradientLut"
    };

    private final ColorMaskSpec spec;

    private int lutTexture;
    private int lutGeneration = -1;
    private boolean lutFailed;
    private int lutFailedGeneration = -1;
    private volatile boolean closed;

    // ===== 共享 GPU 资源（所有 ColorMaskRenderer 实例共用；最后一个实例关闭 / invalidate 时释放）=====

    private static ShaderProgram shader;
    private static IResourceManager shaderResourceManager;
    private static boolean shaderFailed;
    private static int dummyTexture;

    private static int scratchTexture;
    private static int scratchFramebuffer;
    private static int scratchWidth;
    private static int scratchHeight;

    private static int rendererCount;
    /** 资源代次：invalidate 时 +1；每个 renderer 据此重建自己的 LUT。 */
    private static volatile int generation;

    private static final ByteBuffer LUT_BYTES = ByteBuffer.allocateDirect(LUT_SIZE * 4);
    private static final ByteBuffer DUMMY_BYTES = ByteBuffer.allocateDirect(4);
    /** glGetBooleanv 输出缓冲：LWJGL2 校验容量，按上限 16 分配（只用前 4 字节）。 */
    private static final ByteBuffer MASK_BYTES = ByteBuffer.allocateDirect(16);
    private static final IntBuffer VIEWPORT = BufferUtils.createIntBuffer(16);
    private static final IntBuffer SCISSOR_BOX = BufferUtils.createIntBuffer(16);

    private static final FloatBuffer PROJECTION = BufferUtils.createFloatBuffer(16);
    private static final FloatBuffer MODELVIEW = BufferUtils.createFloatBuffer(16);
    private static final FloatBuffer QUAD_POSITIONS = BufferUtils.createFloatBuffer(12);
    private static final FloatBuffer QUAD_UVS = BufferUtils.createFloatBuffer(8);

    static {
        DUMMY_BYTES.put((byte) 0xFF).put((byte) 0xFF).put((byte) 0xFF).put((byte) 0xFF);
        DUMMY_BYTES.flip();
    }

    public ColorMaskRenderer(ColorMaskSpec spec) {
        this.spec = spec;
        synchronized (ColorMaskRenderer.class) {
            rendererCount++;
        }
    }

    /**
     * 绘制一层高级颜色遮罩（调用方保证 spec / 几何已按当前帧关键帧填好）。
     *
     * @param screenWidth  GUI 缩放空间宽度（像素）
     * @param screenHeight GUI 缩放空间高度（像素）
     * @param color        纯色模式的 0xRRGGBB（渐变模式忽略；由 {@link ColorMaskSpec#rgb(float, float, float)} 采样）
     * @param opacity      有效不透明度（已乘退场系数），0~1
     * @param gradientAngle 线性渐变方向角（度；0 = 向右，90 = 向下）
     */
    public void render(int screenWidth, int screenHeight, ColorMaskSpec spec,
                       int color, float opacity,
                       float maskX, float maskY, float maskW, float maskH, float maskRadius,
                       float gradientAngle, float gradientCenterX, float gradientCenterY, float gradientRadius) {
        if (closed || spec == null || screenWidth <= 0 || screenHeight <= 0) return;
        if (spec != this.spec) {
            reportSkip("传入的 ColorMaskSpec 与建层时不一致（layer=" + this.spec + "）");
            return;
        }
        if (!(opacity > 0f) || !Float.isFinite(opacity)) return;

        int shape = shapeCode(spec.maskShape());
        if (shape < 0) {
            reportSkip("未知 mask_shape '" + spec.maskShape() + "'");
            return;
        }
        int blend = blendCode(spec.blendMode());
        if (blend < 0) {
            reportSkip("未知 blend_mode '" + spec.blendMode() + "'");
            return;
        }

        float w = screenWidth;
        float h = screenHeight;
        float cx;
        float cy;
        float halfW;
        float halfH;
        float radiusPx = 0f;

        if (shape == SHAPE_CIRCLE) {
            if (!finiteNonNegative(maskRadius) || maskRadius <= 0f) return;   // 0 半径 = 不绘制
            radiusPx = maskRadius * Math.min(w, h);                          // 短边比例 → 真圆
            if (!(radiusPx > 0f)) return;
            cx = maskX * w;
            cy = maskY * h;
            if (!Float.isFinite(cx) || !Float.isFinite(cy)) return;
            halfW = radiusPx;
            halfH = radiusPx;
        } else if (shape == SHAPE_RECT) {
            if (!finiteNonNegative(maskW) || !finiteNonNegative(maskH) || maskW <= 0f || maskH <= 0f) return;
            cx = maskX * w;
            cy = maskY * h;
            if (!Float.isFinite(cx) || !Float.isFinite(cy)) return;
            halfW = maskW * w * 0.5f;
            halfH = maskH * h * 0.5f;
        } else {
            cx = w * 0.5f;
            cy = h * 0.5f;
            halfW = w * 0.5f;
            halfH = h * 0.5f;
        }

        // 绘制 quad = 遮罩包围盒 ∩ 窗口（区域外一个像素都不碰）
        float x0 = Math.max(0f, cx - halfW);
        float x1 = Math.min(w, cx + halfW);
        float y0 = Math.max(0f, cy - halfH);
        float y1 = Math.min(h, cy + halfH);
        if (!(x1 > x0) || !(y1 > y0)) return;

        int gradient = GRADIENT_NONE;
        float gradientCx = 0f;
        float gradientCy = 0f;
        float extent = 1f;
        float dirX = 1f;
        float dirY = 0f;
        if (spec.hasGradient()) {
            String gradientType = spec.gradientType();
            if ("radial".equals(gradientType)) {
                gradient = GRADIENT_RADIAL;
            } else if ("linear".equals(gradientType)) {
                gradient = GRADIENT_LINEAR;
            } else {
                reportSkip("未知 gradient type '" + gradientType + "'");
                return;
            }
            gradientCx = gradientCenterX * w;
            gradientCy = gradientCenterY * h;
            if (!Float.isFinite(gradientCx) || !Float.isFinite(gradientCy)) {
                reportSkip("gradient_center 非有限（" + gradientCenterX + ", " + gradientCenterY + "）");
                return;
            }
            if (gradient == GRADIENT_RADIAL) {
                if (!finiteNonNegative(gradientRadius) || gradientRadius <= 0f) {
                    reportSkip("radial gradient_radius 必须 > 0（当前 " + gradientRadius + "）");
                    return;
                }
                extent = gradientRadius * Math.min(w, h);
                if (!(extent > 0f)) return;
            } else {
                if (!Float.isFinite(gradientAngle)) {
                    reportSkip("gradient_angle 非有限（" + gradientAngle + "）");
                    return;
                }
                double radians = Math.toRadians(gradientAngle);
                dirX = (float) Math.cos(radians);
                dirY = (float) Math.sin(radians);
                extent = Math.abs(dirX) * w + Math.abs(dirY) * h;
                if (!(extent > 0f)) return;
            }
            if (!ensureLut()) return;   // LUT 失败已限频报错；整层跳过，不伪造效果
        }

        boolean needsBackdrop = blend != BLEND_NORMAL;

        Minecraft mc = Minecraft.getMinecraft();
        if (!OpenGlHelper.isFramebufferEnabled()) {
            reportSkip("FBO 被禁用，无法绘制高级遮罩（该层不绘制，主画面保持原样）");
            return;
        }
        Framebuffer main = mc.getFramebuffer();
        if (main == null) {
            reportSkip("主 framebuffer 不存在");
            return;
        }
        if (main.framebufferWidth <= 0 || main.framebufferHeight <= 0) return;
        if (!ensureShared()) return;

        // ===== 保存外部 GL / RenderState 状态（所有改动都在 finally 还原）=====
        int prevReadFbo = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int prevDrawFbo = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        VIEWPORT.clear();
        GL11.glGetInteger(GL11.GL_VIEWPORT, VIEWPORT);
        boolean prevScissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        SCISSOR_BOX.clear();
        GL11.glGetInteger(GL11.GL_SCISSOR_BOX, SCISSOR_BOX);
        boolean prevBlend = GL11.glIsEnabled(GL11.GL_BLEND);
        int prevSrcRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
        int prevDstRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        int prevSrcAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
        int prevDstAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
        int prevEqRgb = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_RGB);
        int prevEqAlpha = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_ALPHA);
        boolean prevDepth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        int prevDepthFunc = GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
        boolean prevDepthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        boolean prevAlphaTest = GL11.glIsEnabled(GL11.GL_ALPHA_TEST);
        MASK_BYTES.clear();
        GL11.glGetBoolean(GL11.GL_COLOR_WRITEMASK, MASK_BYTES);
        boolean prevColorR = MASK_BYTES.get(0) != 0;
        boolean prevColorG = MASK_BYTES.get(1) != 0;
        boolean prevColorB = MASK_BYTES.get(2) != 0;
        boolean prevColorA = MASK_BYTES.get(3) != 0;

        int prevActiveTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GlStateManager.setActiveTexture(GL13.GL_TEXTURE0);
        int prevTexture0 = GlStateManager.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GlStateManager.setActiveTexture(GL13.GL_TEXTURE1);
        int prevTexture1 = GlStateManager.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GlStateManager.setActiveTexture(prevActiveTexture);

        int prevProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);

        try {
            main.bindFramebuffer(true);   // 主 framebuffer + 全尺寸 viewport
            GlStateManager.viewport(0, 0, main.framebufferWidth, main.framebufferHeight);   // 与 scratch 像素一一对齐

            if (needsBackdrop) {
                if (!ensureScratch(main.framebufferWidth, main.framebufferHeight)) return;
                OpenGlHelper.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, main.framebufferObject);
                OpenGlHelper.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, scratchFramebuffer);
                GL30.glBlitFramebuffer(0, 0, main.framebufferWidth, main.framebufferHeight,
                        0, 0, scratchWidth, scratchHeight,
                        GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
                main.bindFramebuffer(true);   // blit 后重新绑回主画面
                GlStateManager.viewport(0, 0, main.framebufferWidth, main.framebufferHeight);
            }

            GlStateManager.disableDepth();
            GlStateManager.depthMask(false);
            GlStateManager.colorMask(true, true, true, false);   // 不写主 framebuffer alpha
            if (prevAlphaTest) GlStateManager.disableAlpha();    // alpha test 不得丢弃半透明遮罩
            GlStateManager.enableBlend();
            GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                    GL11.GL_ONE, GL11.GL_ZERO);
            GL20.glBlendEquationSeparate(GL14.GL_FUNC_ADD, GL14.GL_FUNC_ADD);

            fillProjection(PROJECTION, w, h);
            fillModelView(MODELVIEW);

            ShaderProgram activeShader = shader;
            activeShader.use();
            int projLoc = activeShader.uniform("ProjMat");
            if (projLoc >= 0) GL20.glUniformMatrix4(projLoc, false, PROJECTION);
            int modelViewLoc = activeShader.uniform("ModelViewMat");
            if (modelViewLoc >= 0) GL20.glUniformMatrix4(modelViewLoc, false, MODELVIEW);

            set2(activeShader, "MaskCenter", cx, cy);
            set2(activeShader, "MaskHalfSize", halfW, halfH);
            set1(activeShader, "MaskShape", shape);
            set1(activeShader, "MaskRadius", radiusPx);
            set1(activeShader, "GradientType", gradient);
            set2(activeShader, "GradientDir", dirX, dirY);
            set2(activeShader, "GradientCenter", gradientCx, gradientCy);
            set1(activeShader, "GradientExtent", extent);
            set3(activeShader, "Color",
                    ((color >> 16) & 0xFF) / 255.0f,
                    ((color >> 8) & 0xFF) / 255.0f,
                    (color & 0xFF) / 255.0f);
            set1(activeShader, "Opacity", opacity);
            set1(activeShader, "BlendMode", blend);

            int sampler0Unit = activeShader.samplerUnit("Sampler0");
            if (sampler0Unit < 0) sampler0Unit = 0;
            int lutUnit = activeShader.samplerUnit("GradientLut");
            if (lutUnit < 0) lutUnit = 0;
            GlStateManager.setActiveTexture(GL13.GL_TEXTURE0 + sampler0Unit);
            GlStateManager.bindTexture(needsBackdrop ? scratchTexture : dummyTexture);
            GlStateManager.setActiveTexture(GL13.GL_TEXTURE0 + lutUnit);
            GlStateManager.bindTexture(gradient != GRADIENT_NONE ? lutTexture : dummyTexture);

            QUAD_POSITIONS.clear();
            QUAD_POSITIONS.put(x0).put(y1).put(0.0f);   // 左下
            QUAD_POSITIONS.put(x1).put(y1).put(0.0f);   // 右下
            QUAD_POSITIONS.put(x1).put(y0).put(0.0f);   // 右上
            QUAD_POSITIONS.put(x0).put(y0).put(0.0f);   // 左上
            QUAD_POSITIONS.flip();
            QUAD_UVS.clear();
            QUAD_UVS.put(0.0f).put(0.0f);
            QUAD_UVS.put(0.0f).put(0.0f);
            QUAD_UVS.put(0.0f).put(0.0f);
            QUAD_UVS.put(0.0f).put(0.0f);
            QUAD_UVS.flip();

            int prevArrayBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
            try {
                // 客户端数组：必须先解绑 VBO，否则驱动会把缓冲区指针当成 VBO 偏移
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
                GL20.glEnableVertexAttribArray(ATTRIB_POSITION);
                // LWJGL2 的 FloatBuffer 重载隐含 GL_FLOAT
                GL20.glVertexAttribPointer(ATTRIB_POSITION, 3, false, 0, QUAD_POSITIONS);
                GL20.glEnableVertexAttribArray(ATTRIB_UV);
                GL20.glVertexAttribPointer(ATTRIB_UV, 2, false, 0, QUAD_UVS);
                GL11.glDrawArrays(GL11.GL_QUADS, 0, 4);
            } finally {
                GL20.glDisableVertexAttribArray(ATTRIB_POSITION);
                GL20.glDisableVertexAttribArray(ATTRIB_UV);
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, prevArrayBuffer);
            }
        } finally {
            GL20.glUseProgram(prevProgram);

            GlStateManager.setActiveTexture(GL13.GL_TEXTURE0);
            GlStateManager.bindTexture(prevTexture0);
            GlStateManager.setActiveTexture(GL13.GL_TEXTURE1);
            GlStateManager.bindTexture(prevTexture1);
            GlStateManager.setActiveTexture(prevActiveTexture);

            if (prevBlend) {
                GlStateManager.enableBlend();
            } else {
                GlStateManager.disableBlend();
            }
            GlStateManager.tryBlendFuncSeparate(prevSrcRgb, prevDstRgb, prevSrcAlpha, prevDstAlpha);
            GL20.glBlendEquationSeparate(prevEqRgb, prevEqAlpha);

            if (prevDepth) {
                GlStateManager.enableDepth();
            } else {
                GlStateManager.disableDepth();
            }
            GlStateManager.depthFunc(prevDepthFunc);
            GlStateManager.depthMask(prevDepthMask);
            GlStateManager.colorMask(prevColorR, prevColorG, prevColorB, prevColorA);
            if (prevAlphaTest) {
                GlStateManager.enableAlpha();
            } else {
                GlStateManager.disableAlpha();
            }

            if (prevScissor) {
                GL11.glEnable(GL11.GL_SCISSOR_TEST);
            } else {
                GL11.glDisable(GL11.GL_SCISSOR_TEST);
            }
            GL11.glScissor(SCISSOR_BOX.get(0), SCISSOR_BOX.get(1),
                    SCISSOR_BOX.get(2), SCISSOR_BOX.get(3));

            OpenGlHelper.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevReadFbo);
            OpenGlHelper.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDrawFbo);
            GlStateManager.viewport(VIEWPORT.get(0), VIEWPORT.get(1),
                    VIEWPORT.get(2), VIEWPORT.get(3));
        }
    }

    // ===== 生命周期 =====

    /** 释放本层持有的 LUT；最后一个 renderer 关闭时一并释放共享 shader / scratch。幂等。 */
    public void close() {
        if (closed) return;
        closed = true;
        runOnRenderThread(this::closeOnRenderThread);
    }

    private void closeOnRenderThread() {
        releaseLut();
        synchronized (ColorMaskRenderer.class) {
            if (rendererCount > 0) rendererCount--;
            if (rendererCount == 0) releaseShared();
        }
    }

    private void releaseLut() {
        if (lutTexture != 0) {
            GlStateManager.deleteTexture(lutTexture);
            lutTexture = 0;
        }
        lutGeneration = -1;
        lutFailed = false;
        lutFailedGeneration = -1;
    }

    /**
     * 资源重载（F3+T / 资源包切换）入口：递增代次并释放共享 GL 资源。
     *
     * reload listener 可能不在渲染线程 —— 跨线程时经 Minecraft 调度队列排队到渲染线程，绝不当场调用 GL。
     * 存活 renderer 在下一帧按新代次重建 LUT；shader / dummy / scratch 按需重建。
     */
    public static void invalidate() {
        generation++;
        runOnRenderThread(ColorMaskRenderer::releaseShared);
    }

    private static void releaseShared() {
        if (!isOnRenderThread()) {
            runOnRenderThread(ColorMaskRenderer::releaseShared);
            return;
        }
        if (shader != null) {
            ShaderProgram current = shader;
            if (GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM) == current.programId()) {
                GL20.glUseProgram(0);
            }
            current.close();
            shader = null;
        }
        shaderResourceManager = null;
        shaderFailed = false;
        if (dummyTexture != 0) {
            GlStateManager.deleteTexture(dummyTexture);
            dummyTexture = 0;
        }
        destroyScratch();
    }

    /** 惰性加载共享 shader / dummy（渲染线程）。失败只记一次并按资源代次重试。 */
    private static boolean ensureShared() {
        IResourceManager resources = Minecraft.getMinecraft().getResourceManager();
        if (shader != null && shaderResourceManager != resources) {
            // 兜底：reload hook 漏接时也能发现资源管理器已更换
            releaseShared();
        }
        if (shader == null) {
            if (shaderFailed) return false;
            try {
                ShaderProgram instance = new ShaderProgram(resources, SHADER_NAME);
                for (String name : REQUIRED_UNIFORMS) {
                    if (instance.uniform(name) < 0) {
                        instance.close();
                        shaderFailed = true;
                        ErrorLog.logRateLimited("Render", "color-mask-shader", 5000L,
                                "颜色遮罩着色器缺少 uniform '" + name
                                        + "'（检查 assets/minecraft/shaders/core/" + SHADER_NAME + ".*）→ 跳过该层");
                        return false;
                    }
                }
                for (String sampler : REQUIRED_SAMPLERS) {
                    if (instance.samplerUnit(sampler) < 0) {
                        instance.close();
                        shaderFailed = true;
                        ErrorLog.logRateLimited("Render", "color-mask-shader", 5000L,
                                "颜色遮罩着色器缺少采样器 '" + sampler
                                        + "'（检查 assets/minecraft/shaders/core/" + SHADER_NAME + ".*）→ 跳过该层");
                        return false;
                    }
                }
                shader = instance;
                shaderResourceManager = resources;
            } catch (IOException | RuntimeException e) {
                shaderFailed = true;
                ErrorLog.logRateLimited("Render", "color-mask-shader", 5000L,
                        "颜色遮罩着色器加载失败（" + SHADER_NAME + "）→ 跳过该层，不输出伪造 fallback", e);
                return false;
            }
        }
        if (dummyTexture == 0 && !ensureDummy()) return false;
        return true;
    }

    private static boolean ensureDummy() {
        int prevActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GlStateManager.setActiveTexture(GL13.GL_TEXTURE0);
        int prevBinding = GlStateManager.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int texture = 0;
        try {
            texture = GlStateManager.generateTexture();
            if (texture == 0) throw new IllegalStateException("glGenTextures 返回 0");
            GlStateManager.bindTexture(texture);
            DUMMY_BYTES.position(0);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, 1, 1, 0,
                    GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, DUMMY_BYTES);
            GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            dummyTexture = texture;
            return true;
        } catch (RuntimeException e) {
            if (texture != 0) GlStateManager.deleteTexture(texture);
            ErrorLog.logRateLimited("Render", "color-mask-dummy", 5000L,
                    "颜色遮罩 dummy 纹理创建失败 → 跳过该层", e);
            return false;
        } finally {
            GlStateManager.bindTexture(prevBinding);
            GlStateManager.setActiveTexture(prevActive);
        }
    }

    // ===== 渐变 LUT（每个 fade 只建一次；无渐变不建）=====

    private boolean ensureLut() {
        if (lutFailed && lutFailedGeneration == generation) return false;
        if (!spec.hasGradient()) return true;
        if (lutTexture != 0 && lutGeneration == generation) return true;

        releaseLut();
        float[] offsets = spec.stopOffsets();
        int[] colors = spec.stopColors();
        if (offsets.length < 2 || offsets.length != colors.length) {
            lutFailed = true;
            lutFailedGeneration = generation;
            reportSkip("渐变 stops 非法（offsets=" + offsets.length + ", colors=" + colors.length + "）");
            return false;
        }
        float previous = -1.0f;
        for (int i = 0; i < offsets.length; i++) {
            float offset = offsets[i];
            if (!Float.isFinite(offset) || offset < 0.0f || offset > 1.0f || offset <= previous) {
                lutFailed = true;
                lutFailedGeneration = generation;
                reportSkip("渐变 stop offset 非法（index=" + i + ", offset=" + offset + "）");
                return false;
            }
            previous = offset;
        }

        buildLut(offsets, colors);
        return lutTexture != 0;
    }

    private void buildLut(float[] offsets, int[] colors) {
        LUT_BYTES.clear();
        for (int i = 0; i < LUT_SIZE; i++) {
            float t = i / (float) (LUT_SIZE - 1);   // 端点对齐：首 texel = 0、末 texel = 1
            int rgb = sampleStops(offsets, colors, t);
            LUT_BYTES.put((byte) ((rgb >> 16) & 0xFF));
            LUT_BYTES.put((byte) ((rgb >> 8) & 0xFF));
            LUT_BYTES.put((byte) (rgb & 0xFF));
            LUT_BYTES.put((byte) 0xFF);
        }
        LUT_BYTES.flip();

        int prevActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GlStateManager.setActiveTexture(GL13.GL_TEXTURE0);
        int prevBinding = GlStateManager.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int texture = 0;
        try {
            texture = GlStateManager.generateTexture();
            if (texture == 0) throw new IllegalStateException("glGenTextures 返回 0");
            GlStateManager.bindTexture(texture);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, LUT_SIZE, 1, 0,
                    GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, LUT_BYTES);
            GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            lutTexture = texture;
            lutGeneration = generation;
            lutFailed = false;
            lutFailedGeneration = -1;
        } catch (RuntimeException e) {
            if (texture != 0) GlStateManager.deleteTexture(texture);
            lutFailed = true;
            lutFailedGeneration = generation;
            reportSkip("渐变 LUT 上传失败: " + e.getMessage());
        } finally {
            GlStateManager.bindTexture(prevBinding);
            GlStateManager.setActiveTexture(prevActive);
        }
    }

    /** 段内逐 RGB 线性插值；范围外保持端点（stops 已校验严格递增）。 */
    private static int sampleStops(float[] offsets, int[] colors, float t) {
        int last = offsets.length - 1;
        if (t <= offsets[0]) return colors[0];
        if (t >= offsets[last]) return colors[last];

        int lo = 0;
        int hi = last;
        while (lo + 1 < hi) {
            int mid = (lo + hi) >>> 1;
            if (offsets[mid] <= t) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        float span = offsets[hi] - offsets[lo];
        float f = span > 0.0f ? (t - offsets[lo]) / span : 0.0f;
        int c0 = colors[lo];
        int c1 = colors[hi];
        int r = Math.round(((c0 >> 16) & 0xFF) + (((c1 >> 16) & 0xFF) - ((c0 >> 16) & 0xFF)) * f);
        int g = Math.round(((c0 >> 8) & 0xFF) + (((c1 >> 8) & 0xFF) - ((c0 >> 8) & 0xFF)) * f);
        int b = Math.round((c0 & 0xFF) + ((c1 & 0xFF) - (c0 & 0xFF)) * f);
        r = Math.max(0, Math.min(255, r));
        g = Math.max(0, Math.min(255, g));
        b = Math.max(0, Math.min(255, b));
        return (r << 16) | (g << 8) | b;
    }

    // ===== 共享 backdrop scratch（仅非 normal；窗口尺寸变化时重建）=====

    private static boolean ensureScratch(int width, int height) {
        if (scratchFramebuffer > 0 && scratchWidth == width && scratchHeight == height) return true;
        destroyScratch();
        if (width <= 0 || height <= 0) return false;

        int prevActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GlStateManager.setActiveTexture(GL13.GL_TEXTURE0);
        int prevBinding = GlStateManager.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int prevReadFbo = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int prevDrawFbo = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int texture = 0;
        int framebuffer = 0;
        boolean complete = false;
        try {
            texture = GlStateManager.generateTexture();
            if (texture == 0) throw new IllegalStateException("glGenTextures 返回 0");
            GlStateManager.bindTexture(texture);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, width, height, 0,
                    GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
            GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);

            framebuffer = OpenGlHelper.glGenFramebuffers();
            if (framebuffer <= 0) throw new IllegalStateException("glGenFramebuffers 返回 " + framebuffer);
            OpenGlHelper.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
            OpenGlHelper.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                    GL11.GL_TEXTURE_2D, texture, 0);
            complete = OpenGlHelper.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER)
                    == GL30.GL_FRAMEBUFFER_COMPLETE;
            if (complete) {
                scratchTexture = texture;
                scratchFramebuffer = framebuffer;
                scratchWidth = width;
                scratchHeight = height;
                return true;
            }
            reportSkip("backdrop scratch framebuffer 不完整（" + width + "×" + height + "）");
            return false;
        } catch (RuntimeException e) {
            reportSkip("backdrop scratch 创建失败: " + e.getMessage());
            return false;
        } finally {
            if (!complete) {
                if (framebuffer > 0) OpenGlHelper.glDeleteFramebuffers(framebuffer);
                if (texture != 0) GlStateManager.deleteTexture(texture);
            }
            OpenGlHelper.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevReadFbo);
            OpenGlHelper.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDrawFbo);
            GlStateManager.bindTexture(prevBinding);
            GlStateManager.setActiveTexture(prevActive);
        }
    }

    private static void destroyScratch() {
        if (scratchFramebuffer > 0) {
            OpenGlHelper.glDeleteFramebuffers(scratchFramebuffer);
            scratchFramebuffer = 0;
        }
        if (scratchTexture != 0) {
            GlStateManager.deleteTexture(scratchTexture);
            scratchTexture = 0;
        }
        scratchWidth = 0;
        scratchHeight = 0;
    }

    // ===== 小工具 =====

    /** 列主序正交投影：GUI 像素 (0..w, 0..h, y 向下) → NDC，z 与 modelview 的 -2000 平移配套。 */
    private static void fillProjection(FloatBuffer buffer, float width, float height) {
        buffer.clear();
        buffer.put(2.0f / width).put(0.0f).put(0.0f).put(0.0f);
        buffer.put(0.0f).put(-2.0f / height).put(0.0f).put(0.0f);
        buffer.put(0.0f).put(0.0f).put(-2.0f / 2000.0f).put(0.0f);
        buffer.put(-1.0f).put(1.0f).put(-2.0f).put(1.0f);
        buffer.flip();
    }

    /** 列主序模型视图：translate(0, 0, -2000)，与 1.12 GUI 投影的 z 区间配套。 */
    private static void fillModelView(FloatBuffer buffer) {
        buffer.clear();
        buffer.put(1.0f).put(0.0f).put(0.0f).put(0.0f);
        buffer.put(0.0f).put(1.0f).put(0.0f).put(0.0f);
        buffer.put(0.0f).put(0.0f).put(1.0f).put(0.0f);
        buffer.put(0.0f).put(0.0f).put(-2000.0f).put(1.0f);
        buffer.flip();
    }

    private static int shapeCode(String shape) {
        if (shape == null) return -1;
        switch (shape) {
            case "full":
                return SHAPE_FULL;
            case "rect":
                return SHAPE_RECT;
            case "circle":
                return SHAPE_CIRCLE;
            default:
                return -1;
        }
    }

    private static int blendCode(String mode) {
        if (mode == null) return -1;
        switch (mode) {
            case "normal":
                return BLEND_NORMAL;
            case "multiply":
                return BLEND_MULTIPLY;
            case "screen":
                return BLEND_SCREEN;
            case "soft_light":
                return BLEND_SOFT_LIGHT;
            case "overlay":
                return BLEND_OVERLAY;
            default:
                return -1;
        }
    }

    private static boolean finiteNonNegative(float value) {
        return Float.isFinite(value) && value >= 0.0f;
    }

    private static void reportSkip(String message) {
        ErrorLog.logRateLimited("Render", "color-mask-layer", 5000L,
                "颜色遮罩层跳过（该层不绘制，主画面保持原样）：" + message);
    }

    private static void set1(ShaderProgram shader, String name, float value) {
        int location = shader.uniform(name);
        if (location >= 0) GL20.glUniform1f(location, value);
    }

    private static void set2(ShaderProgram shader, String name, float x, float y) {
        int location = shader.uniform(name);
        if (location >= 0) GL20.glUniform2f(location, x, y);
    }

    private static void set3(ShaderProgram shader, String name, float x, float y, float z) {
        int location = shader.uniform(name);
        if (location >= 0) GL20.glUniform3f(location, x, y, z);
    }

    private static boolean isOnRenderThread() {
        Minecraft mc = Minecraft.getMinecraft();
        return mc == null || mc.isCallingFromMinecraftThread();
    }

    private static void runOnRenderThread(Runnable task) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.isCallingFromMinecraftThread()) {
            task.run();
        } else {
            mc.addScheduledTask(task);
        }
    }

    /**
     * 1.12.2 着色器程序封装（LWJGL2 / GL20）：读资源源码 → 编译 → 链接 → 缓存 uniform 位置与采样器单元。
     * 采样器按 {@link #REQUIRED_SAMPLERS} 顺序给存活采样器依次编号，并把编号写进对应 sampler uniform。
     */
    private static final class ShaderProgram {

        private int programId;
        private final Map<String, Integer> uniformCache = new HashMap<>();
        private final Map<String, Integer> samplerUnits = new HashMap<>();

        ShaderProgram(IResourceManager resources, String name) throws IOException {
            String vertexSource = readResource(resources,
                    new ResourceLocation("minecraft", "shaders/core/" + name + ".vsh"));
            String fragmentSource = readResource(resources,
                    new ResourceLocation("minecraft", "shaders/core/" + name + ".fsh"));
            int vertexShader = compileShader(GL20.GL_VERTEX_SHADER, vertexSource);
            int fragmentShader;
            try {
                fragmentShader = compileShader(GL20.GL_FRAGMENT_SHADER, fragmentSource);
            } catch (IOException e) {
                GL20.glDeleteShader(vertexShader);
                throw e;
            }
            int previousProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
            int id = GL20.glCreateProgram();
            if (id == 0) {
                GL20.glDeleteShader(vertexShader);
                GL20.glDeleteShader(fragmentShader);
                throw new IOException("着色器程序创建失败（glCreateProgram 返回 0）：" + name);
            }
            try {
                GL20.glAttachShader(id, vertexShader);
                GL20.glAttachShader(id, fragmentShader);
                GL20.glBindAttribLocation(id, ATTRIB_POSITION, "Position");
                GL20.glBindAttribLocation(id, ATTRIB_UV, "UV0");
                GL30.glBindFragDataLocation(id, 0, "fragColor");
                GL20.glLinkProgram(id);
                if (GL20.glGetProgrami(id, GL20.GL_LINK_STATUS) == 0) {
                    String log = GL20.glGetProgramInfoLog(id, 8192);
                    throw new IOException("着色器链接失败（" + name + "）：" + log);
                }
                GL20.glUseProgram(id);
                int unit = 0;
                for (String sampler : REQUIRED_SAMPLERS) {
                    int location = GL20.glGetUniformLocation(id, sampler);
                    if (location >= 0) {
                        GL20.glUniform1i(location, unit);
                        this.samplerUnits.put(sampler, unit);
                        unit++;
                    }
                }
                this.programId = id;
            } catch (IOException | RuntimeException e) {
                GL20.glUseProgram(previousProgram);
                GL20.glDeleteProgram(id);
                GL20.glDeleteShader(vertexShader);
                GL20.glDeleteShader(fragmentShader);
                throw e;
            }
            GL20.glUseProgram(previousProgram);
            GL20.glDeleteShader(vertexShader);
            GL20.glDeleteShader(fragmentShader);
        }

        /** 读 {@code assets/<namespace>/<path>} 的 UTF-8 文本。 */
        private static String readResource(IResourceManager resources, ResourceLocation location) throws IOException {
            IResource resource = resources.getResource(location);
            try {
                InputStream in = resource.getInputStream();
                try {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buffer = new byte[4096];
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        out.write(buffer, 0, read);
                    }
                    return new String(out.toByteArray(), StandardCharsets.UTF_8);
                } finally {
                    in.close();
                }
            } finally {
                resource.close();
            }
        }

        private static int compileShader(int type, String source) throws IOException {
            int shader = GL20.glCreateShader(type);
            GL20.glShaderSource(shader, source);
            GL20.glCompileShader(shader);
            if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == 0) {
                String log = GL20.glGetShaderInfoLog(shader, 8192);
                GL20.glDeleteShader(shader);
                throw new IOException("着色器编译失败（type=" + type + "）：" + log);
            }
            return shader;
        }

        /** 绑定为当前程序。 */
        void use() {
            GL20.glUseProgram(this.programId);
        }

        int programId() {
            return this.programId;
        }

        /** 该采样器在链接程序里的实际纹理单元；不在程序里 = {@code -1}。 */
        int samplerUnit(String name) {
            Integer unit = this.samplerUnits.get(name);
            return unit != null ? unit : -1;
        }

        /** 缓存查询 uniform 位置；不存在 = {@code -1}。 */
        int uniform(String name) {
            Integer cached = this.uniformCache.get(name);
            if (cached == null) {
                int location = this.programId > 0
                        ? GL20.glGetUniformLocation(this.programId, name)
                        : -1;
                cached = location;
                this.uniformCache.put(name, cached);
            }
            return cached;
        }

        void close() {
            if (this.programId > 0) {
                GL20.glDeleteProgram(this.programId);
                this.programId = 0;
            }
        }
    }
}
