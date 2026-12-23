package com.immersivecinematics.immersive_cinematics.client.lane;

import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import com.immersivecinematics.immersive_cinematics.util.FatalErrors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * 合成层：把一条 lane 的画面纹理按合成参数铺到屏幕（主 framebuffer），全部参数在同一次 quad 绘制内完成。
 *
 * 参数：{@code source} = 画面内取材区域（默认全幅，UV 子区域）；{@code dest} = 屏幕目标区域（默认全屏，quad 顶点）。
 * {@code opacity} = 叠放不透明度 0~1（默认 1，落混合 alpha）；{@code mask} = 遮罩 full / rect / circle（默认 full）。
 * {@code order} = 叠放顺序：合成即时进行，所有 lane 共用一张离屏缓冲、不能攒批排序，后调用者盖在先调用者之上。
 * {@code source} / {@code dest} 都是 0~1 归一化矩形，原点在左上角（x 向右、y 向下）；纹理 v 轴在内部翻转。
 *
 * alpha 契约：专用着色器 {@code ic_lane_blit} 只读 lane 画面的 RGB，写出 alpha = opacity × coverage
 * （定义点见其 fsh）；与 lane 纹理里的 a 无关——lane alpha 不干净会透底，不能沿用原版贴图路径。
 *
 * 遮罩按窗口物理像素判定覆盖率（硬边 0/1）：rect = 中心 / 半宽半高；circle 半径按短边缩放，非正方形窗口仍是真圆。
 * 零尺寸（rect 宽高 / circle 半径 = 0）= 不绘制（显露起点，静默跳过）；中心允许越界；mask 为 null 或 full = 全窗口。
 * 遮罩只改覆盖率：不读 lane 纹理 alpha，不改 source / dest 映射。
 *
 * 失败直通：画之前先过 {@link LaneComposeGate}，任一条不过 = 整个跳过这次绘制，主画面保持原样。
 * 非 full 而专用着色器不可用 → 报错跳过，绝不退回无遮罩的固定管线；full 的兜底才退回固定管线（代价是透底）。
 * 状态：入口保存、出口还原绑定 / 视口 / 投影 / 模型视图 / 纹理 / 深度 / 颜色写 / 混合；遮罩 uniform 每次全量覆盖。
 * 默认零差异：没有 lane 就没有调用。
 *
 * <p>1.12.2 适配：RenderTarget → {@link Framebuffer}（取 {@code framebufferTexture} 作颜色纹理，主画面取
 * {@link Minecraft#getFramebuffer()}）；{@code RenderSystem} / {@code ShaderInstance} / JOML → 1.12 的
 * {@link GlStateManager} + LWJGL2 {@code GL20} 自编译 {@code ic_lane_blit} 着色器（与 {@code ColorAdjustPass}
 * 同一套资源读取、程序封装与顶点数组画法）；shader 不可用时 full 退回 1.12 固定管线纹理 quad
 * （等价于 1.21 的 {@code position_tex} 兜底）。{@code Rect} 由 record 展开为不可变 final 类，访问器同名。</p>
 */
public final class LaneCompositor {

    /** 合成 blit 着色器名：{@code assets/minecraft/shaders/core/ic_lane_blit.{json,vsh,fsh}}。 */
    private static final String SHADER_NAME = "ic_lane_blit";

    /** 顶点属性位置：与 1.21 版 {@code ic_lane_blit.json} 的 attributes 顺序一致（Position / UV0）。 */
    private static final int ATTRIB_POSITION = 0;
    private static final int ATTRIB_UV = 1;

    /** 当前 blit 着色器程序；{@code null} = 尚未加载或该资源周期内加载失败（full 退回固定管线，非 full 遮罩跳过）。 */
    private static BlitShader blitShader;

    /** {@link #blitShader} 的来源资源管理器：换对象 = 资源重载 → 重建（旧程序连同 GL program 一起释放）。 */
    private static IResourceManager blitShaderSource;

    private LaneCompositor() {
    }

    /**
     * 归一化矩形（各分量 0~1），原点在左上角：{@code source} 相对 lane 画面，{@code dest} 相对屏幕。
     *
     * <p>1.12.2 适配：Java 8 无 record，展开为不可变 final 类，访问器同名（{@code x()} / {@code y()} /
     * {@code w()} / {@code h()}）。</p>
     */
    public static final class Rect {

        /** 全幅（source）/ 全屏（dest）。 */
        public static final Rect FULL = new Rect(0.0F, 0.0F, 1.0F, 1.0F);

        private final float x;
        private final float y;
        private final float w;
        private final float h;

        public Rect(float x, float y, float w, float h) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }

        public float x() {
            return x;
        }

        public float y() {
            return y;
        }

        public float w() {
            return w;
        }

        public float h() {
            return h;
        }

        @Override
        public String toString() {
            return "Rect[x=" + x + ", y=" + y + ", w=" + w + ", h=" + h + "]";
        }
    }

    /**
     * 把 {@code texture}（一条 lane 的离屏画面）按合成参数铺到屏幕；必须当帧调用——缓冲随即被下一条 lane 覆盖。
     * {@code written = false}（渲染失败 / 未写）的画面不可用，由守门跳过。
     * 失败直通：画之前先过 {@link LaneComposeGate} 与遮罩几何判定，任一条不过 = 整个跳过，主画面保持原样；
     * {@code opacity ≤ 0} 与遮罩零尺寸是正常语义（叠化到 0 / 显露起点），静默跳过，其余失败限频告警。
     *
     * @return 是否真的把画面铺上了屏（{@code false} = 被守门跳过，主画面保持原样）
     */
    public static boolean compose(Framebuffer texture, Rect source, Rect dest, float opacity, boolean written,
                                  LaneMask mask) {
        // 守门：画面层（未写 / 无颜色纹理 / 不可见）+ 矩形层（非有限 / 退化）——判定见 LaneComposeGate
        if (texture == null || source == null || dest == null) {
            reportSkipped("画面 / 矩形为空（texture=" + texture + "）");
            return false;
        }
        int colorTextureId = texture.framebufferTexture;
        LaneComposeGate.Skip skip = LaneComposeGate.checkBuffer(written, colorTextureId, opacity);
        if (skip == LaneComposeGate.Skip.NONE) {
            skip = LaneComposeGate.checkRect(source.x(), source.y(), source.w(), source.h());
        }
        if (skip == LaneComposeGate.Skip.NONE) {
            skip = LaneComposeGate.checkRect(dest.x(), dest.y(), dest.w(), dest.h());
        }
        if (skip.skip()) {
            if (skip != LaneComposeGate.Skip.INVISIBLE) {   // opacity ≤ 0 = 正常叠化路径，静默
                reportSkipped(skip.reason() + "（纹理 = " + colorTextureId
                        + ", source = " + source + ", dest = " + dest + ", opacity = " + opacity + "）");
            }
            return false;
        }
        // 遮罩层判定：零尺寸 = coverage 0（正常显露起点，静默跳过）；非有限 / 负值 / 未知 shape = 数据错误
        boolean fullMask = mask == null || mask.shape() == LaneMask.SHAPE_FULL;
        if (!fullMask) {
            MaskCheck check = checkMask(mask);
            if (check == MaskCheck.ZERO) {
                return false;
            }
            if (check == MaskCheck.BAD) {
                reportSkipped("遮罩几何非法（shape = " + mask.shape() + ", x = " + mask.x()
                        + ", y = " + mask.y() + ", width = " + mask.width() + ", height = " + mask.height()
                        + ", radius = " + mask.radius() + "）");
                return false;
            }
        }
        Minecraft mc = Minecraft.getMinecraft();
        Framebuffer main = mc.getFramebuffer();
        if (main == null) {
            reportSkipped("主 framebuffer 不可用（Minecraft.getFramebuffer() = null）");
            return false;
        }
        int screenW = main.framebufferWidth;
        int screenH = main.framebufferHeight;
        if (screenW <= 0 || screenH <= 0) {
            reportSkipped("主画面尺寸非法（" + screenW + "x" + screenH + "）");
            return false;
        }

        // dest：屏幕归一化矩形 → 像素（左上角原点、y 向下；屏幕正交投影下顶点 y 直接向下增长）
        float x0 = dest.x() * screenW;
        float x1 = (dest.x() + dest.w()) * screenW;
        float y0 = dest.y() * screenH;
        float y1 = (dest.y() + dest.h()) * screenH;
        // source：画面归一化矩形 → UV 子区域（画面 y 向下、纹理 v 向上 → v 取反）
        float u0 = source.x();
        float u1 = source.x() + source.w();
        float vTop = 1.0F - source.y();
        float vBottom = vTop - source.h();

        // 专用 blit 忽略 lane 纹理 alpha（见类注释 alpha 契约）；非 full 遮罩缺它必须跳过，不伪造无遮罩输出。
        BlitShader blit = blitShader(mc);
        if (!fullMask && blit == null) {
            reportSkipped("遮罩 lane 需要专用着色器 " + SHADER_NAME + "，当前不可用 → 跳过该 lane"
                    + "（不退回无遮罩的固定管线）");
            return false;
        }
        int prevProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        // uniform 全量写入（含 full 复位）：在改任何 GL 状态之前完成；非 full 缺 uniform = 着色器不可用
        if (blit != null) {
            blit.use();
            if (!setMaskUniforms(blit, mask, fullMask, screenW, screenH)) {
                GL20.glUseProgram(prevProgram);
                reportSkipped("专用着色器 " + SHADER_NAME + " 缺少遮罩 uniform（MaskShape / MaskCenter / "
                        + "MaskHalfSize / MaskRadius / ScreenSize）→ 跳过该 lane（不退回无遮罩的固定管线）");
                return false;
            }
            uploadMatrices(blit, screenW, screenH);
            uploadColorModulator(blit, opacity);
            GL20.glUseProgram(prevProgram);
        }

        int prevActiveTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GlStateManager.setActiveTexture(GL13.GL_TEXTURE0);
        int prevTexture0 = GlStateManager.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        boolean prevTexture2D = GL11.glIsEnabled(GL11.GL_TEXTURE_2D);
        boolean prevAlphaTest = GL11.glIsEnabled(GL11.GL_ALPHA_TEST);
        boolean prevCullFace = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        boolean prevLighting = GL11.glIsEnabled(GL11.GL_LIGHTING);
        boolean projectionPushed = false;
        boolean modelViewPushed = false;
        boolean fixedPipelineUsed = false;
        int prevTexEnvMode = GL11.GL_MODULATE;
        float[] prevColor = null;

        try {
            main.bindFramebuffer(true);   // 主 framebuffer + 视口 = 屏幕尺寸
            GlStateManager.disableDepth();                      // 贴在已画好的主画面上，不受深度影响
            GlStateManager.depthMask(false);
            GlStateManager.colorMask(true, true, true, false);  // 不写 alpha（与 blitToScreen 同）
            // 1.12.2 的混合方程 / 因子在合成 pass 显式设置：add + srcalpha / 1-srcalpha
            // （与 ic_lane_blit 及固定管线兜底口径一致）。
            GlStateManager.enableBlend();
            GlStateManager.glBlendEquation(GL14.GL_FUNC_ADD);
            GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                    GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GlStateManager.setActiveTexture(GL13.GL_TEXTURE0);
            GlStateManager.bindTexture(colorTextureId);

            GlStateManager.matrixMode(GL11.GL_PROJECTION);
            GlStateManager.pushMatrix();
            projectionPushed = true;
            GlStateManager.loadIdentity();
            GlStateManager.ortho(0.0D, screenW, screenH, 0.0D, 1000.0D, 3000.0D);

            GlStateManager.matrixMode(GL11.GL_MODELVIEW);
            GlStateManager.pushMatrix();
            modelViewPushed = true;
            GlStateManager.loadIdentity();
            GlStateManager.translate(0.0F, 0.0F, -2000.0F);   // 落在正交投影的 z 范围内

            GlStateManager.disableAlpha();
            GlStateManager.disableCull();
            if (blit != null) {
                blit.use();
                drawShaderQuad(x0, y0, x1, y1, u0, u1, vTop, vBottom);
            } else {
                // 兜底（仅 full）：着色器不可用 → 1.12 固定管线；画面仍可见，代价是 lane 纹理 alpha 透底。
                fixedPipelineUsed = true;
                prevTexEnvMode = GL11.glGetTexEnvi(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE);
                GlStateManager.enableTexture2D();
                GlStateManager.disableLighting();
                if (prevTexEnvMode != GL11.GL_MODULATE) {
                    GlStateManager.glTexEnvi(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_MODULATE);
                }
                // LWJGL BufferChecks 要求 glGetFloat 缓冲至少 16 个元素（即使只取 4 个分量）
                FloatBuffer currentColor = BufferUtils.createFloatBuffer(16);
                GL11.glGetFloat(GL11.GL_CURRENT_COLOR, currentColor);
                prevColor = new float[] {currentColor.get(0), currentColor.get(1),
                        currentColor.get(2), currentColor.get(3)};
                GlStateManager.color(1.0F, 1.0F, 1.0F, opacity);   // 不透明度 = 当前颜色的 alpha
                drawFixedQuad(x0, y0, x1, y1, u0, u1, vTop, vBottom);
            }
        } catch (RuntimeException e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Render", "lane-compose-exception", 5000L,
                    "lane 合成异常（lane 纹理=" + colorTextureId + ", opacity=" + opacity
                            + "）：该 lane 跳过，主画面保持基画面", e);
            return false;
        } finally {
            if (modelViewPushed) {
                GlStateManager.matrixMode(GL11.GL_MODELVIEW);
                GlStateManager.popMatrix();
            }
            if (projectionPushed) {
                GlStateManager.matrixMode(GL11.GL_PROJECTION);
                GlStateManager.popMatrix();
            }
            GlStateManager.matrixMode(GL11.GL_MODELVIEW);
            GL20.glUseProgram(prevProgram);
            GlStateManager.setActiveTexture(GL13.GL_TEXTURE0);
            GlStateManager.bindTexture(prevTexture0);
            if (prevTexture2D) {
                GlStateManager.enableTexture2D();
            } else {
                GlStateManager.disableTexture2D();
            }
            if (fixedPipelineUsed) {
                GlStateManager.glTexEnvi(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, prevTexEnvMode);
            }
            GlStateManager.setActiveTexture(prevActiveTexture);
            GlStateManager.disableBlend();
            GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                    GL11.GL_ONE, GL11.GL_ZERO);
            GlStateManager.depthMask(true);
            GlStateManager.enableDepth();
            GlStateManager.colorMask(true, true, true, true);
            if (prevAlphaTest) {
                GlStateManager.enableAlpha();
            } else {
                GlStateManager.disableAlpha();
            }
            if (prevCullFace) {
                GlStateManager.enableCull();
            } else {
                GlStateManager.disableCull();
            }
            if (prevLighting) {
                GlStateManager.enableLighting();
            } else {
                GlStateManager.disableLighting();
            }
            if (prevColor != null) {
                GlStateManager.color(prevColor[0], prevColor[1], prevColor[2], prevColor[3]);
            }
        }
        return true;
    }

    /** 用已绑定的专用着色器画带 UV 的屏幕 quad（客户端顶点数组，属性 Position = 0 / UV0 = 1）。 */
    private static void drawShaderQuad(float x0, float y0, float x1, float y1,
                                       float u0, float u1, float vTop, float vBottom) {
        FloatBuffer positions = BufferUtils.createFloatBuffer(12);
        positions.put(x0).put(y1).put(0.0F);   // 左下
        positions.put(x1).put(y1).put(0.0F);   // 右下
        positions.put(x1).put(y0).put(0.0F);   // 右上
        positions.put(x0).put(y0).put(0.0F);   // 左上
        positions.flip();
        FloatBuffer uvs = BufferUtils.createFloatBuffer(8);
        uvs.put(u0).put(vBottom);
        uvs.put(u1).put(vBottom);
        uvs.put(u1).put(vTop);
        uvs.put(u0).put(vTop);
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
    }

    /** 1.12 固定管线兜底（仅 full）：纹理 quad，当前颜色 alpha = opacity（纹理 alpha 会透底）。 */
    private static void drawFixedQuad(float x0, float y0, float x1, float y1,
                                      float u0, float u1, float vTop, float vBottom) {
        GlStateManager.glBegin(GL11.GL_QUADS);
        GlStateManager.glTexCoord2f(u0, vBottom);
        GlStateManager.glVertex3f(x0, y1, 0.0F);   // 左下
        GlStateManager.glTexCoord2f(u1, vBottom);
        GlStateManager.glVertex3f(x1, y1, 0.0F);   // 右下
        GlStateManager.glTexCoord2f(u1, vTop);
        GlStateManager.glVertex3f(x1, y0, 0.0F);   // 右上
        GlStateManager.glTexCoord2f(u0, vTop);
        GlStateManager.glVertex3f(x0, y0, 0.0F);   // 左上
        GlStateManager.glEnd();
    }

    /** 遮罩几何判定结果。 */
    private enum MaskCheck {
        /** 几何有效（宽高 / 半径 &gt; 0）。 */
        OK,
        /** 覆盖率为 0（rect 宽或高 = 0 / circle 半径 = 0）：正常显露起点，静默跳过。 */
        ZERO,
        /** 非法（未知 shape / 非有限 / 负尺寸）：报错跳过。 */
        BAD
    }

    /**
     * 非 full 遮罩的几何判定：零尺寸 = coverage 0（正常显露起点），非有限 / 负值 / 未知 shape = 数据错误。
     * 中心允许越界（数据语义），故不检查范围。
     */
    private static MaskCheck checkMask(LaneMask mask) {
        int shape = mask.shape();
        if (shape != LaneMask.SHAPE_RECT && shape != LaneMask.SHAPE_CIRCLE) {
            return MaskCheck.BAD;
        }
        if (!Float.isFinite(mask.x()) || !Float.isFinite(mask.y())) {
            return MaskCheck.BAD;
        }
        if (shape == LaneMask.SHAPE_RECT) {
            float w = mask.width();
            float h = mask.height();
            if (!Float.isFinite(w) || !Float.isFinite(h) || w < 0.0F || h < 0.0F) {
                return MaskCheck.BAD;
            }
            return w == 0.0F || h == 0.0F ? MaskCheck.ZERO : MaskCheck.OK;
        }
        float radius = mask.radius();
        if (!Float.isFinite(radius) || radius < 0.0F) {
            return MaskCheck.BAD;
        }
        return radius == 0.0F ? MaskCheck.ZERO : MaskCheck.OK;
    }

    /**
     * 写入遮罩 uniform：每 lane 全量覆盖（含 full 的显式复位，防上一 lane 的脏值）。
     * 几何全部按主 framebuffer 物理像素写入（{@code gl_FragCoord} 口径）：归一化中心 / 宽高 / 短边半径
     * 在此乘 {@code screenW / screenH / min(screenW, screenH)}，circle 在非正方形窗口仍是真圆。
     * full 时 shape=0，其余几何仍写回全窗口默认值；非 full 时另一形状的参数显式归位。
     * 调用前着色器必须已绑定（{@code glUniform} 作用于当前程序）。
     *
     * @return {@code false} = 非 full 但着色器缺少必要 uniform（调用方报错跳过，不伪造无遮罩输出）
     */
    private static boolean setMaskUniforms(BlitShader shader, LaneMask mask, boolean fullMask,
                                           int screenW, int screenH) {
        int shape = shader.uniform("MaskShape");
        int center = shader.uniform("MaskCenter");
        int halfSize = shader.uniform("MaskHalfSize");
        int radius = shader.uniform("MaskRadius");
        int screen = shader.uniform("ScreenSize");
        if (!fullMask && (shape < 0 || center < 0 || halfSize < 0 || radius < 0 || screen < 0)) {
            return false;
        }
        float w = screenW;
        float h = screenH;
        float shortSide = Math.min(w, h);
        if (fullMask) {
            // 全窗口默认值（shape=0 时 shader 不读，但显式归位，防槽位 / 上一 lane 的脏 uniform）
            if (shape >= 0) {
                GL20.glUniform1f(shape, (float) LaneMask.SHAPE_FULL);
            }
            if (center >= 0) {
                GL20.glUniform2f(center, w * 0.5F, h * 0.5F);
            }
            if (halfSize >= 0) {
                GL20.glUniform2f(halfSize, w * 0.5F, h * 0.5F);
            }
            if (radius >= 0) {
                GL20.glUniform1f(radius, shortSide * 0.5F);
            }
        } else if (mask.shape() == LaneMask.SHAPE_RECT) {
            GL20.glUniform1f(shape, (float) LaneMask.SHAPE_RECT);
            GL20.glUniform2f(center, mask.x() * w, mask.y() * h);
            GL20.glUniform2f(halfSize, mask.width() * w * 0.5F, mask.height() * h * 0.5F);
            GL20.glUniform1f(radius, shortSide * 0.5F);   // circle 专用，显式归位
        } else {
            GL20.glUniform1f(shape, (float) LaneMask.SHAPE_CIRCLE);
            GL20.glUniform2f(center, mask.x() * w, mask.y() * h);
            GL20.glUniform2f(halfSize, w * 0.5F, h * 0.5F);   // rect 专用，显式归位
            GL20.glUniform1f(radius, mask.radius() * shortSide);
        }
        if (screen >= 0) {
            GL20.glUniform2f(screen, w, h);
        }
        return true;
    }

    /** 写入不透明度 uniform（着色器声明了 {@code ColorModulator} 时）。 */
    private static void uploadColorModulator(BlitShader shader, float opacity) {
        int location = shader.uniform("ColorModulator");
        if (location >= 0) {
            GL20.glUniform4f(location, 1.0F, 1.0F, 1.0F, opacity);
        }
    }

    /** 上传投影 / 模型视图矩阵（着色器声明了 {@code ProjMat} / {@code ModelViewMat} 时）。 */
    private static void uploadMatrices(BlitShader shader, int width, int height) {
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
     * 守门跳过的限频告警：同一失败点 5 秒一条，抑制次数合并到下一次输出（逐帧复现的失败不刷屏）。
     * 只报告「不该画」的失败；{@code opacity ≤ 0} 的叠化到 0 是正常路径，不经过本方法。
     */
    private static void reportSkipped(String what) {
        ErrorLog.logRateLimited("Render", "lane-compose-skip", 5000L,
                "lane 合成跳过（主画面保持基画面）：" + what);
    }

    /**
     * 取（必要时创建）合成 blit 着色器程序 {@code ic_lane_blit}；资源重载（换资源包等）后重建：
     * 旧程序 {@code close()} 释放其 GL program，随后按新资源重新编译。
     * 加载失败只记一次（同一资源周期内不重试）：full 退回固定管线，非 full 遮罩报错跳过。
     * 资产走 {@code minecraft} 命名空间（{@code assets/minecraft/shaders/core/}），与 {@code ic_color_adjust}
     * 同源同约束。
     */
    private static BlitShader blitShader(Minecraft mc) {
        IResourceManager resources = mc.getResourceManager();
        if (blitShaderSource != resources) {
            if (blitShader != null) {
                blitShader.close();
                blitShader = null;
            }
            blitShaderSource = resources;
            try {
                blitShader = new BlitShader(resources, SHADER_NAME);
            } catch (IOException | RuntimeException e) {
                // 资源缺失 / 语法错误 / uniform 不匹配：同一资源周期内不重试
                ErrorLog.log("Render", "lane 合成着色器加载失败（" + SHADER_NAME + "）："
                        + "本资源周期内退回固定管线（lane 纹理 alpha 会透底），"
                        + "检查 assets/minecraft/shaders/core/" + SHADER_NAME + ".*", e);
            }
        }
        return blitShader;
    }

    /**
     * 1.12.2 着色器程序封装（LWJGL2 / GL20）：读资源源码 → 编译 → 链接 → 缓存 uniform 位置。
     * 属性位置绑定 Position = 0 / UV0 = 1，采样器 {@code Sampler0} 固定到纹理单元 0。
     */
    private static final class BlitShader {

        private int programId;
        private final Map<String, Integer> uniformCache = new HashMap<>();

        BlitShader(IResourceManager resources, String name) throws IOException {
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
                int sampler = GL20.glGetUniformLocation(id, "Sampler0");
                if (sampler >= 0) {
                    GL20.glUniform1i(sampler, 0);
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
