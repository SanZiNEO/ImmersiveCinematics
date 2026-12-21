package com.immersivecinematics.immersive_cinematics.client.post;

import com.immersivecinematics.immersive_cinematics.client.lane.LaneCompositor;
import com.immersivecinematics.immersive_cinematics.script.ColorCurve;
import com.immersivecinematics.immersive_cinematics.script.CubeLut;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import com.immersivecinematics.immersive_cinematics.util.FatalErrors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 画面颜色调整 pass：把 {@link ColorAdjustParams} 的标量组一次全屏 pass 应用到画面纹理。
 * master（{@link MasterColorAdjust} 发布）作用于合成输出：lane 合成与原版后处理链之后、GUI 之前，
 * 挂点在 {@code GameRendererMixin} 的 {@code postEffect.process(f)} 之后。
 * lane 级作用于该 lane 画面：{@code LaneRenderer.renderLane} 之后、合成之前调 {@link #applyTo}；
 * 成本：master 两次全屏 quad（逐层每层一次，末尾至多一次整屏 blit），lane 一次。
 * 无调整 = 零 GL 状态改动、不编译着色器；截图边界：手动 F2 读上一帧已画完的主画面（含调色），自动世界截图在挂点之前（不含调色）。
 * 失败语义（fail-safe 直通）：宁可不调色，也绝不把未写 / 未定义的缓冲铺上屏。{@link #applyTo} 返回
 * {@code false} = 本层未施加；{@link #render} 链式施加遇败即停、保留上一层输出；末尾整屏 blit 仅在
 * 本帧确实写过中转缓冲时执行（检查全是状态查询，无读回 / 无同步等待）。
 * 十二个采样器（顶格 = 12 个纹理单元）与 LUT 绑定自检见 {@link LutBindGuard}。
 * 为什么 LUT 只有一张表：1D shaper 与 3D 各占一个采样器会到 13 个，而 1.12 的 GL 纹理单元上限同样紧张，
 * 第 13 个采样器没有独立单元；故加载期把 1D 段与两段 DOMAIN 烘焙进 {@link CubeLut#composed3D()} 的单张表。
 * alpha 契约：只动 RGB，{@code fragColor.a = src.a} 逐位直通；层级混合 {@code c = mix(c_base,
 * blend(c_base, c_adj, mode), clamp(amount, 0, 1))}，缺省 {@code normal} + {@code 1} = 直替换、整步跳过。
 *
 * 1.12.2 适配：RenderTarget/TextureTarget → {@link Framebuffer}；着色器由本类直接经 GL20 从
 * {@code assets/minecraft/shaders/core/ic_color_adjust.{vsh,fsh}} 读取、编译、链接；全屏 quad 用
 * 客户端顶点数组 + {@code glDrawArrays} 提交，属性位置绑定 Position = 0 / UV0 = 1。
 */
public final class ColorAdjustPass {

    /** 着色器名：{@code assets/minecraft/shaders/core/ic_color_adjust.{json,vsh,fsh}}（默认命名空间）。 */
    private static final String SHADER_NAME = "ic_color_adjust";

    /** 顶点属性位置：与 1.21 版 {@code ic_color_adjust.json} 的 attributes 顺序一致。 */
    private static final int ATTRIB_POSITION = 0;
    private static final int ATTRIB_UV = 1;

    /** 当前着色器程序；{@code null} = 尚未加载或该资源周期内加载失败。 */
    private static ShaderProgram shader;

    /** {@link #shader} 的来源资源管理器：换对象 = 资源重载 → 重建（旧实例连同 GL program 一起释放）。 */
    private static IResourceManager shaderSource;

    /** 中转缓冲（按主画面尺寸创建 / 重建；只在渲染线程访问）。 */
    private static Framebuffer swapTarget;

    /**
     * 「本帧中转缓冲已写」标记：{@link #render} 每次进入链式施加时清空，只有确认过的写入（目标 = 中转缓冲）才置位。
     */
    private static boolean swapWrittenThisFrame;

    /** 失败告警的最小间隔（ms）：渲染路径逐帧复现，失败要限频，不刷屏。 */
    private static final long FAILURE_LOG_INTERVAL_MS = 5000L;

    /** 一次清 GL 错误队列的上限（防病态驱动下死循环）。 */
    private static final int MAX_DRAINED_ERRORS = 32;

    /** 上一次失败告警的时间（{@code 0} = 从未告警）。 */
    private static long lastFailureLogMs;

    /** 限频窗口内被合并的失败次数（随下一条告警一起输出）。 */
    private static int suppressedFailures;

    /** RGB 复合曲线的 LUT 纹理槽（{@code CurveLut} 采样器）。 */
    private static final LutTexture CURVE_LUT = new LutTexture();

    /** R / G / B 每通道曲线的 LUT 纹理槽（{@code RCurveLut} / {@code GCurveLut} / {@code BCurveLut} 采样器）。 */
    private static final LutTexture R_CURVE_LUT = new LutTexture();
    private static final LutTexture G_CURVE_LUT = new LutTexture();
    private static final LutTexture B_CURVE_LUT = new LutTexture();

    /** 六条 hue 曲线的 LUT 纹理槽（采样器名见 {@link LutBindGuard#DECLARED_SAMPLERS}）。 */
    private static final LutTexture HV_H_LUT = new LutTexture();
    private static final LutTexture HV_S_LUT = new LutTexture();
    private static final LutTexture HV_L_LUT = new LutTexture();
    private static final LutTexture LV_S_LUT = new LutTexture();
    private static final LutTexture SV_S_LUT = new LutTexture();
    private static final LutTexture SV_L_LUT = new LutTexture();

    /** 已解析过 {@code Lut3D} 实际单元的着色器实例（单元号链接后固定，随实例缓存；换实例 = 资源重载后重新解析）。 */
    private static ShaderProgram lut3DUnitResolvedFor;

    /** 缓存的 {@code Lut3D} 实际单元（{@link LutBindGuard#resolveUnit} 的结果；{@code -1} = 被优化掉）。 */
    private static int lut3DUnit = -1;

    /** 3D LUT 的纹理槽（{@code Lut3D} 采样器）。 */
    private static final Lut3DTexture LUT_3D = new Lut3DTexture();

    private ColorAdjustPass() {
    }

    /**
     * 在合成输出上应用本帧的 master 颜色调整：逐层顺序施加，前一层输出 = 后一层的基画面，
     * 目标缓冲在主画面 / 中转缓冲之间交替，结果停在中转缓冲时末尾整屏 blit 回主画面。
     * 无调整（没人发布 / 参数恒等）直接返回；某层施加失败即停，已施加的输出保持不动。
     * 末尾 blit 只在「本帧确实写过中转缓冲」时执行——首层失败 = 整链直通原始画面。
     */
    public static void render(Minecraft mc) {
        List<ColorAdjustParams> layers = MasterColorAdjust.INSTANCE.consume();
        if (layers.isEmpty()) {
            return;
        }
        Framebuffer main = mc.getFramebuffer();
        int width = main.framebufferWidth;
        int height = main.framebufferHeight;
        if (width <= 0 || height <= 0) {
            return;
        }
        int currentLayer = -1;
        try {
            Framebuffer swap = swapTarget(width, height);
            // 逐层链式施加：本层输入 = 上一层输出，写进另一个缓冲（不能同时读写同一张纹理）
            swapWrittenThisFrame = false;
            Framebuffer current = main;
            for (int i = 0; i < layers.size(); i++) {
                currentLayer = i;
                Framebuffer next = current == main ? swap : main;
                if (!applyTo(current, next, layers.get(i), mc)) {
                    break;   // 未施加 / 施加失败：停在这一层之前（已施加的层保持）
                }
                if (next == swap) {
                    swapWrittenThisFrame = true;
                }
                current = next;
            }
            if (current != main) {
                // pass 2：中转缓冲 → 主画面（整屏 blit，复用合成层的状态保存 / 还原与 UV 口径）；
                // 只有本帧写过才 blit，否则主画面保持原内容（blit 失败也不会变黑）。
                if (swapWrittenThisFrame) {
                    // written 参数 = 本帧已写（守门据此放行）；mask = null → 合成按 full 处理。
                    LaneCompositor.compose(current, LaneCompositor.Rect.FULL, LaneCompositor.Rect.FULL, 1.0F,
                            swapWrittenThisFrame, null);
                } else {
                    main.bindFramebuffer(true);   // 不 blit：把主画面绑回来（调用方接着画）
                    reportFailure("链末尾校验未通过：中转缓冲本帧未被写入，跳过回写（画面保持原样）", null);
                }
            }
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            reportFailure("调色链执行异常（失败层=" + currentLayer + "，共 " + layers.size()
                    + " 层）：本帧跳过剩余层，主画面保持上一层输出", e);
        } finally {
            // 异常可能停在 swap 绑定后：主 framebuffer 必须回到 main，否则 GUI 会画进错缓冲。
            if (OpenGlHelper.isFramebufferEnabled()
                    && GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING) != main.framebufferObject) {
                main.bindFramebuffer(true);
            }
        }
    }

    /**
     * 一次调色 pass：把 {@code src} 的颜色纹理经调色着色器写进 {@code dst}（全屏 quad，1:1）。
     * master 与 lane 级共用同一实现（着色器获取 / uniform 上传 / pass 执行都不分叉），唯一差别是源 / 目标缓冲。
     * 失败语义（fail-safe 直通）：只在「目标 FBO 完整 + 本 pass 施加全程无 GL 错误」时返回 {@code true}；
     * 任何失败（含异常）都返回 {@code false} = 本层未施加，调用方必须丢弃 {@code dst} 的内容。
     * 进入时保存、退出时还原全局投影 / 模型视图 / 纹理单元 0 绑定 / 深度与混合状态。
     *
     * @param src    源画面（取颜色纹理作采样源；不得与 {@code dst} 同一张纹理）
     * @param dst    目标缓冲（视口会被设成全尺寸）
     * @param params 调色参数（{@code null} 或恒等 → 直接返回 {@code false}，不动任何 GL 状态）
     * @param mc     客户端实例（取资源管理器加载 / 重建着色器）
     * @return 是否真的跑了 pass 并写满了 {@code dst}（{@code false} = 参数为空/恒等、尺寸非法、纹理无效、
     *         着色器不可用或施加失败——除前三种「未施加」外，{@code dst} 的内容都不可使用）
     */
    public static boolean applyTo(Framebuffer src, Framebuffer dst, ColorAdjustParams params, Minecraft mc) {
        if (src == null || dst == null || params == null || params.isIdentity()) {
            return false;
        }
        if (dst.framebufferWidth <= 0 || dst.framebufferHeight <= 0) {
            return false;
        }
        // 纹理名为 0 / -1 = 该缓冲没有颜色纹理：采样只会得到黑（且 GL 不报错），先于绘制拦下
        int srcTexture = src.framebufferTexture;
        int dstTexture = dst.framebufferTexture;
        if (srcTexture <= 0 || dstTexture <= 0) {
            reportFailure("源 / 目标缓冲没有颜色纹理（src=" + srcTexture + ", dst=" + dstTexture
                    + "）：本层跳过，画面保持上一层 / 原始输出", null);
            return false;
        }
        ShaderProgram shaderInstance = shader(mc);
        if (shaderInstance == null) {
            return false;   // 着色器不可用：宁可不调色，也不动画面
        }
        // 本 pass 的 GL 错误从零开始计：先清进入前的积压，之后产生的错误才算本 pass 的
        drainGlErrors();
        try {
            return pass(shaderInstance, src, dst, params);
        } catch (RuntimeException e) {
            reportFailure("调色 pass 执行异常（本层跳过，画面保持上一层 / 原始输出）", e);
            return false;
        }
    }

    /**
     * 一次调色 pass 的执行体：上传参数 → 绘制 → 校验「目标确实被本 pass 写满」。
     * 校验口径：目标 FBO 必须是 {@code GL_FRAMEBUFFER_COMPLETE}（不完整就连画都不画），且全程无 GL 错误；
     * 只查状态，无读回、无 {@code glFinish} 之类同步等待。
     *
     * @return 目标缓冲是否被本 pass 写满（{@code false} = 未写 / 半写 / 报错，调用方必须丢弃这个输出）
     */
    private static boolean pass(ShaderProgram shaderInstance, Framebuffer src, Framebuffer dst,
                               ColorAdjustParams params) {
        int width = dst.framebufferWidth;
        int height = dst.framebufferHeight;

        int prevActiveTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        int prevProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        GlStateManager.setActiveTexture(GL13.GL_TEXTURE0);
        int prevTexture0 = GlStateManager.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);

        boolean written = false;
        boolean pushedProjection = false;
        boolean pushedModelView = false;
        int boundLut3DUnit = -1;
        try {
            // LUT：无 LUT 或强度 0 → 整步跳过（逐位恒等）；3D 表按 GL_TEXTURE_3D 手动绑（见 LutBindGuard）
            CubeLut lut = params.lut() != null && params.lutStrength() != 0.0F ? params.lut() : null;
            // 绑定自检不过 → 当「本帧没有 LUT」处理（uniform 上传把 LutStrength / Lut3DSize 归 0），只跳过 LUT 步
            if (lut != null && !lutStepReady(shaderInstance, lut)) {
                lut = null;
            }

            shaderInstance.use();

            // 曲线 LUT：有曲线且强度非 0 → 该曲线的 LUT；否则恒等 LUT（采样器常绑，见 LutTexture）。
            // 先完成全部纹理上传（当前活动单元固定为 0），再按采样器单元逐个绑定，避免上传时的
            // TextureUtil.bindTexture 覆盖已绑到其它单元的 LUT。
            int curveTex = CURVE_LUT.bind(activeLut(params.curveLut(), params.curveStrength()));
            int rCurveTex = R_CURVE_LUT.bind(activeLut(params.rCurveLut(), params.rCurveStrength()));
            int gCurveTex = G_CURVE_LUT.bind(activeLut(params.gCurveLut(), params.gCurveStrength()));
            int bCurveTex = B_CURVE_LUT.bind(activeLut(params.bCurveLut(), params.bCurveStrength()));
            int hvHTex = HV_H_LUT.bind(activeLut(params.hvHLut(), params.hvHStrength()));
            int hvSTex = HV_S_LUT.bind(activeLut(params.hvSLut(), params.hvSStrength()));
            int hvLTex = HV_L_LUT.bind(activeLut(params.hvLLut(), params.hvLStrength()));
            int lvSTex = LV_S_LUT.bind(activeLut(params.lvSLut(), params.lvSStrength()));
            int svSTex = SV_S_LUT.bind(activeLut(params.svSLut(), params.svSStrength()));
            int svLTex = SV_L_LUT.bind(activeLut(params.svLLut(), params.svLStrength()));
            bindCurveLut(shaderInstance, "CurveLut", curveTex);
            bindCurveLut(shaderInstance, "RCurveLut", rCurveTex);
            bindCurveLut(shaderInstance, "GCurveLut", gCurveTex);
            bindCurveLut(shaderInstance, "BCurveLut", bCurveTex);
            bindCurveLut(shaderInstance, "HvHLut", hvHTex);
            bindCurveLut(shaderInstance, "HvSLut", hvSTex);
            bindCurveLut(shaderInstance, "HvLLut", hvLTex);
            bindCurveLut(shaderInstance, "LvSLut", lvSTex);
            bindCurveLut(shaderInstance, "SvSLut", svSTex);
            bindCurveLut(shaderInstance, "SvLLut", svLTex);

            // 源纹理（Sampler0）
            int srcUnit = shaderInstance.samplerUnit("Sampler0");
            if (srcUnit < 0) {
                srcUnit = 0;
            }
            GlStateManager.setActiveTexture(GL13.GL_TEXTURE0 + srcUnit);
            GlStateManager.bindTexture(src.framebufferTexture);

            if (lut != null) {
                // 3D LUT 必须在绘制前按 GL_TEXTURE_3D 目标手动绑（采样器单元 = 实际解析出的单元）
                boundLut3DUnit = lut3DUnit;
                LUT_3D.bind(lut3DUnit);
            }

            upload(shaderInstance, params, lut);
            uploadMatrices(shaderInstance, width, height);

            GlStateManager.matrixMode(GL11.GL_PROJECTION);
            GlStateManager.pushMatrix();
            pushedProjection = true;
            GlStateManager.loadIdentity();
            GlStateManager.ortho(0.0, width, height, 0.0, 1000.0, 3000.0);

            GlStateManager.matrixMode(GL11.GL_MODELVIEW);
            GlStateManager.pushMatrix();
            pushedModelView = true;
            GlStateManager.loadIdentity();
            GlStateManager.translate(0.0F, 0.0F, -2000.0F);   // 落在正交投影的 z 范围内

            GlStateManager.disableDepth();
            GlStateManager.depthMask(false);
            GlStateManager.disableBlend();
            GlStateManager.colorMask(true, true, true, true);

            // 全屏 quad 铺满目标缓冲，无需 clear
            dst.bindFramebuffer(true);   // 绑 FBO + 视口 = FBO 全尺寸
            // 目标不可写（附件丢失 / 重建失败 / 尺寸非法）→ 连画都不画：驱动会丢弃这次绘制、只留下
            // 半写内容，而这次施加必须被当成失败（调用方据此跳过本层，见 render）
            if (OpenGlHelper.isFramebufferEnabled()
                    && OpenGlHelper.glCheckFramebufferStatus(OpenGlHelper.GL_FRAMEBUFFER)
                    == OpenGlHelper.GL_FRAMEBUFFER_COMPLETE) {
                // 屏幕正交投影下 y 向下增长；纹理 v 轴向上 → 底边取 v=0（与合成层同一口径，1:1 不翻转）
                float x0 = 0.0F;
                float x1 = (float) width;
                float y0 = 0.0F;
                float y1 = (float) height;
                FloatBuffer positions = BufferUtils.createFloatBuffer(12);
                positions.put(x0).put(y1).put(0.0F);   // 左下
                positions.put(x1).put(y1).put(0.0F);   // 右下
                positions.put(x1).put(y0).put(0.0F);   // 右上
                positions.put(x0).put(y0).put(0.0F);   // 左上
                positions.flip();
                FloatBuffer uvs = BufferUtils.createFloatBuffer(8);
                uvs.put(0.0F).put(0.0F);
                uvs.put(1.0F).put(0.0F);
                uvs.put(1.0F).put(1.0F);
                uvs.put(0.0F).put(1.0F);
                uvs.flip();
                int prevArrayBuffer = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
                try {
                    // 客户端数组：必须先解绑 VBO，否则驱动会把缓冲区指针当成 VBO 偏移
                    GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
                    GL20.glEnableVertexAttribArray(ATTRIB_POSITION);
                    // LWJGL2 的 FloatBuffer 重载隐含 GL_FLOAT
                    GL20.glVertexAttribPointer(ATTRIB_POSITION, 3, false, 0, positions);
                    GL20.glEnableVertexAttribArray(ATTRIB_UV);
                    GL20.glVertexAttribPointer(ATTRIB_UV, 2, false, 0, uvs);
                    GL11.glDrawArrays(GL11.GL_QUADS, 0, 4);
                } finally {
                    GL20.glDisableVertexAttribArray(ATTRIB_POSITION);
                    GL20.glDisableVertexAttribArray(ATTRIB_UV);
                    GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, prevArrayBuffer);
                }
                // 施加全程无 GL 错误 = 目标确实被这次绘制写满；只查状态、不读回、不同步等待
                written = !drainGlErrors();
            }
            if (!written) {
                reportFailure("调色 pass 未能写满目标缓冲（FBO 不完整或绘制报错）：本层跳过，"
                        + "画面保持上一层 / 原始输出", null);
            }
        } finally {
            if (boundLut3DUnit >= 0) {
                LUT_3D.unbind(boundLut3DUnit);
            }
            GL20.glUseProgram(prevProgram);
            if (pushedModelView) {
                GlStateManager.matrixMode(GL11.GL_MODELVIEW);
                GlStateManager.popMatrix();
            }
            if (pushedProjection) {
                GlStateManager.matrixMode(GL11.GL_PROJECTION);
                GlStateManager.popMatrix();
            }
            GlStateManager.matrixMode(GL11.GL_MODELVIEW);
            GlStateManager.setActiveTexture(GL13.GL_TEXTURE0);
            GlStateManager.bindTexture(prevTexture0);
            GlStateManager.setActiveTexture(prevActiveTexture);
            GlStateManager.disableBlend();
            GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO);
            GlStateManager.depthMask(true);
            GlStateManager.enableDepth();
            GlStateManager.colorMask(true, true, true, true);
        }
        return written;
    }

    /** 把一个 2D 纹理绑到着色器程序里该采样器的实际纹理单元；采样器不在程序里时跳过。 */
    private static void bindCurveLut(ShaderProgram shader, String samplerName, int textureId) {
        int unit = shader.samplerUnit(samplerName);
        if (unit < 0) {
            return;
        }
        GlStateManager.setActiveTexture(GL13.GL_TEXTURE0 + unit);
        GlStateManager.bindTexture(textureId);
    }

    /** 上传投影 / 模型视图矩阵（着色器顶点段读取 ProjMat / ModelViewMat uniform）。 */
    private static void uploadMatrices(ShaderProgram shader, int width, int height) {
        int projLoc = shader.uniform("ProjMat");
        if (projLoc >= 0) {
            // GlStateManager.ortho(0, width, height, 0, 1000, 3000) 的列主序矩阵
            float sx = 2.0F / (float) width;
            float sy = -2.0F / (float) height;
            float sz = -2.0F / 2000.0F;
            FloatBuffer buffer = BufferUtils.createFloatBuffer(16);
            buffer.put(sx).put(0.0F).put(0.0F).put(0.0F);
            buffer.put(0.0F).put(sy).put(0.0F).put(0.0F);
            buffer.put(0.0F).put(0.0F).put(sz).put(0.0F);
            buffer.put(-1.0F).put(1.0F).put(-2.0F).put(1.0F);
            buffer.flip();
            GL20.glUniformMatrix4(projLoc, false, buffer);
        }
        int modelViewLoc = shader.uniform("ModelViewMat");
        if (modelViewLoc >= 0) {
            // translate(0, 0, -2000) 的列主序矩阵
            FloatBuffer buffer = BufferUtils.createFloatBuffer(16);
            buffer.put(1.0F).put(0.0F).put(0.0F).put(0.0F);
            buffer.put(0.0F).put(1.0F).put(0.0F).put(0.0F);
            buffer.put(0.0F).put(0.0F).put(1.0F).put(0.0F);
            buffer.put(0.0F).put(0.0F).put(-2000.0F).put(1.0F);
            buffer.flip();
            GL20.glUniformMatrix4(modelViewLoc, false, buffer);
        }
    }

    /**
     * 清空 / 读取 GL 错误队列（至多 {@link #MAX_DRAINED_ERRORS} 条，防病态驱动下死循环）。
     * 用法固定成对：{@link #applyTo} 进入时清积压（进入前的错误不归本 pass），绘制后再调一次——读到错误 = 本 pass 失败。
     *
     * @return 是否读到过错误
     */
    private static boolean drainGlErrors() {
        boolean any = false;
        for (int i = 0; i < MAX_DRAINED_ERRORS; i++) {
            if (GL11.glGetError() == GL11.GL_NO_ERROR) {
                break;
            }
            any = true;
        }
        return any;
    }

    /**
     * 失败告警（限频）：两次告警至少间隔 {@link #FAILURE_LOG_INTERVAL_MS}，窗口内的次数合并到下一次输出。
     *
     * @param what 失败描述（不含「画面颜色调整失败：」前缀）
     * @param t    异常（无异常传 {@code null}）
     */
    private static void reportFailure(String what, Throwable t) {
        long now = System.currentTimeMillis();
        if (now - lastFailureLogMs < FAILURE_LOG_INTERVAL_MS) {
            suppressedFailures++;
            return;
        }
        String merged = suppressedFailures == 0 ? "" : "（另有 " + suppressedFailures + " 次同类失败未逐条记录）";
        suppressedFailures = 0;
        lastFailureLogMs = now;
        String message = "画面颜色调整失败：" + what + merged;
        if (t == null) {
            ErrorLog.log("Render", message);
        } else {
            ErrorLog.log("Render", message, t);
        }
    }

    /**
     * LUT 步绑定自检（见 {@link LutBindGuard}）：采样器实际单元必须等于 {@link LutBindGuard#LUT_3D_UNIT}，
     * 且 3D 纹理 level 0 边长与要采样的表边长一致；单元结论随着色器实例缓存，不逐帧查 GL。
     * 任一不过 → 限频告警 + 返回 {@code false}：调用方把本帧当「没有 LUT」处理，只跳过 LUT 步。
     */
    private static boolean lutStepReady(final ShaderProgram shaderInstance, CubeLut lut) {
        if (shaderInstance != lut3DUnitResolvedFor) {
            lut3DUnitResolvedFor = shaderInstance;
            lut3DUnit = LutBindGuard.resolveUnit(LutBindGuard.LUT_3D,
                    name -> shaderInstance.samplerUnit(name) >= 0);
            if (lut3DUnit != LutBindGuard.LUT_3D_UNIT) {
                reportFailure("LUT 步骤跳过（本层其余步骤照常，画面不受影响）：Lut3D 采样器单元错位——"
                        + "着色器实际单元 = " + lut3DUnit + "，Java 侧绑定 = " + LutBindGuard.LUT_3D_UNIT
                        + "；驱动 / GLSL 优化掉了声明次序里靠前的采样器", null);
                return false;
            }
        }
        if (lut3DUnit != LutBindGuard.LUT_3D_UNIT) {
            return false;   // 已告警过：只按缓存的结论跳过，不刷屏
        }
        // 纹理完整性：先上传（同一 LUT 实例只传一次），再按回读到的实际边长核尺寸
        LUT_3D.upload(lut);
        if (!LUT_3D.readyFor(lut.composed3D().size())) {
            reportFailure("LUT 步骤跳过（本层其余步骤照常，画面不受影响）：3D LUT 纹理不可用——纹理 = "
                    + LUT_3D.textureId + "，level 0 边长 = " + LUT_3D.textureSize
                    + "，期望 " + lut.composed3D().size(), null);
            return false;
        }
        return true;
    }

    /**
     * 参数 → uniform（逐帧覆盖；着色器已声明全部通道，缺省 0 = 无效果）；
     * 顺序与 {@link ColorAdjustParams} 的分量顺序、着色器的操作栈顺序一致。
     *
     * @param lut 本帧 LUT 步实际要用的表（{@code null} = 没有 LUT / 强度 0 / 自检没过）：
     *            {@code LutStrength} / {@code Lut3DSize} 归 0、{@code LutInputGamma} 归 1，着色器整步跳过
     */
    private static void upload(ShaderProgram shader, ColorAdjustParams p, CubeLut lut) {
        set(shader, "Exposure", p.exposure());
        set(shader, "Contrast", p.contrast());
        set(shader, "Highlights", p.highlights());
        set(shader, "Shadows", p.shadows());
        set(shader, "Whites", p.whites());
        set(shader, "Blacks", p.blacks());
        set(shader, "Hue", p.hue());
        set(shader, "Saturation", p.saturation());
        set(shader, "Vibrance", p.vibrance());
        set(shader, "Lightness", p.lightness());
        set(shader, "Temperature", p.temperature());
        set(shader, "Tint", p.tint());
        set(shader, "Red", p.red());
        set(shader, "Green", p.green());
        set(shader, "Blue", p.blue());
        set(shader, "MixRR", p.mixRR());
        set(shader, "MixRG", p.mixRG());
        set(shader, "MixRB", p.mixRB());
        set(shader, "MixGR", p.mixGR());
        set(shader, "MixGG", p.mixGG());
        set(shader, "MixGB", p.mixGB());
        set(shader, "MixBR", p.mixBR());
        set(shader, "MixBG", p.mixBG());
        set(shader, "MixBB", p.mixBB());
        set(shader, "CurveStrength", p.curveLut() == null ? 0.0F : p.curveStrength());
        set(shader, "RCurveStrength", p.rCurveLut() == null ? 0.0F : p.rCurveStrength());
        set(shader, "GCurveStrength", p.gCurveLut() == null ? 0.0F : p.gCurveStrength());
        set(shader, "BCurveStrength", p.bCurveLut() == null ? 0.0F : p.bCurveStrength());
        set(shader, "LiftR", p.liftR());
        set(shader, "LiftG", p.liftG());
        set(shader, "LiftB", p.liftB());
        set(shader, "GammaR", p.gammaR());
        set(shader, "GammaG", p.gammaG());
        set(shader, "GammaB", p.gammaB());
        set(shader, "GainR", p.gainR());
        set(shader, "GainG", p.gainG());
        set(shader, "GainB", p.gainB());
        // LUT：lut == null（无 LUT / 强度 0 / 自检没过）→ 强度与尺寸归 0、输入 gamma 归 1（整步跳过）
        set(shader, "LutStrength", lut == null ? 0.0F : p.lutStrength());
        set(shader, "LutInputGamma", lut == null ? 1.0F : p.lutInputGamma());
        set(shader, "Lut3DSize", lut == null ? 0.0F : lut.composed3D().size());
        set(shader, "HvHStrength", p.hvHLut() == null ? 0.0F : p.hvHStrength());
        set(shader, "HvSStrength", p.hvSLut() == null ? 0.0F : p.hvSStrength());
        set(shader, "HvLStrength", p.hvLLut() == null ? 0.0F : p.hvLStrength());
        set(shader, "LvSStrength", p.lvSLut() == null ? 0.0F : p.lvSStrength());
        set(shader, "SvSStrength", p.svSLut() == null ? 0.0F : p.svSStrength());
        set(shader, "SvLStrength", p.svLLut() == null ? 0.0F : p.svLStrength());
        set(shader, "HueRed", p.hueRed());
        set(shader, "SatRed", p.satRed());
        set(shader, "HueYellow", p.hueYellow());
        set(shader, "SatYellow", p.satYellow());
        set(shader, "HueGreen", p.hueGreen());
        set(shader, "SatGreen", p.satGreen());
        set(shader, "HueCyan", p.hueCyan());
        set(shader, "SatCyan", p.satCyan());
        set(shader, "HueBlue", p.hueBlue());
        set(shader, "SatBlue", p.satBlue());
        set(shader, "HueMagenta", p.hueMagenta());
        set(shader, "SatMagenta", p.satMagenta());
        set(shader, "Grayscale", p.grayscale());
        set(shader, "Invert", p.invert());
        // 层级混合：枚举编码 0 ~ 4、强度 0 ~ 1（缺省 1，着色器内 clamp）；只属 ADJUST 轨，lane 路径恒为缺省
        set(shader, "BlendMode", p.blendMode());
        set(shader, "BlendAmount", p.blendAmount());
    }

    /** 某一步实际要绑的 LUT：有曲线且强度非 0 → 曲线自己的 LUT，否则恒等 LUT（{@code y = x}）。 */
    private static float[] activeLut(float[] lut, float strength) {
        return lut != null && strength != 0.0F ? lut : ColorCurve.identityLut();
    }

    /**
     * 一个曲线 LUT 纹理槽：256×1、LINEAR 过滤（相邻项之间线性插值 = 曲线上的细分采样）。
     * 纹理只建一次；数组按引用比较（LUT 随 clip 缓存，同一片段每帧同一个数组 → 换曲线才重传）。
     * 无曲线 / 强度 0 时承载恒等 LUT——采样器常绑，不出现未绑定的采样器。
     */
    private static final class LutTexture {

        private int textureId = -1;

        /** {@link #textureId} 当前承载的 LUT 数组（按引用比较：同一个 clip 的 LUT 只上传一次）。 */
        private float[] uploaded;

        int bind(float[] lut) {
            if (textureId <= 0) {
                textureId = TextureUtil.glGenTextures();
                TextureUtil.allocateTexture(textureId, ColorCurve.LUT_SIZE, 1);
            }
            if (lut != uploaded) {
                int[] pixels = new int[ColorCurve.LUT_SIZE];
                for (int i = 0; i < ColorCurve.LUT_SIZE; i++) {
                    int v = Math.round(Math.max(0.0F, Math.min(1.0F, lut[i])) * 255.0F);
                    pixels[i] = 0xFF000000 | (v << 16) | (v << 8) | v;
                }
                TextureUtil.uploadTexture(textureId, pixels, ColorCurve.LUT_SIZE, 1);
                GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
                GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
                GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
                GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
                uploaded = lut;
            }
            return textureId;
        }
    }

    /**
     * 3D LUT 的纹理槽（{@code Lut3D} 采样器）：S×S×S、RGBA16F、NEAREST + CLAMP_TO_EDGE；
     * 表 = {@link CubeLut#composed3D()}，采样坐标 {@code x ∈ [0,1]³} 直接对应网格。
     * 按 {@link CubeLut} 实例引用比较：同一 LUT 只上传一次，换 LUT 才重传（上传失败也记，不逐帧重试）。
     * 用 16 位浮点而非 8 位：{@code .cube} 数据是浮点且可超出 {@code [0,1]}（见 {@link CubeLut} 文档），
     * 8 位量化会截掉超出部分并在中性灰附近留下台阶。
     * NEAREST：插值不交给硬件，着色器 {@code texelFetch} 取 8 个角点后按四面体加权。
     * 完整性：上传后回读 level 0 三个维度，与表边长逐维一致才记 {@link #textureSize}（否则 0 = 不可用）。
     * 这里按 {@code GL_TEXTURE_3D} 手动绑到 {@link LutBindGuard#LUT_3D_UNIT}。
     */
    private static final class Lut3DTexture {

        /** {@code GL_MAX_3D_TEXTURE_SIZE}（首次查询后缓存；{@code -1} = 尚未查询）。 */
        private static int maxTextureSize = -1;

        private int textureId = -1;

        /** 已处理过的 LUT（引用比较：同一个 LUT 实例只传一次；上传失败也记，避免逐帧重试）。 */
        private CubeLut uploaded;

        /** 纹理 level 0 的实际边长（上传后回读校验通过才置位；{@code 0} = 没有可用纹理）。 */
        private int textureSize;

        /** 上传本 LUT 的合成表（同一实例只传一次）；无 LUT / 已处理 → 不动。 */
        void upload(CubeLut lut) {
            if (lut == null || lut == uploaded) {
                return;
            }
            CubeLut.Composed3D composed = lut.composed3D();
            int size = composed.size();
            // 尺寸守卫：合成表理论上 ≤ COMPOSED_MAX_SIZE，仍按驱动上限核一道——超上限的上传必然不完整
            // （texelFetch 采到未定义值），故直接不上传、标记不可用，让调用方跳过 LUT 步
            int maxSize = maxTextureSize();
            if (maxSize > 0 && size > maxSize) {
                uploaded = lut;
                textureSize = 0;
                ErrorLog.log("LUT", "合成表边长 " + size + " 超出 GL_MAX_3D_TEXTURE_SIZE（" + maxSize
                        + "）：不上传（纹理必然不完整），LUT 步骤跳过；检查 LUT 尺寸与 CubeLut 合成上限");
                return;
            }
            float[] data = composed.data();
            int entries = size * size * size;
            FloatBuffer pixels = BufferUtils.createFloatBuffer(entries * 4);
            for (int i = 0; i < entries; i++) {
                pixels.put(data[i * 3]).put(data[i * 3 + 1]).put(data[i * 3 + 2]).put(1.0F);
            }
            pixels.flip();
            if (textureId == -1) {
                textureId = GL11.glGenTextures();
            }
            GL11.glBindTexture(GL12.GL_TEXTURE_3D, textureId);
            GL12.glTexImage3D(GL12.GL_TEXTURE_3D, 0, GL30.GL_RGBA16F, size, size, size, 0,
                    GL11.GL_RGBA, GL11.GL_FLOAT, pixels);
            // NEAREST：插值由着色器按四面体自己算（texelFetch 逐角点取，不依赖纹理过滤）
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL12.GL_TEXTURE_WRAP_R, GL12.GL_CLAMP_TO_EDGE);
            // 完整性守卫：回读 level 0 三个维度（必须趁纹理还绑着），与表边长逐维比
            int width = GL11.glGetTexLevelParameteri(GL12.GL_TEXTURE_3D, 0, GL11.GL_TEXTURE_WIDTH);
            int height = GL11.glGetTexLevelParameteri(GL12.GL_TEXTURE_3D, 0, GL11.GL_TEXTURE_HEIGHT);
            int depth = GL11.glGetTexLevelParameteri(GL12.GL_TEXTURE_3D, 0, GL12.GL_TEXTURE_DEPTH);
            GL11.glBindTexture(GL12.GL_TEXTURE_3D, 0);
            uploaded = lut;
            textureSize = width == size && height == size && depth == size ? size : 0;
            if (textureSize == 0) {
                ErrorLog.log("LUT", "3D LUT 纹理不完整（回读 " + width + "x" + height + "x" + depth
                        + "，期望 " + size + "³，纹理名 " + textureId
                        + "）：LUT 步骤跳过；检查驱动上限与纹理上传");
            }
        }

        /** 纹理完整性守卫：纹理已创建且 level 0 边长与要采样的表边长一致。 */
        boolean readyFor(int expectedSize) {
            return LutBindGuard.textureReady(textureId, textureSize, expectedSize);
        }

        /** {@code GL_MAX_3D_TEXTURE_SIZE}（首次查询后缓存；{@code 0} = 未知 = 不检查）。 */
        private static int maxTextureSize() {
            int cached = maxTextureSize;
            if (cached < 0) {
                cached = GL11.glGetInteger(GL12.GL_MAX_3D_TEXTURE_SIZE);
                maxTextureSize = cached;
            }
            return cached;
        }

        /** 把当前纹理绑到指定单元（绘制前调用；不改变其它单元与 2D 绑定）。 */
        void bind(int unit) {
            bindLut3D(unit, textureId);
        }

        /** 解绑（绘制后恢复：该单元不留悬挂绑定）。 */
        void unbind(int unit) {
            bindLut3D(unit, 0);
        }
    }

    /** 在指定单元上按 {@code GL_TEXTURE_3D} 目标绑定一个纹理名（0 = 解绑）。 */
    private static void bindLut3D(int unit, int textureId) {
        int prevActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GlStateManager.setActiveTexture(GL13.GL_TEXTURE0 + Math.max(unit, 0));
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, Math.max(textureId, 0));
        GlStateManager.setActiveTexture(prevActive);
    }

    /** 写一个 float uniform；着色器里没有该 uniform 时跳过（location 为 -1）。 */
    private static void set(ShaderProgram shader, String name, float value) {
        int location = shader.uniform(name);
        if (location >= 0) {
            GL20.glUniform1f(location, value);
        }
    }

    /**
     * 取（必要时创建）着色器程序；换资源管理器（资源重载）后重建——旧程序删除释放 GL program。
     * 加载失败只记一次（同一资源周期内不重试），画面保持未调色。
     */
    private static ShaderProgram shader(Minecraft mc) {
        IResourceManager resources = mc.getResourceManager();
        if (shaderSource != resources) {
            if (shader != null) {
                shader.close();
                shader = null;
            }
            lut3DUnitResolvedFor = null;   // 旧实例的单元结论作废（新实例按新程序重新解析）
            shaderSource = resources;
            try {
                shader = new ShaderProgram(resources, SHADER_NAME);
            } catch (IOException | RuntimeException e) {
                // 资源缺失 / 编译失败都落在这里：同一资源周期内不重试，画面保持未调色
                ErrorLog.log("Render", "画面颜色调整着色器加载失败（" + SHADER_NAME + "）："
                        + "本资源周期内不做颜色调整，检查 assets/minecraft/shaders/core/" + SHADER_NAME + ".*", e);
            }
        }
        return shader;
    }

    /**
     * 中转缓冲（按主画面尺寸创建 / 重建）；无深度附件（只画一个全屏 quad、深度测试关闭），
     * 过滤保持默认 NEAREST（采样是 1:1 的，缩放才需要 LINEAR）。
     */
    private static Framebuffer swapTarget(int width, int height) {
        if (swapTarget == null) {
            swapTarget = new Framebuffer(width, height, false);
        } else if (swapTarget.framebufferWidth != width || swapTarget.framebufferHeight != height) {
            swapTarget.createBindFramebuffer(width, height);
        }
        return swapTarget;
    }

    /**
     * 1.12.2 着色器程序封装（LWJGL2 / GL20）：读资源源码 → 编译 → 链接 → 缓存 uniform 位置与采样器单元。
     * 采样器单元按 {@link LutBindGuard#DECLARED_SAMPLERS} 顺序给存活采样器依次编号（与 1.21 ShaderInstance
     * 的压缩口径一致），并把编号写进对应 sampler uniform。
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
            try {
                GL20.glAttachShader(id, vertexShader);
                GL20.glAttachShader(id, fragmentShader);
                GL20.glBindAttribLocation(id, ATTRIB_POSITION, "Position");
                GL20.glBindAttribLocation(id, ATTRIB_UV, "UV0");
                GL20.glLinkProgram(id);
                if (GL20.glGetProgrami(id, GL20.GL_LINK_STATUS) == 0) {
                    String log = GL20.glGetProgramInfoLog(id, 8192);
                    throw new IOException("着色器链接失败（" + name + "）：" + log);
                }
                GL20.glUseProgram(id);
                int unit = 0;
                for (int i = 0; i < LutBindGuard.DECLARED_SAMPLERS.size(); i++) {
                    String sampler = LutBindGuard.DECLARED_SAMPLERS.get(i);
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
