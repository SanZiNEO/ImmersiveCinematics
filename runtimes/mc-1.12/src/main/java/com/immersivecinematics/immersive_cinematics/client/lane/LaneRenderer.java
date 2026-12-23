package com.immersivecinematics.immersive_cinematics.client.lane;

import com.immersivecinematics.immersive_cinematics.api.CameraState;
import com.immersivecinematics.immersive_cinematics.client.dimension.DimensionView;
import com.immersivecinematics.immersive_cinematics.client.dimension.DimensionViews;
import com.immersivecinematics.immersive_cinematics.client.post.ColorAdjustParams;
import com.immersivecinematics.immersive_cinematics.client.post.ColorAdjustPass;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import com.immersivecinematics.immersive_cinematics.util.FatalErrors;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.renderer.ActiveRenderInfo;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.culling.ICamera;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.client.renderer.texture.ITextureObject;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher;
import net.minecraft.client.shader.Framebuffer;
import net.minecraft.entity.Entity;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.BlockRenderLayer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraftforge.client.ForgeHooksClient;
import net.minecraftforge.fml.relauncher.ReflectionHelper;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.util.glu.Project;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 多 lane 渲染底层：每条 lane 一个独立相机姿态 + 内容开关，复用 1.12.2 的 {@code RenderGlobal}
 * 整尺寸渲进共用的离屏 {@code Framebuffer}（顺序复用）；GUI / 手 / HUD 天然不在世界渲染内。
 * 每 lane 流程：lane FBO 绑定 → 相机矩阵 / 投影 / 视锥 → 天空 / 地形 / 实体 / 粒子 / 天气
 * → lane 级调色（可选）→ 交给 {@link Sink} 合成。
 * lane 级调色顺序固定：lane 渲染 → lane 调色 → 合成（opacity / dest / source / 遮罩）→ 全部 lane 完成后 →
 * master 调色。
 * alpha 契约：lane 级调色只动 RGB、alpha 逐位直通（定义点见 {@code ic_color_adjust.fsh}）。
 * 参数为空 / 恒等 / 着色器不可用时不跑调色，交合成的仍是 lane FBO——默认零差异。
 * 普通 lane 共用一张离屏缓冲；光影包（Iris / Oculus）在 1.12.2 不存在，相关接口由 {@link ShaderCompat} /
 * {@link ViewScope} 以安全 no-op 保留。
 * 跨维度视图兼容性由 {@link DimensionViews} 判定；不支持或渲染失败时按 {@code written = false} 跳过。
 *
 * 1.12.2 适配：{@code RenderTarget/TextureTarget} → {@code Framebuffer}；{@code RenderSystem} /
 * {@code PoseStack} → 固定管线 {@code GlStateManager} 矩阵；{@code LevelRenderer.renderLevel} →
 * {@code RenderGlobal} 的 setupTerrain / renderBlockLayer / renderEntities 组合；相机由临时合成的
 * {@code LaneCameraEntity} 作为渲染视角实体（只用于渲染，不加入世界）。1.12 没有 mixin：
 * 透传 {@code EntityRenderer} 的私有雾 / 天气方法用 Forge {@code ReflectionHelper} 按 SRG 名查找。
 */
public final class LaneRenderer {

    /** 一次失败判定的 GL 错误排空上限（防病态驱动下死循环；超过就按「有错误」处理）。 */
    private static final int MAX_DRAINED_ERRORS = 16;

    /** lane 渲染失败的限频间隔（毫秒）：失败逐帧复现，不限频会刷屏。 */
    private static final long FAILURE_LOG_INTERVAL_MS = 5000L;

    /** 单条 lane 失败后退避的基础间隔 / 上限（毫秒）；指数退避有界重探。 */
    private static final long RETRY_BASE_MS = 1000L;
    private static final long RETRY_MAX_MS = 30000L;

    /** 非 1286 的渲染失败连续达到该次数才熔断；1286 / FBO 不完整单次即熔断。 */
    private static final int CONSECUTIVE_FAILURE_LIMIT = 3;

    /** 指数退避最大档位（1s 起翻倍，最高 32s，再夹到 RETRY_MAX_MS）。 */
    private static final int MAX_BACKOFF_SHIFT = 6;

    /** 全局单例接入点（渲染线程访问）。 */
    public static final LaneRenderer INSTANCE = new LaneRenderer();

    /** 光影模组存在性（Iris / Oculus 都提供 {@code IrisApi}）：只用于诊断，不做任何注入。 */
    private static final String IRIS_API = "net.irisshaders.iris.api.v0.IrisApi";

    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/LaneRenderer");

    /**
     * lane 内容开关。默认全关（{@link #WORLD_ONLY}）——副画面只要世界地形；
     * 实体 / 粒子 / 天空 / 天气按需打开。
     */
    public static final class LaneContent {
        private final boolean entities;
        private final boolean particles;
        private final boolean sky;
        private final boolean weather;

        public LaneContent(boolean entities, boolean particles, boolean sky, boolean weather) {
            this.entities = entities;
            this.particles = particles;
            this.sky = sky;
            this.weather = weather;
        }

        /** 只有地形（+ 雾色背景）：默认档。 */
        public static final LaneContent WORLD_ONLY = new LaneContent(false, false, false, false);

        /** 全开：与主画面同内容（调试 / 压测用）。 */
        public static final LaneContent FULL = new LaneContent(true, true, true, true);

        public boolean entities() {
            return entities;
        }

        public boolean particles() {
            return particles;
        }

        public boolean sky() {
            return sky;
        }

        public boolean weather() {
            return weather;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof LaneContent)) return false;
            LaneContent that = (LaneContent) other;
            return entities == that.entities && particles == that.particles
                    && sky == that.sky && weather == that.weather;
        }

        @Override
        public int hashCode() {
            int result = entities ? 1 : 0;
            result = 31 * result + (particles ? 1 : 0);
            result = 31 * result + (sky ? 1 : 0);
            result = 31 * result + (weather ? 1 : 0);
            return result;
        }

        @Override
        public String toString() {
            return "LaneContent[entities=" + entities + ", particles=" + particles
                    + ", sky=" + sky + ", weather=" + weather + "]";
        }
    }

    /**
     * 一条活跃 lane 的非空维度视图快照（只读）：客户端 tick 据此向服务端上报「该维度需要在相机附近
     * 流式加载区块 / 实体」。只包含 {@code dimension} 非空的 lane（空串 = 玩家当前维度，走原版连接）。
     */
    public static final class LaneView {
        private final String viewId;
        private final String dimension;
        private final Vec3d position;

        public LaneView(String viewId, String dimension, Vec3d position) {
            this.viewId = viewId;
            this.dimension = dimension;
            this.position = position;
        }

        public String viewId() {
            return viewId;
        }

        public String dimension() {
            return dimension;
        }

        public Vec3d position() {
            return position;
        }
    }

    /**
     * 每条 lane 渲染完成后的回调——合成层在这里把画面贴到屏幕（实现见 {@link LaneCompositor}）。
     * 必须当帧消费：所有 lane 共用同一张离屏缓冲，回调返回后缓冲会被下一条 lane 覆盖。
     */
    @FunctionalInterface
    public interface Sink {
        /**
         * @param index   该 lane 的序号（合成顺序）
         * @param target  该 lane 本帧的画面（合成层取其颜色纹理上屏）
         * @param written 本帧是否被写满；{@code false} = 渲染失败 / 未写，合成层必须跳过该 lane
         */
        void laneRendered(int index, Framebuffer target, boolean written);
    }

    /** 一个 lane 槽位：本帧相机状态 + 内容开关 + lane 级调色 + 渲染维度 + 调试用相机 id + 渲染用视角实体。 */
    public static final class Lane {

        private CameraState state;
        private LaneContent content = LaneContent.WORLD_ONLY;
        private ColorAdjustParams adjust;
        private String dimension;
        private String captureId;
        /** 本帧该 lane 的视图：{@link DimensionViews#MAIN} = 玩家当前维度；{@code null} = 目标视图不可用。 */
        private DimensionView view;
        /** 本帧视图解析失败（{@link DimensionViews#acquire} 返回 {@code null}）：渲染时按失败跳过该 lane。 */
        private boolean viewFailed;
        /** 本帧视角作用域键：有租约 = {@link CameraLease#viewKey()}；回退 = {@code captureId}（目标视图带 {@code @维度}）。 */
        private String viewKey;
        /** 本帧相机租约（片段级身份 + 剔除槽）；{@code null} = 无租约（链输出等回退路径）。 */
        private CameraLease lease;
        /** 无租约时的回退剔除槽（惰性创建、跨帧持有、停播归还池）；有租约时由租约持有。 */
        private LaneCullSlot cull;
        /** 失败熔断：重探时刻（nanoTime；0 = 未熔断）、连续失败数、退避档位。 */
        private long retryAtNanos;
        private int consecutiveFailures;
        private int backoffSteps;
        /** 熔断记账时的离屏缓冲代际 / 视角键：任一变化即允许立即重探。 */
        private int failureGeneration = -1;
        private String failureViewKey;
        /** 1.12.2 渲染视角实体（惰性创建；只在 lane pass 内临时作为渲染视角）。 */
        private LaneCameraEntity cameraEntity;

        /** 本帧相机状态；槽位未激活时为 {@code null}。 */
        public CameraState state() {
            return state;
        }

        /** 本帧内容开关。 */
        public LaneContent content() {
            return content;
        }

        /**
         * 本帧该 lane 的渲染维度（片段 {@code dimension}）；空串 / {@code null} = 玩家当前维度。
         * 非空 = 从该维度渲染这条 lane（世界 / 实体数据由服务端流式提供），玩家本身不跨维度。
         */
        public String dimension() {
            return dimension;
        }

        /**
         * 本帧该 lane 的相机 id（调试捕获用文件名口径，见 {@link LaneDebugCapture}）；
         * {@code null} = 生产者没给 id，捕获侧回退 {@code lane<序号>}。
         */
        public String captureId() {
            return captureId;
        }

        /**
         * 本帧的 lane 级调色参数（来自该 lane 的相机片段）；{@code null} = 无，渲染完直接进合成，不跑调色 pass。
         */
        public ColorAdjustParams adjust() {
            return adjust;
        }

        /** 本帧该 lane 的视图（{@link DimensionViews#MAIN} = 玩家当前维度）；未解析 / 解析失败时为 {@code null}。 */
        public DimensionView view() {
            return view;
        }

        /** 本帧视图解析是否失败（目标视图不可用：维度缺失 / 非法 id）；诊断用。 */
        public boolean viewFailed() {
            return viewFailed;
        }
    }

    private final List<Lane> lanes = new ArrayList<Lane>();
    private int activeCount;
    private Sink sink;
    private Framebuffer target;
    /** 共享 lane FBO 的重建代际：创建 / resize 时递增，用于重置失败熔断。 */
    private int targetGeneration;
    /** lane 级调色的输出缓冲（有 lane 级调色时才创建；与 {@link #target} 同尺寸 / 同重建口径）。 */
    private Framebuffer adjustTarget;
    /** 光影模组（Iris / Oculus）存在性；{@code null} = 未检测。只用于诊断。 */
    private Boolean shaderModPresent;

    /** 当前正在渲染的 lane 的内容开关；lane pass 之外为 {@code null}（主画面不受内容开关影响）。 */
    private static LaneContent activeContent;

    /** 当前 lane 的调试 id（阶段探针文件命名用）；lane pass 之外为 {@code null}。 */
    private static String activeLaneCaptureId;

    /**
     * 当前 lane 的序号；lane pass 之外为 {@code -1}。诊断用：同一条 CAMERA 轨道的上下两个 lane 共用
     * {@link #activeLaneCaptureId}，只有序号能区分。
     */
    private static int activeLaneIndex = -1;

    /** 当前 lane 的相机状态（阶段探针元数据用）；lane pass 之外为 {@code null}。 */
    private static CameraState activeLaneState;

    /**
     * 诊断用的内容档覆盖（性能对比 FULL / WORLD_ONLY）：{@code null} = 用生产者传入的正式档
     * （正式路径恒 {@code FULL}）；只由诊断 manifest 用例设置 / 复位，不改变生产默认。
     */
    private static LaneContent diagnosticContentOverride;

    /**
     * 是否正处在主画面自己那一次描边调用内（保留跨版本接口；1.12 无 mixin，原版描边不被拦截）。
     */
    private static boolean mainOutlinePass;

    /** 本帧实际换入剔除状态的 bridge（异常兜底用）。 */
    private static LaneCullBridge activeCullBridge;

    /** {@code RenderGlobal.setupTerrain} 的帧序号（单调递增）。 */
    private static int terrainFrame;

    private LaneRenderer() {
    }

    // ===== lane 注册（由脚本 lane 驱动调用）=====

    /**
     * 取（必要时创建）第 {@code index} 个 lane 槽位。
     * 槽位及其相机实体跨帧复用——停用再激活不会换实例。
     */
    public Lane lane(int index) {
        while (lanes.size() <= index) {
            lanes.add(new Lane());
        }
        return lanes.get(index);
    }

    /**
     * 激活 / 更新一条 lane；{@code state == null} = 停用该槽位。
     *
     * @param content   内容开关（{@code null} 视为 {@link LaneContent#WORLD_ONLY}）
     * @param adjust    lane 级调色参数（{@code null} = 无：渲染完直接进合成，不跑调色 pass）
     * @param dimension 该 lane 的渲染维度（片段 {@code dimension}；空串 / {@code null} = 玩家当前维度，
     *                  非空 = 从该维度渲染这条 lane，玩家本身不跨维度）
     * @param captureId 相机 id（调试捕获文件名口径；{@code null} = 回退 {@code lane<序号>}）
     * @param lease     该 lane 的相机租约（片段级视角身份 + 剔除槽）；{@code null} = 无租约，走旧回退路径
     */
    public void setLane(int index, CameraState state, LaneContent content, ColorAdjustParams adjust,
                        String dimension, String captureId, CameraLease lease) {
        Lane lane = lane(index);
        if (state == null) {
            deactivate(lane);
            return;
        }
        // 槽位从「无租约回退」切到「有租约」：旧回退剔除槽立即归还，避免两套槽同时占着。
        // 租约槽不在这里归还：它归 CameraLeasePool 所有，deactivate 时已断开引用。
        if (lease != null && lane.lease == null && lane.cull != null) {
            LaneCullSlots.release(lane.cull);
            lane.cull = null;
        }
        boolean wasActive = lane.state != null;
        lane.state = state;
        LaneContent override = diagnosticContentOverride;
        lane.content = override != null ? override
                : (content != null ? content : LaneContent.WORLD_ONLY);
        lane.adjust = adjust;
        lane.dimension = dimension;
        lane.captureId = captureId;
        lane.lease = lease;
        if (!wasActive) {
            activeCount++;
        }
    }

    /**
     * 诊断用例的内容档覆盖（性能对比 FULL / WORLD_ONLY）：{@code null} = 恢复正常生产者档。
     * 只应在诊断 manifest 用例的起止设置 / 复位；生产路径恒为 {@code null}。
     */
    public static void setDiagnosticContentOverride(LaneContent content) {
        diagnosticContentOverride = content;
    }

    /** 停用全部 lane（保留槽位与相机实体）。生产者本帧没有 lane 时调用；无活跃 lane 时零开销。 */
    public void clear() {
        if (activeCount == 0) {
            return;
        }
        for (int i = 0; i < lanes.size(); i++) {
            deactivate(lanes.get(i));
        }
    }

    private void deactivate(Lane lane) {
        if (lane.state != null) {
            lane.state = null;
            lane.adjust = null;
            lane.dimension = null;
            lane.captureId = null;
            lane.view = null;
            lane.viewFailed = false;
            // 视角身份随租约走：停用即清，下一帧 prepareViews 按新租约重算
            lane.viewKey = null;
            // 租约槽归 CameraLeasePool：这里只断开引用，由租约归还时统一 release，避免双重归还
            if (lane.lease != null) {
                lane.cull = null;
            }
            lane.lease = null;
            resetFailure(lane);
            activeCount--;
        }
    }

    /** 设置合成回调（{@code null} = 不合成）。 */
    public void setSink(Sink sink) {
        this.sink = sink;
    }

    // ===== 每帧驱动 =====

    /**
     * 渲染本帧的全部 lane（挂在主世界渲染之后、原版描边 / 后处理 / GUI 之前）。没有活跃 lane 时不做任何事。
     */
    public void render(Minecraft mc, float partialTick, long nanoTime) {
        if (activeCount == 0) {
            releaseAllCullSlots();
            return;
        }
        if (mc.world == null || mc.player == null) {
            releaseAllCullSlots();
            return;
        }

        // 逐 lane 解析视图（空串 / 当前维度 = MAIN 哨兵，零分配；跨维度 = 目标视图或失败）。
        // 解析失败只记在本帧 lane 上：渲染时按失败跳过该 lane，不影响其他 lane 与主画面。
        prepareViews(mc);

        Framebuffer main = mc.getFramebuffer();
        int width = main.framebufferWidth;
        int height = main.framebufferHeight;
        if (width <= 0 || height <= 0) {
            return;
        }
        Framebuffer fbo;
        boolean pushedProjection = false;
        boolean pushedModelView = false;
        int currentLane = -1;
        String currentCaptureId = null;

        try {
            fbo = offscreenTarget(width, height, main);

            // 保存全局投影 / 模型视图矩阵（1.12 固定管线状态），lane 结束后原样还原
            GlStateManager.matrixMode(GL11.GL_PROJECTION);
            GlStateManager.pushMatrix();
            pushedProjection = true;
            GlStateManager.matrixMode(GL11.GL_MODELVIEW);
            GlStateManager.pushMatrix();
            pushedModelView = true;

            // 调试捕获：推进帧计数、判定本帧是否读回（ICINEMATICS_CAPTURE 门控；关闭时零差异）
            LaneDebugCapture.beginFrame();

            Sink laneSink = this.sink;
            for (int i = 0; i < lanes.size(); i++) {
                Lane lane = lanes.get(i);
                if (lane.state == null) {
                    releaseCullSlot(lane);
                    continue;
                }
                // 调试捕获的相机 id：生产者没给时回退 lane<序号>（文件名安全化在 LaneDebugCapture 内做）
                String captureId = lane.captureId != null ? lane.captureId : "lane" + i;
                currentLane = i;
                activeLaneIndex = i;
                currentCaptureId = captureId;
                // 诊断口径 = 玩家当前有效视距（lane 无独立视距覆盖）
                int diagnosticDistance = mc.gameSettings.renderDistanceChunks;
                // disabled 时 beginLane 返回 0、零分配 / 零 nanoTime
                long laneStart = LaneDiagnostics.beginLane(i, captureId, diagnosticDistance, fbo);
                LaneOutput output;
                try {
                    output = renderLane(mc, lane, captureId, fbo, main, partialTick, nanoTime);
                } catch (Throwable t) {
                    LaneDiagnostics.endLane(i, laneStart, false);
                    throw t;
                }
                LaneDiagnostics.endLane(i, laneStart, output.written());
                if (laneSink != null) {
                    // 失败（written=false）：合成层守门跳过该 lane，主画面保持基画面
                    long compositeStart = LaneDiagnostics.beginComposite(i);
                    try {
                        laneSink.laneRendered(i, output.target(), output.written());
                    } finally {
                        LaneDiagnostics.endComposite(i, compositeStart);
                    }
                }
            }
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Render", "lane-render", FAILURE_LOG_INTERVAL_MS,
                    "lane 渲染循环异常（lane=" + currentLane + ", capture=" + currentCaptureId
                            + ", lanes=" + lanes.size() + "）：本帧停止后续 lane，主画面保持基画面", e);
        } finally {
            activeContent = null;
            activeLaneCaptureId = null;
            activeLaneIndex = -1;
            activeLaneState = null;
            ForgeHooksClient.setRenderPass(-1);
            // 还原 lane pass 期间被临时改写的全局矩阵状态
            if (pushedModelView) {
                GlStateManager.matrixMode(GL11.GL_MODELVIEW);
                GlStateManager.popMatrix();
            }
            if (pushedProjection) {
                GlStateManager.matrixMode(GL11.GL_PROJECTION);
                GlStateManager.popMatrix();
            }
            GlStateManager.matrixMode(GL11.GL_MODELVIEW);
            main.bindFramebuffer(false);
            GlStateManager.viewport(0, 0, width, height);
            GlStateManager.colorMask(true, true, true, true);
            GlStateManager.depthMask(true);
            GlStateManager.enableDepth();
            GlStateManager.enableCull();
            GlStateManager.disableBlend();
            GlStateManager.enableTexture2D();
            GlStateManager.disableFog();
            GlStateManager.shadeModel(7424);
            // 异常兜底：弹的是本帧实际换入过的 bridge（跨维度 lane 的目标渲染器与 mc.renderGlobal 不同），
            // 保证槽全部弹净、字段回到原版值（正常路径已在各自 finally 配对弹出）
            LaneCullBridge cullBridge = activeCullBridge;
            if (cullBridge != null) {
                activeCullBridge = null;
                cullBridge.ic$popAllLaneCullStates();
            }
            ViewScope.restoreMain(ShaderCompat.activePipeline());
        }
    }

    /**
     * 逐 lane 解析本帧视图并缓存到 lane 上：空串 / 玩家当前维度 = {@link DimensionViews#MAIN}（零分配、零切换）；
     * 其他维度 = 目标视图（首次创建）或 {@code null}（本帧该 lane 跳过）。
     */
    private void prepareViews(Minecraft mc) {
        int viewDistance = mc.gameSettings.renderDistanceChunks;
        for (int i = 0; i < lanes.size(); i++) {
            Lane lane = lanes.get(i);
            if (lane.state == null) {
                continue;
            }
            DimensionView view;
            try {
                view = DimensionViews.acquire(mc, lane.dimension());
            } catch (Exception e) {
                // 解析在渲染边界内：单条 lane 的异常不得打断整帧（该 lane 本帧跳过，其他 lane 照常）
                FatalErrors.rethrowIfFatal(e);
                ErrorLog.logRateLimited("Render", "dimension-acquire", FAILURE_LOG_INTERVAL_MS,
                        "跨维度视图解析异常（lane=" + i + "，维度=" + lane.dimension() + "）：该 lane 本帧跳过", e);
                view = null;
            }
            lane.view = view;
            lane.viewFailed = view == null;
            String captureId = lane.captureId != null ? lane.captureId : "lane" + i;
            // 有租约：视角键 = 槽位 + 代际（+ 维度），片段结束即失效；无租约：沿用 captureId 回退
            lane.viewKey = lane.lease != null ? lane.lease.viewKey() : viewKey(lane, captureId);
            if (view != null && !view.isMain()) {
                view.updateViewCenter(lane.state.position(), viewDistance);
            }
        }
    }

    /** 视角作用域键：目标视图追加 {@code @维度}（同名相机在不同维度各自保存一份历史快照）。 */
    private static String viewKey(Lane lane, String captureId) {
        DimensionView view = lane.view;
        return view == null || view.isMain() ? captureId : captureId + "@" + lane.dimension();
    }

    /** 该 lane 的剔除槽：有租约 = 租约独占槽；无租约 = 惰性创建的回退槽。没有 bridge 时不会被调用。 */
    private static LaneCullSlot cullSlot(Lane lane) {
        if (lane.lease != null) {
            return lane.lease.cull();
        }
        LaneCullSlot slot = lane.cull;
        if (slot == null) {
            slot = LaneCullSlots.acquire();
            lane.cull = slot;
        }
        return slot;
    }

    /** 停播归还回退槽（有租约时槽位归租约池，由 {@code CameraLeasePool.release} 归还）。 */
    private static void releaseCullSlot(Lane lane) {
        if (lane.lease != null) {
            return;
        }
        LaneCullSlot slot = lane.cull;
        if (slot != null) {
            lane.cull = null;
            LaneCullSlots.release(slot);
        }
    }

    /** 停播 / 世界卸载：归还全部 lane 的剔除槽。 */
    private void releaseAllCullSlots() {
        for (int i = 0; i < lanes.size(); i++) {
            releaseCullSlot(lanes.get(i));
        }
    }

    /**
     * 一条 lane 的完整渲染（整尺寸进离屏缓冲）。
     * 失败判定（fail-safe 直通）：只在「缓冲有颜色纹理 + FBO 完整 + 全程无 GL 错误（含异常）」时返回
     * {@code written = true}；否则 {@code written = false}（{@code target} 内容不可用）并限频告警——
     * 合成层据此跳过该 lane，主画面保持基画面。检查全是状态查询，无读回 / 无同步等待。
     *
     * @return 交给合成层的画面：无 lane 级调色 = {@code fbo}；有 = 调色后的 {@link #adjustTarget(int, int)}
     */
    private LaneOutput renderLane(Minecraft mc, Lane lane, String captureId,
                                  Framebuffer fbo, Framebuffer main, float partialTick, long nanoTime) {
        CameraState state = lane.state;

        // 本帧视图：MAIN = 玩家当前维度（走原来的 mc.world / mc.renderGlobal 口径）；
        // 目标视图 = 独立 WorldClient / RenderGlobal；解析失败 = 本 lane 跳过。
        DimensionView view = lane.view;
        if (view == null) {
            reportLaneFailure(captureId, lane.viewFailed
                    ? "跨维度视图不可用（维度 " + lane.dimension() + "）"
                    : "lane 视图未解析（内部状态）", null);
            return new LaneOutput(fbo, false);
        }
        if (!OpenGlHelper.isFramebufferEnabled()) {
            reportLaneFailure(captureId, "当前环境未启用 framebuffer，无法离屏渲染 lane", null);
            return new LaneOutput(fbo, false);
        }
        // 缓冲没有颜色纹理：采样只会得到黑（GL 不报错），渲染与合成都没有意义
        if (fbo == null || fbo.framebufferTexture <= 0) {
            reportLaneFailure(captureId, "lane 缓冲没有颜色纹理（纹理名 = 0）", null);
            return new LaneOutput(fbo, false);
        }
        // 失败熔断中：本帧不重撞 GL，等退避窗口到期或有界重探；其他 lane 不受影响。
        if (failureBlocked(lane)) {
            return new LaneOutput(fbo, false);
        }
        // 本 lane 的 GL 错误从零开始计：先清掉进入前的积压（别的模块 / 上一条 lane 留下的）。
        drainGlErrors();

        boolean crossDimension = !view.isMain();
        WorldClient prevWorld = mc.world;
        RenderGlobal prevRenderGlobal = mc.renderGlobal;
        Entity prevViewEntity = mc.getRenderViewEntity();
        RenderManager renderManager = mc.getRenderManager();
        WorldClient viewWorld = crossDimension ? view.level() : mc.world;
        RenderGlobal renderer = crossDimension ? view.renderer() : mc.renderGlobal;
        if (viewWorld == null || renderer == null) {
            reportLaneFailure(captureId, "跨维度视图缺失世界或渲染器（维度 " + lane.dimension() + "）", null);
            return new LaneOutput(fbo, false);
        }

        // per-lane 可见集合：bridge 在位时换入该 lane 的候选集 / 可见集合 / 门闩；缺位时不换状态，继续同一路径渲染。
        LaneCullBridge cullBridge = renderer instanceof LaneCullBridge ? (LaneCullBridge) renderer : null;
        if (cullBridge != null) {
            cullBridge.ic$pushLaneCullState(cullSlot(lane));
            activeCullBridge = cullBridge;
        }
        activeContent = lane.content;
        activeLaneCaptureId = captureId;
        activeLaneState = state;

        boolean rendered = false;
        try {
            // Iris 恒不存在：enterLane 恒返回 false；保留调用点与跨版本语义
            ViewScope.enterLane(lane.viewKey, renderer, mc);
            fbo.bindFramebuffer(true);
            // FBO 不完整 / 深度附件缺失（附件丢失 / 重建失败 / 尺寸非法）→ 驱动会丢掉绘制、留下未写内容：
            // 连画都不画，直接判失败。
            int initialStatus = framebufferStatus(fbo);
            if (fbo.depthBuffer <= 0 || initialStatus != GL30.GL_FRAMEBUFFER_COMPLETE) {
                noteFailure(lane, false, true);
                reportLaneFailure(captureId, "lane FBO 不完整或缺少深度附件，未开始绘制 — "
                        + describeFramebuffer(fbo, "渲染前"), null);
                return new LaneOutput(fbo, false);
            }

            if (crossDimension) {
                // 目标视图：整段 pass 把全局 world / renderGlobal / 渲染分发器指向目标维度。
                mc.world = viewWorld;
                mc.renderGlobal = renderer;
                renderManager.setWorld(viewWorld);
                TileEntityRendererDispatcher.instance.setWorld(viewWorld);
            }

            // 该 lane 的渲染视角实体：位置 = 相机状态位置（眼位），朝向 = yaw/pitch，眼高 0。
            LaneCameraEntity cameraEntity = laneCameraEntity(lane, viewWorld);
            Vec3d pos = state.position();
            cameraEntity.place(viewWorld, pos.x, pos.y, pos.z, state.yaw(), state.pitch());
            mc.setRenderViewEntity(cameraEntity);

            // 光照贴图（跨维度目标视图用目标世界重算；无变更时原版方法自身早退）
            RendererHooks.updateLightmap(mc, partialTick);
            // 雾色（同时给 FBO 清屏色设好 RGB）；1.12 的雾由 EntityRenderer 私有方法按当前渲染实体 / 世界计算
            RendererHooks.updateFogColor(mc, partialTick);
            float[] clearColor = readClearColor(viewWorld, partialTick);
            // lane 清屏 alpha 抬到 1：未覆盖区 = 实心雾色（与 1.21 lane pass 口径一致）
            GlStateManager.clearColor(clearColor[0], clearColor[1], clearColor[2], 1.0F);
            GlStateManager.depthMask(true);
            GlStateManager.colorMask(true, true, true, true);
            GlStateManager.enableDepth();
            GlStateManager.enableTexture2D();
            GlStateManager.clear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);

            setupLaneProjection(mc, state, fbo, MathHelper.SQRT_2);
            setupLaneModelView(state);
            ActiveRenderInfo.updateRenderInfo(cameraEntity, mc.gameSettings.thirdPersonView == 2);
            // 1.12.2 实体渲染用 RenderManager.viewerPos 做相机相对偏移；不刷新会把实体（含玩家模型）
            // 按主画面相机的位置画到错误坐标（lane 相机与玩家相机不同时模型消失 / 错位）。
            renderManager.cacheActiveRenderInfo(viewWorld, mc.fontRenderer, cameraEntity, cameraEntity,
                    mc.gameSettings, partialTick);

            LaneContent content = lane.content;
            int pass = 2;

            // 天空（内容开关：sky）
            if (content.sky()) {
                RendererHooks.setupFog(mc, -1, partialTick);
                setupLaneProjection(mc, state, fbo, 2.0F);
                setupLaneModelView(state);
                renderer.renderSky(partialTick, pass);
                setupLaneProjection(mc, state, fbo, MathHelper.SQRT_2);
                setupLaneModelView(state);
            }

            RendererHooks.setupFog(mc, 0, partialTick);
            GlStateManager.enableCull();
            GlStateManager.enableDepth();
            GlStateManager.depthMask(true);
            GlStateManager.enableTexture2D();

            // 该 lane 自己的视锥（GL 投影 / 模型视图已设为 lane 相机）
            ICamera icamera = new Frustum();
            icamera.setPosition(pos.x, pos.y, pos.z);
            BlockPos eyePos = new BlockPos(pos.x, pos.y, pos.z);
            IBlockState eyeState = viewWorld.getBlockState(eyePos);
            boolean spectator = mc.player.isSpectator()
                    || (eyeState.isOpaqueCube() && eyeState.isFullCube());
            renderer.setupTerrain(cameraEntity, partialTick, icamera, terrainFrame++, spectator);
            if (crossDimension) {
                // 目标视图的 RenderGlobal 没有原版 EntityRenderer.renderWorldPass 调用者：
                // setupTerrain 只同步编译近处区块，远处区块留在 chunksToUpdate 队列；
                // 补上原版同序的 updateChunks（deadline = 帧时间戳），才会推进编译与上传。
                // 主视图 renderer == mc.renderGlobal 已由原版主循环每帧调用，不重复消耗预算。
                renderer.updateChunks(nanoTime);
            }

            // 地形：SOLID → CUTOUT_MIPPED → CUTOUT（与原版 renderWorldPass 同序）
            RenderHelper.disableStandardItemLighting();
            mc.getTextureManager().bindTexture(TextureMap.LOCATION_BLOCKS_TEXTURE);
            GlStateManager.shadeModel(7425);
            renderer.renderBlockLayer(BlockRenderLayer.SOLID, partialTick, pass, cameraEntity);
            GlStateManager.enableAlpha();
            ITextureObject blocks = mc.getTextureManager().getTexture(TextureMap.LOCATION_BLOCKS_TEXTURE);
            if (blocks != null) {
                blocks.setBlurMipmap(false, mc.gameSettings.mipmapLevels > 0);
            }
            renderer.renderBlockLayer(BlockRenderLayer.CUTOUT_MIPPED, partialTick, pass, cameraEntity);
            if (blocks != null) {
                blocks.restoreLastBlurMipmap();
                blocks.setBlurMipmap(false, false);
            }
            renderer.renderBlockLayer(BlockRenderLayer.CUTOUT, partialTick, pass, cameraEntity);
            if (blocks != null) {
                blocks.restoreLastBlurMipmap();
            }
            GlStateManager.shadeModel(7424);
            GlStateManager.alphaFunc(516, 0.1F);

            // 实体（内容开关：entities）——pass 0
            if (content.entities()) {
                RenderHelper.enableStandardItemLighting();
                ForgeHooksClient.setRenderPass(0);
                renderer.renderEntities(cameraEntity, icamera, partialTick);
                ForgeHooksClient.setRenderPass(0);
                RenderHelper.disableStandardItemLighting();
                // 实体描边 shader 可能把绑定切回主 framebuffer：立刻切回 lane FBO
                rebindLaneFbo(fbo);
            }

            // 粒子（内容开关：particles）
            if (content.particles()) {
                mc.effectRenderer.renderLitParticles(cameraEntity, partialTick);
                RenderHelper.disableStandardItemLighting();
                RendererHooks.setupFog(mc, 0, partialTick);
                mc.effectRenderer.renderParticles(cameraEntity, partialTick);
            }

            // 天气（内容开关：weather）
            GlStateManager.depthMask(false);
            GlStateManager.enableCull();
            RendererHooks.setupFog(mc, 0, partialTick);
            if (content.weather()) {
                RendererHooks.renderRainSnow(mc, partialTick);
            }
            GlStateManager.depthMask(true);

            // 世界边界（原版 renderLevel 始终绘制）
            renderer.renderWorldBorder(cameraEntity, partialTick);

            // 半透明地形 + 实体 pass 1
            RendererHooks.setupFog(mc, 0, partialTick);
            GlStateManager.enableBlend();
            GlStateManager.depthMask(false);
            mc.getTextureManager().bindTexture(TextureMap.LOCATION_BLOCKS_TEXTURE);
            GlStateManager.shadeModel(7425);
            renderer.renderBlockLayer(BlockRenderLayer.TRANSLUCENT, partialTick, pass, cameraEntity);
            if (content.entities()) {
                RenderHelper.enableStandardItemLighting();
                ForgeHooksClient.setRenderPass(1);
                renderer.renderEntities(cameraEntity, icamera, partialTick);
                ForgeHooksClient.setRenderPass(-1);
                RenderHelper.disableStandardItemLighting();
                rebindLaneFbo(fbo);
            }
            GlStateManager.shadeModel(7424);
            GlStateManager.depthMask(true);
            GlStateManager.enableCull();
            GlStateManager.disableBlend();
            GlStateManager.disableFog();

            // 实体描边：1.12 由 RenderGlobal 把描边结果暂存 entityOutlineFramebuffer，
            // 这里在 lane FBO 上按原版调用时机贴回（仅实体开时）
            rebindLaneFbo(fbo);
            if (content.entities()) {
                renderer.renderEntityOutlineFramebuffer();
                rebindLaneFbo(fbo);
            }

            // 渲染后现场采样：GL 错误 + lane FBO 完整性
            GlErrors worldErrors = drainGlErrors();
            int worldStatus = framebufferStatus(fbo);
            ViewScope.LaneIntegrity integrity = ViewScope.takeLaneIntegrityFailure();
            if (integrity != null || worldErrors.any() || worldStatus != GL30.GL_FRAMEBUFFER_COMPLETE) {
                boolean invalidFramebuffer = worldErrors.invalidFramebuffer();
                boolean incompleteFramebuffer = worldStatus != GL30.GL_FRAMEBUFFER_COMPLETE;
                String detail;
                if (integrity != null) {
                    invalidFramebuffer |= integrity.invalidFramebuffer();
                    incompleteFramebuffer |= integrity.incompleteFramebuffer();
                    detail = integrity.detail() + "；世界阶段 " + worldErrors.describe();
                } else {
                    detail = worldErrors.describe() + "；" + describeFramebuffer(fbo, "世界渲染完成后");
                }
                noteFailure(lane, invalidFramebuffer, incompleteFramebuffer);
                reportLaneFailure(captureId, "lane 渲染失败（世界阶段），已跳过调色/合成 — " + detail, null);
                return new LaneOutput(fbo, false);
            }
            rendered = true;
        } catch (RuntimeException e) {
            FatalErrors.rethrowIfFatal(e);
            // 渲染中途抛异常 = 本 lane 的画面未写 / 半写：判失败（合成层跳过），别把半截画面铺上屏。
            GlErrors errors = drainGlErrors();
            int status = framebufferStatus(fbo);
            noteFailure(lane, errors.invalidFramebuffer(), status != GL30.GL_FRAMEBUFFER_COMPLETE);
            reportLaneFailure(captureId, "lane 渲染异常（画面未写 / 半写）— " + errors.describe()
                    + "；" + describeFramebuffer(fbo, "异常退出点 / 还原前"), e);
            return new LaneOutput(fbo, false);
        } finally {
            try {
                ViewScope.exitLane(rendered);
            } finally {
                ForgeHooksClient.setRenderPass(-1);
                activeContent = null;
                activeLaneCaptureId = null;
                activeLaneIndex = -1;
                activeLaneState = null;
                mc.setRenderViewEntity(prevViewEntity);
                if (crossDimension) {
                    mc.world = prevWorld;
                    mc.renderGlobal = prevRenderGlobal;
                    renderManager.setWorld(prevWorld);
                    TileEntityRendererDispatcher.instance.setWorld(prevWorld);
                }
                if (cullBridge != null) {
                    cullBridge.ic$popLaneCullState();
                    activeCullBridge = null;
                }
            }
        }

        // 本帧完整走到这里 = 渲染通过：失败计数归零，之前的退避不再影响后续帧。
        resetFailure(lane);

        // 调试捕获（每相机 raw）：lane 渲染完成、调色之前读回原始 RGBA；失败 lane 已在上方返回，不捕获。
        LaneDebugCapture.onLaneRendered(captureId, fbo);

        // lane 级调色：lane 渲染完成之后、合成之前过一次调色 pass（只动 RGB、alpha 直通）。
        // 结果写进共享 adjustTarget，合成读它而不是 lane FBO；无需调整或调色失败 → 原样返回 lane FBO。
        ColorAdjustParams adjust = lane.adjust;
        if (adjust != null && !adjust.isIdentity()) {
            Framebuffer adjusted = adjustTarget(fbo.framebufferWidth, fbo.framebufferHeight);
            if (ColorAdjustPass.applyTo(fbo, adjusted, adjust, mc)) {
                return new LaneOutput(adjusted, true);
            }
        }
        return new LaneOutput(fbo, true);
    }

    /** 重新绑定 lane FBO 并设回 lane 全尺寸视口。 */
    private static void rebindLaneFbo(Framebuffer fbo) {
        fbo.bindFramebuffer(true);
    }

    /** 从 GL 清屏色读回脚本设置的雾色 RGB（不依赖 1.12 私有雾色字段）。 */
    private static float[] readClearColor(WorldClient world, float partialTick) {
        FloatBuffer buffer = BufferUtils.createFloatBuffer(4);
        try {
            buffer.clear();
            GlStateManager.getFloat(GL11.GL_COLOR_CLEAR_VALUE, buffer);
            float r = buffer.get(0);
            float g = buffer.get(1);
            float b = buffer.get(2);
            if (r != 0.0F || g != 0.0F || b != 0.0F) {
                return new float[]{r, g, b};
            }
        } catch (Throwable ignored) {
            // 回退到世界雾色
        }
        Vec3d fog = world.getFogColor(partialTick);
        return new float[]{(float) fog.x, (float) fog.y, (float) fog.z};
    }

    /**
     * 设置 lane 投影：fov / zoom → 生效 FOV（限 0.1~170，畸变保护），远平面 = 玩家视距 * 16 * farScale。
     */
    private static void setupLaneProjection(Minecraft mc, CameraState state, Framebuffer fbo, float farScale) {
        double fov = state.fov() / state.zoom();
        if (fov > 170.0) fov = 170.0;
        if (fov < 0.1) fov = 0.1;
        int height = Math.max(1, fbo.framebufferHeight);
        float aspect = (float) fbo.framebufferWidth / (float) height;
        float far = mc.gameSettings.renderDistanceChunks * 16.0F * farScale;
        GlStateManager.matrixMode(GL11.GL_PROJECTION);
        GlStateManager.loadIdentity();
        Project.gluPerspective((float) fov, aspect, 0.05F, far);
        GlStateManager.matrixMode(GL11.GL_MODELVIEW);
    }

    /**
     * 设置 lane 相机模型视图：位置由渲染视角实体 / 各渲染器的 renderPos 平移，矩阵只做旋转；
     * 旋转顺序与原版 1.12（roll → pitch → yaw）一致，roll>0 = 屏幕空间顺时针（绕视线轴负 z 旋转）。
     */
    private static void setupLaneModelView(CameraState state) {
        GlStateManager.matrixMode(GL11.GL_MODELVIEW);
        GlStateManager.loadIdentity();
        float roll = state.roll();
        if (roll != 0.0F) {
            GlStateManager.rotate(-roll, 0.0F, 0.0F, 1.0F);
        }
        GlStateManager.rotate(state.pitch(), 1.0F, 0.0F, 0.0F);
        GlStateManager.rotate(state.yaw() + 180.0F, 0.0F, 1.0F, 0.0F);
    }

    /** 一条 lane 本帧的渲染结果：{@code written = false} = 渲染失败 / 未写（{@code target} 不可用）。 */
    private static final class LaneOutput {
        private final Framebuffer target;
        private final boolean written;

        LaneOutput(Framebuffer target, boolean written) {
            this.target = target;
            this.written = written;
        }

        Framebuffer target() {
            return target;
        }

        boolean written() {
            return written;
        }
    }

    /**
     * 渲染视角实体：仅用于把 lane 相机位置 / 朝向喂给 1.12 的 RenderGlobal / RenderManager / ActiveRenderInfo，
     * 不加入世界、不参与渲染。高度 / 眼高为 0，使实体位置 = lane 相机眼位（CameraState position 口径）。
     */
    private static final class LaneCameraEntity extends Entity {
        LaneCameraEntity(WorldClient world) {
            super(world);
            this.width = 0.0F;
            this.height = 0.0F;
        }

        @Override
        protected void entityInit() {
        }

        @Override
        protected void readEntityFromNBT(NBTTagCompound compound) {
        }

        @Override
        protected void writeEntityToNBT(NBTTagCompound compound) {
        }

        @Override
        public float getEyeHeight() {
            return 0.0F;
        }

        void place(WorldClient world, double x, double y, double z, float yaw, float pitch) {
            this.world = world;
            this.dimension = world.provider.getDimension();
            this.setLocationAndAngles(x, y, z, yaw, pitch);
            this.prevRotationYaw = yaw;
            this.prevRotationPitch = pitch;
            this.rotationYaw = yaw;
            this.rotationPitch = pitch;
            int cx = MathHelper.floor(x);
            int cy = MathHelper.floor(y);
            int cz = MathHelper.floor(z);
            this.chunkCoordX = cx >> 4;
            this.chunkCoordY = cy >> 4;
            this.chunkCoordZ = cz >> 4;
        }
    }

    private static LaneCameraEntity laneCameraEntity(Lane lane, WorldClient world) {
        if (lane.cameraEntity == null) {
            lane.cameraEntity = new LaneCameraEntity(world);
        }
        return lane.cameraEntity;
    }

    /**
     * 1.12 {@code EntityRenderer} 私有成员接入（雾色、雾参数、雨雪、光照贴图刷新）：
     * 用 Forge {@link ReflectionHelper} 按 MCP + SRG 双名查找，开发环境与生产环境均可用。
     */
    private static final class RendererHooks {
        private static final Method UPDATE_FOG_COLOR = find("updateFogColor", "func_78466_h", float.class);
        private static final Method SETUP_FOG = find("setupFog", "func_78468_a", int.class, float.class);
        private static final Method RENDER_RAIN_SNOW = find("renderRainSnow", "func_78474_d", float.class);
        private static final Method UPDATE_LIGHTMAP = find("updateLightmap", "func_78472_g", float.class);
        /** {@code EntityRenderer.lightmapUpdateNeeded}：不置 true 时 updateLightmap 直接早退，跨维度 lane 会沿用主世界光照贴图。 */
        private static final Field LIGHTMAP_UPDATE_NEEDED = findField("lightmapUpdateNeeded", "field_78536_aa");

        private static Field findField(String name, String srg) {
            try {
                return ReflectionHelper.findField(net.minecraft.client.renderer.EntityRenderer.class, name, srg);
            } catch (Throwable t) {
                LOGGER.warn("[lane] 1.12 EntityRenderer.{} 反射不可用，光照贴图按主世界缓存沿用：{}", name, t.toString());
                return null;
            }
        }

        private static Method find(String name, String srg, Class<?>... params) {
            try {
                return ReflectionHelper.findMethod(net.minecraft.client.renderer.EntityRenderer.class,
                        name, srg, params);
            } catch (Throwable t) {
                LOGGER.warn("[lane] 1.12 EntityRenderer.{} 反射不可用，相关效果按缺省跳过：{}", name, t.toString());
                return null;
            }
        }

        private static void invoke(Method method, Object target, Object... args) {
            if (method == null || target == null) {
                return;
            }
            try {
                method.invoke(target, args);
            } catch (InvocationTargetException e) {
                FatalErrors.rethrowIfFatal(e.getCause());
            } catch (IllegalAccessException | IllegalArgumentException | LinkageError ignored) {
                // 不可用时静默跳过该效果
            }
        }

        static void updateFogColor(Minecraft mc, float partialTick) {
            invoke(UPDATE_FOG_COLOR, mc.entityRenderer, partialTick);
        }

        static void setupFog(Minecraft mc, int mode, float partialTick) {
            invoke(SETUP_FOG, mc.entityRenderer, mode, partialTick);
        }

        static void renderRainSnow(Minecraft mc, float partialTick) {
            invoke(RENDER_RAIN_SNOW, mc.entityRenderer, partialTick);
        }

        static void updateLightmap(Minecraft mc, float partialTick) {
            // 1.12.2 的 updateLightmap 仅在 lightmapUpdateNeeded 为 true 时重算；主世界未改时间 / 视距时该标记
            // 一直是 false，跨维度 lane 就会错误沿用主世界的光照贴图（末地 / 下界发黑）。每次 lane 切换世界后强制重算。
            if (LIGHTMAP_UPDATE_NEEDED != null && mc.entityRenderer != null) {
                try {
                    LIGHTMAP_UPDATE_NEEDED.setBoolean(mc.entityRenderer, true);
                } catch (IllegalAccessException | IllegalArgumentException ignored) {
                    // 反射不可用时退回原行为
                }
            }
            invoke(UPDATE_LIGHTMAP, mc.entityRenderer, partialTick);
        }
    }

    /**
     * 清空 / 读取 GL 错误队列（至多 {@link #MAX_DRAINED_ERRORS} 条，防病态驱动下死循环）。
     * 用法固定成对：{@link #renderLane} 进入时清积压（不归本 lane 的错误），各绘制边界再读——
     * 读到即失败。返回值保留首个错误码与是否含 1286，供熔断与详细告警区分。
     */
    static GlErrors drainGlErrors() {
        int first = GL11.GL_NO_ERROR;
        boolean invalidFramebuffer = false;
        int count = 0;
        for (int i = 0; i < MAX_DRAINED_ERRORS; i++) {
            int error = GL11.glGetError();
            if (error == GL11.GL_NO_ERROR) {
                break;
            }
            if (count == 0) {
                first = error;
            }
            invalidFramebuffer |= error == GL30.GL_INVALID_FRAMEBUFFER_OPERATION;
            count++;
        }
        return new GlErrors(first, invalidFramebuffer, count);
    }

    /** GL 错误队列的一次采样（限 {@link #MAX_DRAINED_ERRORS} 条，上限不丢）。 */
    static final class GlErrors {
        private final int first;
        private final boolean invalidFramebuffer;
        private final int count;

        GlErrors(int first, boolean invalidFramebuffer, int count) {
            this.first = first;
            this.invalidFramebuffer = invalidFramebuffer;
            this.count = count;
        }

        boolean any() {
            return count > 0;
        }

        boolean invalidFramebuffer() {
            return invalidFramebuffer;
        }

        int count() {
            return count;
        }

        int first() {
            return first;
        }

        String describe() {
            if (count == 0) {
                return "无 GL 错误";
            }
            String capped = count >= MAX_DRAINED_ERRORS ? "（已达单次读取上限）" : "";
            return String.format(Locale.ROOT, "GL 错误 %d 条%s，首个=0x%04X%s", count, capped, first,
                    invalidFramebuffer ? "，含 GL_INVALID_FRAMEBUFFER_OPERATION(0x0506)" : "");
        }
    }

    /**
     * 只读检查一个 FBO 的完整性（只临时改绑定并原样恢复）。每次调用都是状态查询，无读回。
     *
     * @return {@code glCheckFramebufferStatus} 结果；FBO id 无效时返回 0
     */
    static int framebufferStatus(Framebuffer buffer) {
        if (buffer == null || buffer.framebufferObject <= 0 || !OpenGlHelper.isFramebufferEnabled()) {
            return 0;
        }
        int previous = GlStateManager.glGetInteger(36006);   // GL_FRAMEBUFFER_BINDING
        try {
            OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER, buffer.framebufferObject);
            return OpenGlHelper.glCheckFramebufferStatus(OpenGlHelper.GL_FRAMEBUFFER);
        } finally {
            OpenGlHelper.glBindFramebuffer(OpenGlHelper.GL_FRAMEBUFFER, previous);
        }
    }

    /**
     * 失败现场的一次性完整描述：真实 status 十六进制、宽高、color/depth 纹理 id、
     * 采样时实际绑定的 FBO id，并明确「检查的是哪个 FBO」与「哪个时点」。
     */
    static String describeFramebuffer(Framebuffer buffer, String moment) {
        int bound = 0;
        try {
            bound = GlStateManager.glGetInteger(36006);   // GL_FRAMEBUFFER_BINDING
        } catch (Throwable ignored) {
            // 状态查询失败不影响描述
        }
        int id = buffer == null ? 0 : buffer.framebufferObject;
        int status = framebufferStatus(buffer);
        String size = buffer == null ? "n/a" : buffer.framebufferWidth + "x" + buffer.framebufferHeight;
        int color = buffer == null ? 0 : buffer.framebufferTexture;
        int depth = buffer == null ? 0 : buffer.depthBuffer;
        return String.format(Locale.ROOT,
                "%s：检查 lane FBO id=%d，status=0x%04X%s，size=%s，colorTex=%d，depthBuf=%d，采样时绑定 FBO=%d",
                moment, id, status, framebufferStatusName(status), size, color, depth, bound);
    }

    private static String framebufferStatusName(int status) {
        switch (status) {
            case GL30.GL_FRAMEBUFFER_COMPLETE:
                return " COMPLETE";
            case GL30.GL_FRAMEBUFFER_UNDEFINED:
                return " UNDEFINED";
            case GL30.GL_FRAMEBUFFER_INCOMPLETE_ATTACHMENT:
                return " INCOMPLETE_ATTACHMENT";
            case GL30.GL_FRAMEBUFFER_INCOMPLETE_MISSING_ATTACHMENT:
                return " MISSING_ATTACHMENT";
            case GL30.GL_FRAMEBUFFER_INCOMPLETE_DRAW_BUFFER:
                return " INCOMPLETE_DRAW_BUFFER";
            case GL30.GL_FRAMEBUFFER_INCOMPLETE_READ_BUFFER:
                return " INCOMPLETE_READ_BUFFER";
            case GL30.GL_FRAMEBUFFER_UNSUPPORTED:
                return " UNSUPPORTED";
            case GL30.GL_FRAMEBUFFER_INCOMPLETE_MULTISAMPLE:
                return " INCOMPLETE_MULTISAMPLE";
            default:
                return "";
        }
    }

    /**
     * lane 渲染失败的限频告警：同一失败点 {@link #FAILURE_LOG_INTERVAL_MS} 一条，窗口内次数合并到下一次输出。
     * 限频键按相机 id 分开：一条坏 lane 不吞掉其他 lane 的详细诊断。
     */
    private static void reportLaneFailure(String captureId, String what, Throwable t) {
        String message = "lane 渲染失败（该 lane 本帧不上屏，主画面保持基画面）：相机 " + captureId + " — " + what;
        ErrorLog.logRateLimited("Render", "lane-render-failure/" + captureId, FAILURE_LOG_INTERVAL_MS, message, t);
    }

    // ===== 失败熔断（per lane）=====

    /** 是否处于退避窗口内；离屏缓冲 / 视角变化视为新会话，立即允许重探。 */
    private boolean failureBlocked(Lane lane) {
        if (lane.retryAtNanos == 0L) {
            return false;
        }
        if (lane.failureGeneration != targetGeneration || !Objects.equals(lane.failureViewKey, lane.viewKey)) {
            resetFailure(lane);
            return false;
        }
        return System.nanoTime() < lane.retryAtNanos;
    }

    /**
     * 记录一次 lane 渲染失败。1286 / FBO 不完整单次即熔断；其他失败连续
     * {@link #CONSECUTIVE_FAILURE_LIMIT} 次才熔断。退避 1s 起、指数翻倍、上限 30s，到期只重探一帧。
     */
    private void noteFailure(Lane lane, boolean invalidFramebuffer, boolean incompleteFramebuffer) {
        lane.consecutiveFailures = Math.min(lane.consecutiveFailures + 1, 100);
        if (!invalidFramebuffer && !incompleteFramebuffer && lane.consecutiveFailures < CONSECUTIVE_FAILURE_LIMIT) {
            return;
        }
        lane.backoffSteps = Math.min(lane.backoffSteps + 1, MAX_BACKOFF_SHIFT);
        long delayMs = Math.min(RETRY_BASE_MS << (lane.backoffSteps - 1), RETRY_MAX_MS);
        lane.retryAtNanos = System.nanoTime() + delayMs * 1_000_000L;
        lane.failureGeneration = targetGeneration;
        lane.failureViewKey = lane.viewKey;
    }

    private static void resetFailure(Lane lane) {
        lane.retryAtNanos = 0L;
        lane.consecutiveFailures = 0;
        lane.backoffSteps = 0;
        lane.failureGeneration = -1;
        lane.failureViewKey = null;
    }

    /** 光影 pipeline 重建（1.12 无 Iris，保留更新入口）或异常后解除所有 lane 的熔断。 */
    void resetFailures() {
        for (int i = 0; i < lanes.size(); i++) {
            resetFailure(lanes.get(i));
        }
    }

    /**
     * lane 级调色的输出缓冲（按主画面尺寸创建 / 重建；只在渲染线程调用）。
     * 不需要深度附件（只画一个全屏 quad、深度测试关闭）；过滤 LINEAR——合成层会缩放 / 取局部。
     */
    private Framebuffer adjustTarget(int width, int height) {
        if (adjustTarget == null) {
            adjustTarget = new Framebuffer(width, height, false);
            adjustTarget.setFramebufferFilter(GL11.GL_LINEAR);
        } else if (adjustTarget.framebufferWidth != width || adjustTarget.framebufferHeight != height) {
            adjustTarget.createBindFramebuffer(width, height);
            adjustTarget.setFramebufferFilter(GL11.GL_LINEAR);   // 重建缓冲会把过滤重置回 NEAREST
        }
        return adjustTarget;
    }

    /** 共用的离屏缓冲（按主画面尺寸创建 / 重建；只在渲染线程调用）。 */
    private Framebuffer offscreenTarget(int width, int height, Framebuffer main) {
        if (target == null) {
            target = new Framebuffer(width, height, true);
            target.setFramebufferFilter(GL11.GL_LINEAR);   // 合成层要缩放 / 取局部，缓冲默认 NEAREST 会锯齿
            targetGeneration++;                            // 新缓冲 = 新会话：解除所有 lane 的失败熔断
        } else if (target.framebufferWidth != width || target.framebufferHeight != height) {
            target.createBindFramebuffer(width, height);
            target.setFramebufferFilter(GL11.GL_LINEAR);   // 重建缓冲会把过滤重置回 NEAREST
            targetGeneration++;
        }
        return alignStencil(target, main);
    }

    /**
     * 让共享 lane 缓冲与主画面使用同一套 stencil 深度附件（Forge 的 combined depth+stencil 兼容路径）。
     * 1.12 的 {@link Framebuffer} 自带 {@code isStencilEnabled()} / {@code enableStencil()}，无需反射。
     */
    private Framebuffer alignStencil(Framebuffer buffer, Framebuffer main) {
        if (buffer == null || main == null) {
            return buffer;
        }
        boolean mainStencil = main.isStencilEnabled();
        boolean laneStencil = buffer.isStencilEnabled();
        if (mainStencil) {
            if (!laneStencil && buffer.enableStencil()) {
                targetGeneration++;                    // enableStencil 内部重建 = 新缓冲会话
                buffer.setFramebufferFilter(GL11.GL_LINEAR);   // 重建把过滤重置回 NEAREST
            }
            return buffer;
        }
        if (!laneStencil) {
            return buffer;
        }
        // 主画面不带 stencil：重建一张默认不带 stencil 的缓冲，才和主画面真正一致。
        int oldWidth = buffer.framebufferWidth;
        int oldHeight = buffer.framebufferHeight;
        buffer.deleteFramebuffer();
        target = new Framebuffer(oldWidth, oldHeight, true);
        target.setFramebufferFilter(GL11.GL_LINEAR);
        targetGeneration++;
        return target;
    }

    // ===== 兼容 / 诊断 =====

    /**
     * per-lane 剔除本帧是否生效：有活跃 lane + {@link LaneCullBridge} 在位。
     * bridge 缺位只表示不换原版剔除字段，lane 仍然照常渲染（见 {@link #renderLane}）。
     */
    public static boolean isPerLaneCullActive(RenderGlobal renderer) {
        return INSTANCE.activeCount > 0 && renderer instanceof LaneCullBridge;
    }

    /** 是否检测到光影模组（1.12 无 Iris / Oculus，恒 false；只用于诊断）。 */
    public static boolean isShaderModPresent() {
        LaneRenderer renderer = INSTANCE;
        if (renderer.shaderModPresent == null) {
            renderer.shaderModPresent = classPresent(IRIS_API);
        }
        return renderer.shaderModPresent;
    }

    /** 类存在性（{@code initialize = false}；只用于诊断探测）。 */
    private static boolean classPresent(String className) {
        try {
            Class.forName(className, false, LaneRenderer.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError ignored) {
            return false;
        }
    }

    /** 当前 lane 的调试 id；不在 lane pass 内时为 {@code null}。 */
    public static String activeLaneCaptureId() {
        return activeLaneCaptureId;
    }

    /** 当前 lane 的序号；不在 lane pass 内时为 {@code -1}（诊断分 pass 用，见 {@link #activeLaneCaptureId()}）。 */
    public static int activeLaneIndex() {
        return activeLaneIndex;
    }

    /** 当前 lane 的相机状态；不在 lane pass 内时为 {@code null}。 */
    public static CameraState activeLaneState() {
        return activeLaneState;
    }

    /**
     * 本帧合成顺序末位（序号最大且有状态）的 lane；无活跃 lane 时为 {@code null}。
     */
    public Lane topLane() {
        for (int i = lanes.size() - 1; i >= 0; i--) {
            Lane lane = lanes.get(i);
            if (lane.state != null) {
                return lane;
            }
        }
        return null;
    }

    /**
     * 本帧当前维度的相机中心：按 lane 序号取第一条 {@code dimension} 为空 / 空串 / 等于
     * {@code currentDimension} 的活跃 lane 的相机眼位。
     *
     * @param currentDimension 玩家当前维度 id（{@link DimensionViews#currentDimensionId}）；空串 = 未知
     * @return 相机眼位；没有当前维度活跃 lane 时为 {@code null}
     */
    public Vec3d currentDimensionCenter(String currentDimension) {
        if (activeCount == 0) {
            return null;
        }
        for (int i = 0; i < lanes.size(); i++) {
            Lane lane = lanes.get(i);
            if (lane.state == null) {
                continue;
            }
            String dimension = lane.dimension;
            if (dimension == null || dimension.isEmpty() || dimension.equals(currentDimension)) {
                return lane.state.position();
            }
        }
        return null;
    }

    /** 是否正在某个 lane 的 pass 内（lane 自包含分流 + 内容开关判定用）。 */
    public static boolean isRenderingLane() {
        return activeContent != null;
    }

    /**
     * 是否正在主画面自己那一次描边调用内：1.12 无 mixin 屏蔽描边，保留跨版本接口。
     */
    public static boolean isMainOutlinePass() {
        return mainOutlinePass;
    }

    /** 本帧是否有活跃 lane。 */
    public boolean hasActiveLanes() {
        return activeCount > 0;
    }

    /** 本帧活跃 lane 数（只读；诊断用）。 */
    public int activeLaneCount() {
        return activeCount;
    }

    /**
     * 本帧活跃的非空维度视图快照（客户端 tick 上报用）：只收 {@code dimension} 非空的 lane
     * （空维度 = 玩家当前维度，不在这里），有租约时 {@code viewId = lease.viewKey()}（槽位 + 代际 + 维度），
     * 无租约回退 {@code captureId@dimension}（captureId 缺失回退 {@code lane<序号>}）。
     */
    public List<LaneView> activeViews() {
        if (activeCount == 0) {
            return Collections.emptyList();
        }
        List<LaneView> views = new ArrayList<LaneView>(activeCount);
        for (int i = 0; i < lanes.size(); i++) {
            Lane lane = lanes.get(i);
            if (lane.state == null) {
                continue;
            }
            String dimension = lane.dimension;
            if (dimension == null || dimension.isEmpty()) {
                continue;
            }
            String captureId = lane.captureId != null ? lane.captureId : "lane" + i;
            String viewId = lane.lease != null ? lane.lease.viewKey() : captureId + "@" + dimension;
            LaneView view = new LaneView(viewId, dimension, lane.state.position());
            boolean replaced = false;
            for (int j = 0; j < views.size(); j++) {
                if (views.get(j).viewId().equals(view.viewId())) {
                    views.set(j, view);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) {
                views.add(view);
            }
        }
        return views;
    }

    /**
     * 调试用只读签名：本帧活跃 lane 的 {@code captureId=viewKey}，按 lane 序号空格分隔。
     * 只在 {@code Config.debugLogging} 下由 {@link ScriptLaneDriver} 调用；不缓存、不参与渲染热路径。
     */
    public String debugLaneSignature() {
        StringBuilder signature = new StringBuilder();
        for (int i = 0; i < lanes.size(); i++) {
            Lane lane = lanes.get(i);
            if (lane.state == null) {
                continue;
            }
            if (signature.length() > 0) {
                signature.append(' ');
            }
            String captureId = lane.captureId != null ? lane.captureId : "lane" + i;
            String viewKey = lane.lease != null ? lane.lease.viewKey() : captureId;
            signature.append(captureId).append('=').append(viewKey);
        }
        return signature.toString();
    }

    /** 当前 pass 是否要画天空：非 lane pass 恒真（主画面不受内容开关影响）。 */
    public static boolean shouldRenderSky() {
        LaneContent content = activeContent;
        return content == null || content.sky();
    }

    /** 当前 pass 是否要画天气（雨 / 雪）。 */
    public static boolean shouldRenderWeather() {
        LaneContent content = activeContent;
        return content == null || content.weather();
    }

    /** 当前 pass 是否要画实体。 */
    public static boolean shouldRenderEntities() {
        LaneContent content = activeContent;
        return content == null || content.entities();
    }

    /** 当前 pass 是否要画粒子。 */
    public static boolean shouldRenderParticles() {
        LaneContent content = activeContent;
        return content == null || content.particles();
    }
}
