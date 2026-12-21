package com.immersivecinematics.immersive_cinematics.client.dimension;

import com.immersivecinematics.immersive_cinematics.Config;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import com.immersivecinematics.immersive_cinematics.util.FatalErrors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.Vec3d;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.world.WorldEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;

/**
 * 一条跨维度 lane 的目标视图：独立的 {@link WorldClient} + {@link RenderGlobal}。
 *
 * 玩家本身不跨维度（没有传送语义）：lane 渲染期间由 {@code LaneRenderer} 临时把全局
 * {@code Minecraft.world} / {@code Minecraft.renderGlobal} / {@code RenderManager.world} 指向本视图，
 * pass 结束即还原；主画面继续用玩家当前维度。
 *
 * {@link DimensionViews#MAIN} 是「玩家当前维度」哨兵：所有访问器对它都是 no-op / {@code null}，
 * 渲染侧走原来的 {@code mc.world} / {@code mc.renderGlobal}，不产生任何额外分配或状态切换。
 *
 * 1.12.2 适配：1.12 没有独立 {@code LightTexture}（光照贴图由全局 {@code EntityRenderer} 维护、只在
 * 主世界维度刷新），因此本类不持有独立光照贴图；目标视图与主画面共用原版光照贴图。
 * 1.12 的 {@link RenderGlobal} 没有窗口尺寸缓存（视口由全局 Framebuffer 决定），{@link #resize} 为空操作；
 * 视锥中心由 lane 渲染侧在 {@code setupTerrain(Entity, ...)} 传入相机实体时推进，{@link #updateViewCenter}
 * 只保留跨版本接口。
 *
 * 生命周期：由 {@link DimensionViews#acquire} 惰性创建（渲染线程），跨帧持有；世界退出时
 * {@link DimensionViews#closeAll()} 统一 {@link #close()}。没有 lane 用它的那一帧不关闭。
 */
public final class DimensionView {

    private static final Logger LOGGER = LogManager.getLogger("ImmersiveCinematics/CameraView");
    /** 实体活性诊断输出间隔（客户端 tick）。 */
    private static final int LOG_INTERVAL_TICKS = 20;
    /** 哨兵维度号（真实维度不会是 Integer.MIN_VALUE）。 */
    private static final int NO_DIMENSION = Integer.MIN_VALUE;

    private final Minecraft minecraft;
    private final int dimension;
    private final WorldClient level;
    private final RenderGlobal renderer;

    /** 实体 tick 连续失败次数（成功一次即归零）。 */
    private int tickFailures;
    /** 实体活性诊断的 tick 计数（仅日志节流）。 */
    private int logTickCounter;
    /** 实体 tick 已停用：连续失败达阈值或视图已关闭，不再推进该维度的实体。 */
    private boolean tickDisabled;

    /** 玩家当前维度哨兵（不持有任何目标资源）。 */
    private DimensionView() {
        this.minecraft = null;
        this.dimension = NO_DIMENSION;
        this.level = null;
        this.renderer = null;
    }

    DimensionView(Minecraft minecraft, int dimension, WorldClient level, RenderGlobal renderer) {
        this.minecraft = minecraft;
        this.dimension = dimension;
        this.level = level;
        this.renderer = renderer;
    }

    /** 是否为「玩家当前维度」哨兵。 */
    public boolean isMain() {
        return this.level == null;
    }

    /** 目标维度数字 id（1.12.2 的维度标识；哨兵返回 {@link Integer#MIN_VALUE}）。 */
    public int dimensionId() {
        return this.dimension;
    }

    /** 目标维度的客户端世界；哨兵为 {@code null}（主画面用 {@code mc.world}）。 */
    @Nullable
    public WorldClient level() {
        return this.level;
    }

    /** 目标维度的渲染器；哨兵为 {@code null}（主画面用 {@code mc.renderGlobal}）。 */
    @Nullable
    public RenderGlobal renderer() {
        return this.renderer;
    }

    /**
     * 推进目标维度的实体：插值（{@code prevPosX} 等）、动画、末影龙部件等，
     * 语义对应原版世界 tick 里的 {@code World#updateEntities()}。
     *
     * 只推进实体与方块实体，不推进时间 / 天气 / 区块。
     * 主世界哨兵（{@code level == null}）与已停用的视图直接返回；逐次失败计入
     * {@link #tickFailures}，连续 3 次失败停用该视图的实体 tick，避免每 tick 抛异常刷屏。
     */
    public void tickEntities() {
        if (this.level == null || this.tickDisabled) {
            return;
        }
        try {
            this.level.updateEntities();
            this.tickFailures = 0;
        } catch (Throwable t) {
            FatalErrors.rethrowIfFatal(t);
            this.tickFailures++;
            ErrorLog.logRateLimited("CameraView", "tick:" + this.dimension, 5000L,
                    "目标维度实体 tick 异常（维度 " + this.dimension + "，连续 " + this.tickFailures + " 次）", t);
            if (this.tickFailures >= 3) {
                this.tickDisabled = true;
            }
            return;
        }
        if (Config.debugLogging && ++this.logTickCounter >= LOG_INTERVAL_TICKS) {
            this.logTickCounter = 0;
            try {
                logClientTick();
            } catch (Throwable t) {
                // 诊断日志自身失败不算实体 tick 失败：不影响 tickFailures / 停用判定
                FatalErrors.rethrowIfFatal(t);
                ErrorLog.logRateLimited("CameraView", "client-log:" + this.dimension, 5000L,
                        "实体活性日志输出失败（维度 " + this.dimension + "）：跳过本次日志", t);
            }
        }
    }

    /**
     * 客户端实体活性诊断：每 {@value #LOG_INTERVAL_TICKS} tick 打一行目标视图可见实体的 tick 状态
     * （前缀 {@code [camera-view] entity-sample}；{@link Config#debugLogging} 关闭时不进入）。
     *
     * <p>只遍历 {@code loadedEntityList} 的视图，不复制集合；采样最多 8 个。
     * {@code moved=<posX-prevPosX != 0>} 区分「收到移动包并插值」与「位置仍是快照」。
     */
    private void logClientTick() {
        StringBuilder samples = null;
        int count = 0;
        for (Entity entity : this.level.loadedEntityList) {
            count++;
            if (count > 8) {
                continue;
            }
            if (samples == null) {
                samples = new StringBuilder(200);
            }
            ResourceLocation typeKey = EntityList.getKey(entity);
            samples.append(" sample=[id=").append(entity.getEntityId())
                    .append(" type=").append(typeKey)
                    .append(" tick=").append(entity.ticksExisted)
                    .append(" pos=(");
            appendFixed2(samples, entity.posX).append(',');
            appendFixed2(samples, entity.posY).append(',');
            appendFixed2(samples, entity.posZ).append(") old=(");
            appendFixed2(samples, entity.prevPosX).append(',');
            appendFixed2(samples, entity.prevPosY).append(',');
            appendFixed2(samples, entity.prevPosZ)
                    .append(") moved=").append(entity.posX - entity.prevPosX != 0.0)
                    .append(']');
        }
        StringBuilder line = new StringBuilder(320);
        line.append("[camera-view] entity-sample dim=").append(this.dimension)
                .append(" entities=").append(count);
        if (samples != null) {
            line.append(samples);
        }
        LOGGER.info(line.toString());
    }

    /** 追加保留 2 位小数的数值（四舍五入；不用 {@code String.format}，避免分配与本地化差异）。 */
    private static StringBuilder appendFixed2(StringBuilder sb, double value) {
        long scaled = Math.round(Math.abs(value) * 100.0);
        if (value < 0 && scaled != 0) {
            sb.append('-');
        }
        sb.append(scaled / 100).append('.');
        long fraction = scaled % 100;
        if (fraction < 10) {
            sb.append('0');
        }
        sb.append(fraction);
        return sb;
    }

    /**
     * 把目标视图的区块缓存中心 / 半径对齐到该 lane 的相机。
     *
     * 1.12.2 适配：{@code ChunkProviderClient} 没有视距 / 中心设置接口，{@link RenderGlobal} 的视锥中心由
     * {@code setupTerrain(Entity, ...)} 的相机实体决定，且区块到达由连接层负责；这里保留跨版本接口，
     * 不直接改写共享状态。
     *
     * @param cameraPos    该 lane 本帧的相机位置
     * @param viewDistance 玩家当前有效视距（lane 无独立视距覆盖）
     */
    public void updateViewCenter(Vec3d cameraPos, int viewDistance) {
        // 1.12.2 无与 ClientChunkCache#updateViewCenter/updateViewRadius 对应的公开接口
    }

    /** 窗口尺寸变化：1.12.2 的 RenderGlobal 不缓存窗口尺寸（视口由全局 Framebuffer 管理），无需处理。 */
    public void resize(int width, int height) {
        // 1.12.2 无 RenderGlobal#resize 对应物
    }

    /** F3+T 资源重载：目标渲染器重建破坏图标等资源（调用方保证在渲染线程）。 */
    public void onResourceReload(Minecraft mc) {
        if (this.renderer != null) {
            this.renderer.onResourceManagerReload(mc.getResourceManager());
        }
    }

    /**
     * 释放目标视图的全部 GL / 区块资源（渲染线程）。
     * {@link RenderGlobal#setWorldAndLoadRenderers(WorldClient)} 传 {@code null} 会移除事件监听、停止区块编译线程、
     * 删除视锥；随后 {@code deleteAllDisplayLists()} 释放星空 / 天穹等显示列表。
     * 目标世界由本类构造时触发了 {@code WorldEvent.Load}，释放时对称补发 {@code WorldEvent.Unload}。
     * {@code setWorldAndLoadRenderers} 会改写共享的 {@code RenderManager.world}，必须立刻还原到玩家当前世界。
     */
    public void close() {
        // 关闭后视图可能仍被某帧的 lane 短暂持有：先停掉实体 tick，避免向已释放的世界推进实体
        this.tickDisabled = true;
        if (this.renderer != null) {
            try {
                this.renderer.setWorldAndLoadRenderers(null);
            } catch (Throwable t) {
                // 释放失败不阻断后续关闭：区块资源最多留到进程结束
                FatalErrors.rethrowIfFatal(t);
            } finally {
                Minecraft mc = this.minecraft;
                if (mc != null) {
                    mc.getRenderManager().setWorld(mc.world);
                }
            }
            try {
                this.renderer.deleteAllDisplayLists();
            } catch (Throwable t) {
                FatalErrors.rethrowIfFatal(t);
            }
        }
        if (this.level != null) {
            try {
                MinecraftForge.EVENT_BUS.post(new WorldEvent.Unload(this.level));
            } catch (Throwable t) {
                FatalErrors.rethrowIfFatal(t);
            }
        }
    }

    /** 创建玩家当前维度哨兵（只由 {@link DimensionViews} 调用一次）。 */
    static DimensionView main() {
        return new DimensionView();
    }
}
