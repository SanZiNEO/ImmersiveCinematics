package com.immersivecinematics.immersive_cinematics.client.dimension;

import com.immersivecinematics.immersive_cinematics.Config;
import com.immersivecinematics.immersive_cinematics.client.lane.LaneCullSlots;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import com.immersivecinematics.immersive_cinematics.util.FatalErrors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.DimensionType;
import net.minecraft.world.EnumDifficulty;
import net.minecraft.world.GameType;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.world.WorldEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 跨维度视图登记表：按维度 id 惰性创建 / 复用 {@link DimensionView}。
 *
 * 解析口径（{@link #acquire}）：
 * <ul>
 *   <li>维度为空 / 等于玩家当前维度 → {@link #MAIN}（不分配、不切换，主画面口径与原来逐位相同）；</li>
 *   <li>非法 id / 未连接 / 维度未注册 → {@code null}，该 lane 本帧不上屏；同一维度 5s 内只告警一次
 *       （失败逐帧复现，不限频会刷屏）；</li>
 *   <li>其余 → 目标视图（首次创建：独立 {@link RenderGlobal} + {@link WorldClient}，创建后立即把被
 *       {@code setWorldAndLoadRenderers} 改写的共享 {@code RenderManager.world} 还原到玩家当前世界）。</li>
 * </ul>
 *
 * 1.12.2 维度标识是整数（原版 0 / -1 / 1；模组维度为 Forge 注册的数字 id）。字符串口径：
 * {@code minecraft:overworld} / {@code minecraft:the_nether} / {@code minecraft:the_end} 对应原版三维，
 * 其余维度用 {@code dim:<数字id>}（也接受纯数字、{@code DimensionType} 名称以及 {@link #registerDimensionType}
 * 登记过的别名）。
 *
 * 线程：{@link #acquire} / {@link #processPending} / {@link #resize} / {@link #closeAll} 只在渲染线程
 * （客户端 tick 与渲染同线程）；{@link #requestResourceReload} / {@link #registerDimensionType} 可能来自
 * 资源重载或网络线程，只写 volatile 标志 / 并发 map，绝不直接碰 GL。
 *
 * 生命周期：目标视图跨帧持有，不因为某一帧没有 lane 使用而关闭；世界退出时 {@link #closeAll()} 统一释放。
 */
public final class DimensionViews {

    private static final Logger LOGGER = LogManager.getLogger("ImmersiveCinematics/DimensionViews");

    /** 玩家当前维度哨兵。 */
    public static final DimensionView MAIN = DimensionView.main();

    /** 已创建的目标视图（维度键 → 视图）；渲染线程读写。 */
    private static final Map<String, DimensionView> VIEWS = new HashMap<>();

    /** 服务端元数据登记：维度 id → 维度类型 id（原样保留元数据，供诊断与兼容调用方）。 */
    private static final Map<ResourceLocation, ResourceLocation> DIMENSION_TYPES = new ConcurrentHashMap<>();

    /** 维度别名字符串 → 1.12 数字维度 id（由 {@link #registerDimensionType} 写入；并发 map）。 */
    private static final Map<String, Integer> DIMENSION_IDS = new ConcurrentHashMap<>();

    /** 数字维度 id → 登记时的维度别名字符串（反向映射：{@link #currentDimensionId} 返回与脚本一致的口径）。 */
    private static final Map<Integer, String> DIMENSION_NAMES = new ConcurrentHashMap<>();

    /**
     * 失败限频：维度 id → 允许重试 / 告警的时刻（{@link System#nanoTime()}）。
     * 并发 map：{@link #registerDimensionType} 可能来自网络线程，渲染线程只做 get / put / remove。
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
    private static WorldClient cachedLevel;
    private static String cachedDimensionId = "";

    private DimensionViews() {
    }

    /**
     * 玩家当前维度的 id 字符串（{@code namespace:path} / {@code dim:<数字>}），按世界实例缓存：
     * lane 解析 / 内容档判定 / 视图中心判定都拿它做比较，逐帧调用不再分配。
     * 只在渲染线程（客户端主线程）调用。
     */
    public static String currentDimensionId(WorldClient level) {
        if (level == null) {
            return "";
        }
        if (level != cachedLevel) {
            cachedLevel = level;
            cachedDimensionId = dimensionIdString(level.provider.getDimension());
        }
        return cachedDimensionId;
    }

    /** 1.12 数字维度 → 字符串口径（登记过的别名优先，保证与脚本写法一致）。 */
    private static String dimensionIdString(int dimension) {
        String registered = DIMENSION_NAMES.get(dimension);
        if (registered != null) {
            return registered;
        }
        if (dimension == 0) {
            return "minecraft:overworld";
        }
        if (dimension == -1) {
            return "minecraft:the_nether";
        }
        if (dimension == 1) {
            return "minecraft:the_end";
        }
        return "dim:" + dimension;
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
        WorldClient current = mc.world;
        if (current == null) {
            return null;
        }
        if (dimension.equals(currentDimensionId(current))) {
            return MAIN;
        }
        // 失败限频：窗口内直接返回，不解析 id / 不查维度注册
        long now = System.nanoTime();
        Long retryAt = FAILURE_RETRY_AT.get(dimension);
        if (retryAt != null && now < retryAt) {
            return null;
        }
        DimensionView existing = VIEWS.get(dimension);
        if (existing != null) {
            return existing;
        }
        NetHandlerPlayClient connection = mc.getConnection();
        if (connection == null) {
            return fail(dimension, "客户端尚未连接服务器，无法解析维度");
        }
        Integer resolved = parseDimensionId(dimension);
        if (resolved == null) {
            return fail(dimension, "维度 id 非法或未注册");
        }
        int dimensionId = resolved.intValue();
        if (dimensionId == current.provider.getDimension()) {
            return MAIN;
        }
        DimensionView view = create(mc, connection, dimension, dimensionId, current);
        if (view == null) {
            // 详细异常已在 create 内记录；这里只进入重试窗口，避免逐帧重建 / 刷屏
            FAILURE_RETRY_AT.put(dimension, System.nanoTime() + FAILURE_RETRY_NANOS);
            return null;
        }
        VIEWS.put(dimension, view);
        FAILURE_RETRY_AT.remove(dimension);
        return view;
    }

    /** 把脚本维度字符串解析为 1.12 数字维度 id；失败返回 {@code null}。 */
    private static Integer parseDimensionId(String dimension) {
        Integer mapped = DIMENSION_IDS.get(dimension);
        if (mapped != null) {
            return mapped;
        }
        Integer direct = parseDimensionToken(dimension);
        if (direct != null) {
            return direct;
        }
        int colon = dimension.indexOf(':');
        if (colon >= 0) {
            return parseDimensionToken(dimension.substring(colon + 1));
        }
        return null;
    }

    /** 解析单个维度记号：数字 / {@code DimensionType} 名称。 */
    private static Integer parseDimensionToken(String token) {
        Integer number = tryParseInt(token);
        if (number != null) {
            return number;
        }
        try {
            return DimensionType.byName(token).getId();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static Integer tryParseInt(String value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        try {
            return Integer.valueOf(Integer.parseInt(value));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 创建目标视图（渲染线程；失败返回 {@code null} 并记录一次详细异常）。 */
    private static DimensionView create(Minecraft mc, NetHandlerPlayClient connection, String dimensionId,
                                        int dimension, WorldClient current) {
        WorldClient level = null;
        RenderGlobal renderer = null;
        try {
            WorldSettings settings = new WorldSettings(0L, GameType.SURVIVAL, false, false, WorldType.DEFAULT);
            level = new WorldClient(connection, settings, dimension, EnumDifficulty.NORMAL, mc.profiler);
            renderer = new RenderGlobal(mc);
            // setWorldAndLoadRenderers 会把共享的 RenderManager.world 切到目标世界：立刻还原，主画面这一帧还没开始渲染
            renderer.setWorldAndLoadRenderers(level);
            mc.getRenderManager().setWorld(current);
            int viewDistance = mc.gameSettings.renderDistanceChunks;
            LOGGER.info("[dimension] 已创建跨维度视图：{}（维度 {}，视距 {} 区块）",
                    dimensionId, dimension, viewDistance);
            return new DimensionView(mc, dimension, level, renderer);
        } catch (Throwable t) {
            FatalErrors.rethrowIfFatal(t);
            ErrorLog.logRateLimited("Render", "dimension-create:" + dimensionId, 5000L,
                    "跨维度视图创建失败（维度 " + dimensionId + "）：该 lane 本帧不上屏，主画面保持基画面", t);
            releaseFailed(mc, current, level, renderer);
            return null;
        }
    }

    /** 创建失败时释放已分配的资源，并把共享 {@code RenderManager.world} 还原到玩家当前世界。 */
    private static void releaseFailed(Minecraft mc, WorldClient current, WorldClient level, RenderGlobal renderer) {
        if (renderer != null) {
            try {
                renderer.setWorldAndLoadRenderers(null);
            } catch (Throwable t) {
                FatalErrors.rethrowIfFatal(t);
            } finally {
                mc.getRenderManager().setWorld(current);
            }
            try {
                renderer.deleteAllDisplayLists();
            } catch (Throwable t) {
                FatalErrors.rethrowIfFatal(t);
            }
        }
        if (level != null) {
            try {
                MinecraftForge.EVENT_BUS.post(new WorldEvent.Unload(level));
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
     * 登记维度的类型（服务端元数据包的落点）。1.12.2 维度由数字 id 标识：
     * 若 {@code type} 可解析为 {@code DimensionType} 名 / 数字，或 {@code dimension} 本身可解析，则同时记下
     * 字符串别名 → 数字 id 映射，供 {@link #acquire} 与 {@link #currentDimensionId} 使用。
     * 网络线程可调用：只写并发 map，不碰 GL。
     */
    public static void registerDimensionType(ResourceLocation dimension, ResourceLocation type) {
        if (dimension == null || type == null) {
            return;
        }
        DIMENSION_TYPES.put(dimension, type);
        Integer id = parseDimensionToken(type.getPath());
        if (id == null) {
            id = parseDimensionId(dimension.toString());
        }
        if (id != null) {
            DIMENSION_IDS.put(dimension.toString(), id);
            // 原版三维沿用固定名称，避免异常元数据把 "minecraft:overworld" 等别名覆盖成模组维度名
            if (id != 0 && id != -1 && id != 1) {
                DIMENSION_NAMES.put(id, dimension.toString());
            }
        }
        // 之前因缺少维度类型失败过的维度：清掉窗口，下一次 acquire 立即按新元数据重试
        FAILURE_RETRY_AT.remove(dimension.toString());
    }

    /** 资源重载监听器调用（可能不在渲染线程）：只置位，GL 重建留给 {@link #processPending}。 */
    public static void requestResourceReload() {
        reloadPending = true;
    }

    /** 帧首（渲染线程）：资源重载后重建各目标渲染器的资源并整帧重建区块网格。 */
    public static void processPending(Minecraft mc) {
        if (!reloadPending) {
            return;
        }
        reloadPending = false;
        for (Map.Entry<String, DimensionView> entry : VIEWS.entrySet()) {
            DimensionView view = entry.getValue();
            try {
                view.onResourceReload(mc);
                RenderGlobal renderer = view.renderer();
                if (renderer != null) {
                    renderer.loadRenderers();
                }
            } catch (Throwable t) {
                FatalErrors.rethrowIfFatal(t);
                LOGGER.warn("[dimension] 资源重载后重建目标视图失败：{}（该维度 lane 可能缺块，等待下次重载）",
                        entry.getKey(), t);
            }
        }
    }

    /** 窗口尺寸变化（渲染线程）：目标视图无独立窗口状态，仅保留跨版本接口。 */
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
     * 门与主世界同口径：没有世界 / 没有玩家 / 游戏暂停时不推进。
     *
     * 逐视图隔离：一个视图失败只跳过它本 tick，其余视图继续；视图内部连续失败会自行停用。
     * 只推进实体与方块实体，不调用 {@code WorldClient#tick()}（不推进时间 / 天气 / 区块）。
     */
    public static void tick(Minecraft mc) {
        if (mc == null || mc.world == null || mc.player == null || mc.isGamePaused()) {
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
     * <p>{@code entities} 取 {@code loadedEntityList} 的条目数（允许 O(n)，每 100 tick 一次），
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
            WorldClient level = view != null ? view.level() : null;
            int entities = level != null ? level.loadedEntityList.size() : 0;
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
        // 缓存持有旧世界实例：不清理会把整个 WorldClient 留到下一个存档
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
        // 槽可能留在池里等复用：断开对已关闭渲染器的强引用，否则独立 RenderGlobal 会一起留在内存里
        LaneCullSlots.dropOwners();
        LOGGER.info("[dimension] 已释放 {} 个跨维度视图", closed);
    }
}
