package com.immersivecinematics.immersive_cinematics.client.dimension;

import com.immersivecinematics.immersive_cinematics.Config;
import com.immersivecinematics.immersive_cinematics.client.lane.LaneCullBridge;
import com.immersivecinematics.immersive_cinematics.client.lane.LaneCullSlots;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import com.immersivecinematics.immersive_cinematics.util.FatalErrors;
import com.mojang.logging.LogUtils;
import net.minecraft.client.GraphicsStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderBuffers;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType;
import org.slf4j.Logger;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 跨维度视图登记表：按维度 id 惰性创建 / 复用 {@link DimensionView}（P0：每条 lane 一个目标视图，按维度共享）。
 *
 * 解析口径（{@link #acquire}）：
 * <ul>
 *   <li>维度为空 / 等于玩家当前维度 → {@link #MAIN}（不分配、不切换，主画面口径与原来逐位相同）；</li>
 *   <li>非法 id / 未连接 / 缺少维度类型 / FABULOUS / 未隔离的 Sodium 系渲染器 → {@code null}，
 *       该 lane 本帧不上屏；同一维度 5s 内只告警一次（失败逐帧复现，不限频会刷屏）；</li>
 *   <li>其余 → 目标视图（首次创建：独立 {@link RenderBuffers} + {@link LevelRenderer} + {@link ClientLevel}
 *       + {@link LightTexture}，创建后立即把被 {@code setLevel} 改写的共享渲染分发器还原到玩家当前世界）。</li>
 * </ul>
 *
 * 线程：{@link #acquire} / {@link #processPending} / {@link #resize} / {@link #closeAll} 只在渲染线程
 * （客户端 tick 与渲染同线程）；{@link #requestResourceReload} / {@link #registerDimensionType} 可能来自
 * 资源重载或网络线程，只写 volatile 标志 / 并发 map，绝不直接碰 GL。
 *
 * 生命周期：目标视图跨帧持有，不因为某一帧没有 lane 使用而关闭；世界退出时 {@link #closeAll()} 统一释放
 * （否则区块网格 / 编译线程 / 描边链会跨存档泄漏）。
 */
public final class DimensionViews {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** 玩家当前维度哨兵。 */
    public static final DimensionView MAIN = DimensionView.main();

    /** 已创建的目标视图（维度 id → 视图）；渲染线程读写。 */
    private static final Map<String, DimensionView> VIEWS = new HashMap<>();

    /** 服务端元数据登记：维度 id → 维度类型 id（后续服务端包的落点；当前只存不读以外的逻辑）。 */
    private static final Map<ResourceLocation, ResourceLocation> DIMENSION_TYPES = new ConcurrentHashMap<>();

    /**
     * 失败限频：维度 id → 允许重试 / 告警的时刻（{@link System#nanoTime()}）。
     * 并发 map：{@link #registerDimensionType} 可能来自网络线程（后续服务端元数据包），
     * 渲染线程只做 get / put / remove。
     */
    private static final Map<String, Long> FAILURE_RETRY_AT = new ConcurrentHashMap<>();

    /** 失败重试 / 告警间隔。 */
    private static final long FAILURE_RETRY_NANOS = 5_000_000_000L;

    /** H6-5 计量：统计窗口（客户端 tick）。 */
    private static final int TICK_STAT_INTERVAL = 100;
    /** H6-5 计量：p50 直方图桶宽（微秒）。 */
    private static final long STAT_BUCKET_US = 16L;
    /** H6-5 计量：直方图覆盖上限（微秒），更慢的耗时进溢出桶。 */
    private static final long STAT_MAX_US = 4096L;

    /** H6-5 计量：窗口内客户端 tick 计数（仅 {@link Config#debugLogging} 时递增）。 */
    private static int tickStatTicks;
    /** H6-5 计量：维度 id → 窗口采样器；只在 {@link Config#debugLogging} 下创建 / 复用。 */
    private static final Map<String, TickStat> TICK_STATS = new HashMap<>();

    /**
     * H6-5 计量：单个目标视图一个 100 tick 窗口内 {@code tickEntities()} 的耗时样本。
     *
     * <p>只记录 CPU 提交区间（{@link System#nanoTime()} 前后差值），不含 GPU 时间。
     * p50 用 16 微秒宽、覆盖 0–4095 微秒的直方图近似（≥4096 进溢出桶），
     * 因此 {@code p50Us} 是桶中点、误差不超过 8 微秒。
     */
    private static final class TickStat {
        /** 0–255 号桶各 16 微秒，第 256 项为溢出桶。 */
        private static final int BUCKETS = (int) (STAT_MAX_US / STAT_BUCKET_US);
        private final long[] buckets = new long[BUCKETS + 1];
        int samples;
        long sumUs;
        long maxUs;

        void record(long nanos) {
            long us = nanos / 1000L;
            samples++;
            sumUs += us;
            if (us > maxUs) {
                maxUs = us;
            }
            int bucket = (int) Math.min(us / STAT_BUCKET_US, BUCKETS);
            buckets[bucket]++;
        }

        /** 中位数桶的中点（微秒）；样本全在溢出桶时返回上限。 */
        int percentile50Us() {
            long half = (samples + 1L) / 2L;
            long acc = 0L;
            for (int i = 0; i < BUCKETS; i++) {
                acc += buckets[i];
                if (acc >= half) {
                    return (int) (i * STAT_BUCKET_US + STAT_BUCKET_US / 2L);
                }
            }
            return (int) STAT_MAX_US;
        }

        void reset() {
            samples = 0;
            sumUs = 0L;
            maxUs = 0L;
            Arrays.fill(buckets, 0L);
        }
    }

    /** 资源重载待处理标志（重载监听器只置位；渲染线程在帧首重建）。 */
    private static volatile boolean reloadPending;

    /** {@link #currentDimensionId} 的缓存（按世界实例身份失效）：避免逐 lane 逐帧拼维度 id 字符串。 */
    private static ClientLevel cachedLevel;
    private static String cachedDimensionId = "";

    private DimensionViews() {
    }

    /**
     * 玩家当前维度的 id 字符串（{@code namespace:path}），按世界实例缓存：
     * lane 解析 / 内容档判定 / 视图中心判定都拿它做比较，逐帧调用不再分配。
     * 只在渲染线程（客户端主线程）调用。
     */
    public static String currentDimensionId(ClientLevel level) {
        if (level == null) {
            return "";
        }
        if (level != cachedLevel) {
            cachedLevel = level;
            cachedDimensionId = level.dimension().location().toString();
        }
        return cachedDimensionId;
    }

    /**
     * 解析一条 lane 的视图。
     *
     * @param mc        客户端
     * @param dimension 片段 {@code dimension}；空串 / {@code null} = 玩家当前维度
     * @return {@link #MAIN}、目标视图，或 {@code null}（本帧不可用，lane 跳过）
     */
    public static DimensionView acquire(Minecraft mc, String dimension) {
        if (dimension == null || dimension.isEmpty()) {
            return MAIN;
        }
        ClientLevel current = mc.level;
        if (current == null) {
            return null;
        }
        if (dimension.equals(currentDimensionId(current))) {
            return MAIN;
        }
        // 失败限频：窗口内直接返回，不解析 id（ResourceLocation.tryParse 失败会分配异常）/ 不查注册表
        long now = System.nanoTime();
        Long retryAt = FAILURE_RETRY_AT.get(dimension);
        if (retryAt != null && now < retryAt) {
            return null;
        }
        if (mc.options.graphicsMode().get() == GraphicsStatus.FABULOUS || Minecraft.useShaderTransparency()) {
            return fail(dimension, "FABULOUS 画质 / 光影后处理链下不支持独立维度视图");
        }
        // Both loader plugins skip LaneCullStateMixin for Sodium, Rubidium and Embeddium.
        if (!(mc.levelRenderer instanceof LaneCullBridge)) {
            return fail(dimension, "区块渲染器（Sodium / Rubidium / Embeddium）未隔离，不支持独立维度视图");
        }
        DimensionView existing = VIEWS.get(dimension);
        if (existing != null) {
            return existing;
        }
        ClientPacketListener connection = mc.getConnection();
        if (connection == null) {
            return fail(dimension, "客户端尚未连接服务器，无法解析维度");
        }
        ResourceLocation location = ResourceLocation.tryParse(dimension);
        if (location == null) {
            return fail(dimension, "维度 id 非法");
        }
        ResourceKey<Level> key = ResourceKey.create(Registries.DIMENSION, location);
        // 维度类型：优先用服务端元数据登记的类型；没有登记时按同命名空间 / 同路径回退
        ResourceLocation typeId = DIMENSION_TYPES.getOrDefault(location, location);
        Holder<DimensionType> holder;
        try {
            Registry<DimensionType> types = connection.registryAccess().registryOrThrow(Registries.DIMENSION_TYPE);
            holder = types.getHolder(ResourceKey.create(Registries.DIMENSION_TYPE, typeId)).orElse(null);
        } catch (Exception e) {
            return fail(dimension, "维度类型注册表不可用（" + e.getMessage() + "）");
        }
        if (holder == null) {
            return fail(dimension, "缺少维度类型 " + typeId + "（等待服务端元数据）");
        }
        DimensionView view = create(mc, connection, dimension, key, holder, current);
        if (view == null) {
            // 详细异常已在 create 内记录；这里只进入重试窗口，避免逐帧重建 / 刷屏
            FAILURE_RETRY_AT.put(dimension, System.nanoTime() + FAILURE_RETRY_NANOS);
            return null;
        }
        VIEWS.put(dimension, view);
        FAILURE_RETRY_AT.remove(dimension);
        return view;
    }

    /** 创建目标视图（渲染线程；失败返回 {@code null} 并记录一次详细异常）。 */
    private static DimensionView create(Minecraft mc, ClientPacketListener connection, String dimensionId,
                                        ResourceKey<Level> key, Holder<DimensionType> type,
                                        ClientLevel current) {
        LevelRenderer renderer = null;
        LightTexture lightTexture = null;
        try {
            // 独立 RenderBuffers：目标视图的区块 / 实体缓冲不得与主画面共用
            RenderBuffers buffers = new RenderBuffers();
            renderer = new LevelRenderer(mc, mc.getEntityRenderDispatcher(),
                    mc.getBlockEntityRenderDispatcher(), buffers);
            int viewDistance = mc.options.getEffectiveRenderDistance();
            int simulationDistance = current.getServerSimulationDistance();
            ClientLevel level = new ClientLevel(connection,
                    new ClientLevel.ClientLevelData(Difficulty.NORMAL, false, false),
                    key, type, viewDistance, simulationDistance, mc::getProfiler, renderer, false, 0L);
            lightTexture = new LightTexture(mc.gameRenderer, mc);
            // setLevel 会把共享的实体渲染分发器切到目标世界：立刻还原，主画面这一帧还没开始渲染
            renderer.setLevel(level);
            mc.getEntityRenderDispatcher().setLevel(current);
            mc.getBlockEntityRenderDispatcher().setLevel(current);
            // 与主渲染器同口径初始化描边链（构造器不建 PostChain）；否则目标视图的发光描边缺失
            renderer.onResourceManagerReload(mc.getResourceManager());
            LOGGER.info("[dimension] 已创建跨维度视图：{}（视距 {}，模拟距离 {}）",
                    dimensionId, viewDistance, simulationDistance);
            return new DimensionView(mc, key, level, renderer, lightTexture);
        } catch (Throwable t) {
            FatalErrors.rethrowIfFatal(t);
            ErrorLog.logRateLimited("Render", "dimension-create:" + dimensionId, 5000L,
                    "跨维度视图创建失败（维度 " + dimensionId + "）：该 lane 本帧不上屏，主画面保持基画面", t);
            releaseFailed(mc, current, renderer, lightTexture);
            return null;
        }
    }

    /** 创建失败时释放已分配的 GL 资源，并把共享渲染分发器还原到玩家当前世界。 */
    private static void releaseFailed(Minecraft mc, ClientLevel current, LevelRenderer renderer,
                                      LightTexture lightTexture) {
        if (renderer != null) {
            try {
                renderer.setLevel(null);
            } catch (Throwable t) {
                FatalErrors.rethrowIfFatal(t);
            } finally {
                mc.getEntityRenderDispatcher().setLevel(current);
                mc.getBlockEntityRenderDispatcher().setLevel(current);
            }
            try {
                renderer.close();
            } catch (Throwable t) {
                FatalErrors.rethrowIfFatal(t);
            }
        }
        if (lightTexture != null) {
            try {
                lightTexture.close();
            } catch (Throwable t) {
                FatalErrors.rethrowIfFatal(t);
            }
        }
    }

    /** 记录一次失败（调用方已确认不在重试窗口内）：写窗口 + 一条告警。 */
    private static DimensionView fail(String dimension, String reason) {
        FAILURE_RETRY_AT.put(dimension, System.nanoTime() + FAILURE_RETRY_NANOS);
        LOGGER.warn("[dimension] 跨维度视图不可用：{} — {}（该 lane 本帧不上屏，{}s 后重试）",
                dimension, reason, FAILURE_RETRY_NANOS / 1_000_000_000L);
        return null;
    }

    /**
     * 登记维度的类型（服务端元数据包的落点）：后续没有元数据时按同命名空间 / 同路径回退。
     * 网络线程可调用：只写并发 map，不碰 GL。
     */
    public static void registerDimensionType(ResourceLocation dimension, ResourceLocation type) {
        if (dimension == null || type == null) {
            return;
        }
        DIMENSION_TYPES.put(dimension, type);
        // 之前因缺少维度类型失败过的维度：清掉窗口，下一次 acquire 立即按新元数据重试
        FAILURE_RETRY_AT.remove(dimension.toString());
    }

    /** 资源重载监听器调用（可能不在渲染线程）：只置位，GL 重建留给 {@link #processPending}。 */
    public static void requestResourceReload() {
        reloadPending = true;
    }

    /** 帧首（渲染线程）：资源重载后重建各目标渲染器的描边链并整帧重建区块网格。 */
    public static void processPending(Minecraft mc) {
        if (!reloadPending) {
            return;
        }
        reloadPending = false;
        for (Map.Entry<String, DimensionView> entry : VIEWS.entrySet()) {
            DimensionView view = entry.getValue();
            try {
                view.onResourceReload(mc);
                LevelRenderer renderer = view.renderer();
                if (renderer != null) {
                    renderer.allChanged();
                }
            } catch (Throwable t) {
                FatalErrors.rethrowIfFatal(t);
                LOGGER.warn("[dimension] 资源重载后重建目标视图失败：{}（该维度 lane 可能缺块，等待下次重载）",
                        entry.getKey(), t);
            }
        }
    }

    /** 窗口尺寸变化（渲染线程）：目标渲染器的描边 / 半透明链跟随重建。 */
    public static void resize(Minecraft mc, int width, int height) {
        for (DimensionView view : VIEWS.values()) {
            try {
                view.resize(width, height);
            } catch (Throwable t) {
                FatalErrors.rethrowIfFatal(t);
                LOGGER.warn("[dimension] 目标视图 resize 失败（尺寸 {}x{}），该视图画面可能仍按旧尺寸合成",
                        width, height, t);
            }
        }
    }

    /**
     * 每个客户端 tick 推进全部目标视图的实体（客户端主线程）。
     *
     * 门与主世界同口径：没有世界 / 没有玩家 / 游戏暂停时不推进——原版在 {@code Minecraft#tick}
     * 里以「未暂停」为条件调用主世界的 {@code level.tickEntities()}，这里保持同一语义，
     * 暂停时目标视图的实体也静止（不会出现暂停中远景实体继续插值的画面）。
     *
     * 逐视图隔离：一个视图失败只跳过它本 tick，其余视图继续；视图内部连续失败会自行停用。
     * 只推进实体，不调用 {@link ClientLevel#tick()}（不推进时间 / 天气 / 区块）。
     */
    public static void tick(Minecraft mc) {
        if (mc == null || mc.level == null || mc.player == null || mc.isPaused()) {
            return;
        }
        if (VIEWS.isEmpty()) {
            return;
        }
        // H6-5 计量：关闭时只做一次布尔判断，不取时间、不分配、不进入汇总。
        boolean stats = Config.debugLogging;
        for (Map.Entry<String, DimensionView> entry : VIEWS.entrySet()) {
            DimensionView view = entry.getValue();
            if (view.isMain() || view.level() == null) {
                continue;
            }
            long startNanos = stats ? System.nanoTime() : 0L;
            try {
                view.tickEntities();
            } catch (Throwable t) {
                FatalErrors.rethrowIfFatal(t);
                ErrorLog.logRateLimited("CameraView", "tick-view:" + entry.getKey(), 5000L,
                        "跨维度视图实体 tick 异常（维度 " + entry.getKey() + "）：本 tick 跳过该视图，其余视图继续", t);
            } finally {
                if (stats) {
                    recordTickStat(entry.getKey(), System.nanoTime() - startNanos);
                }
            }
        }
        if (stats && ++tickStatTicks >= TICK_STAT_INTERVAL) {
            tickStatTicks = 0;
            logTickStats();
        }
    }

    /** H6-5 计量：把一个视图本 tick 的 {@code tickEntities()} 耗时并入该维度的窗口样本。 */
    private static void recordTickStat(String dimension, long nanos) {
        TickStat stat = TICK_STATS.get(dimension);
        if (stat == null) {
            stat = new TickStat();
            TICK_STATS.put(dimension, stat);
        }
        stat.record(nanos);
    }

    /**
     * H6-5 计量：每 100 客户端 tick 每个维度打一行，然后清零该维度窗口。
     *
     * <p>{@code entities} 取 {@code entitiesForRendering()} 的条目数（允许 O(n)，每 100 tick 一次），
     * 与耗时样本同窗口；视图已关闭时按 0 计。{@code avgUs / p50Us / maxUs} 都是 CPU 提交区间。
     */
    private static void logTickStats() {
        for (Map.Entry<String, TickStat> entry : TICK_STATS.entrySet()) {
            TickStat stat = entry.getValue();
            int samples = stat.samples;
            if (samples == 0) {
                stat.reset();
                continue;
            }
            DimensionView view = VIEWS.get(entry.getKey());
            ClientLevel level = view != null ? view.level() : null;
            int entities = 0;
            if (level != null) {
                for (Entity ignored : level.entitiesForRendering()) {
                    entities++;
                }
            }
            LOGGER.info("[camera-view] client-tick dim={} samples={} avgUs={} p50Us={} maxUs={} entities={}",
                    entry.getKey(), samples, stat.sumUs / samples, stat.percentile50Us(), stat.maxUs, entities);
            stat.reset();
        }
    }

    /** 世界退出（客户端 tick）：释放全部目标视图；{@link #MAIN} 不受影响。 */
    public static void closeAll() {
        reloadPending = false;
        FAILURE_RETRY_AT.clear();
        TICK_STATS.clear();
        tickStatTicks = 0;
        // 缓存持有旧世界实例：不清理会把整个 ClientLevel 留到下一个存档
        cachedLevel = null;
        cachedDimensionId = "";
        if (VIEWS.isEmpty()) {
            return;
        }
        int closed = VIEWS.size();
        for (Map.Entry<String, DimensionView> entry : VIEWS.entrySet()) {
            try {
                entry.getValue().close();
            } catch (Throwable t) {
                FatalErrors.rethrowIfFatal(t);
                LOGGER.warn("[dimension] 释放目标视图失败：{}（继续释放其余视图）", entry.getKey(), t);
            }
        }
        VIEWS.clear();
        // 槽可能留在池里等复用：断开对已关闭渲染器的强引用，否则独立 RenderBuffers 会一起留在内存里
        LaneCullSlots.dropOwners();
        LOGGER.info("[dimension] 已释放 {} 个跨维度视图", closed);
    }
}
