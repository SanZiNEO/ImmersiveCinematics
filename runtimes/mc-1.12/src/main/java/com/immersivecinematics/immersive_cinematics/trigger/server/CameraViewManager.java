package com.immersivecinematics.immersive_cinematics.trigger.server;

import com.immersivecinematics.immersive_cinematics.Config;
import com.immersivecinematics.immersive_cinematics.trigger.network.C2SCameraViewPacket;
import com.immersivecinematics.immersive_cinematics.trigger.network.NetworkHandler;
import com.immersivecinematics.immersive_cinematics.trigger.network.S2CCameraViewPacket;
import com.immersivecinematics.immersive_cinematics.trigger.network.S2CDimensionInfoPacket;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.ints.IntIterator;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityAreaEffectCloud;
import net.minecraft.entity.EntityLeashKnot;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.EntityLiving;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.ai.attributes.AttributeMap;
import net.minecraft.entity.ai.attributes.IAttributeInstance;
import net.minecraft.entity.item.EntityArmorStand;
import net.minecraft.entity.item.EntityBoat;
import net.minecraft.entity.item.EntityEnderCrystal;
import net.minecraft.entity.item.EntityEnderEye;
import net.minecraft.entity.item.EntityEnderPearl;
import net.minecraft.entity.item.EntityExpBottle;
import net.minecraft.entity.item.EntityFallingBlock;
import net.minecraft.entity.item.EntityFireworkRocket;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.item.EntityItemFrame;
import net.minecraft.entity.item.EntityMinecart;
import net.minecraft.entity.item.EntityPainting;
import net.minecraft.entity.item.EntityTNTPrimed;
import net.minecraft.entity.item.EntityXPOrb;
import net.minecraft.entity.passive.IAnimals;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.entity.projectile.EntityArrow;
import net.minecraft.entity.projectile.EntityDragonFireball;
import net.minecraft.entity.projectile.EntityEgg;
import net.minecraft.entity.projectile.EntityEvokerFangs;
import net.minecraft.entity.projectile.EntityFireball;
import net.minecraft.entity.projectile.EntityFishHook;
import net.minecraft.entity.projectile.EntityLlamaSpit;
import net.minecraft.entity.projectile.EntityPotion;
import net.minecraft.entity.projectile.EntityShulkerBullet;
import net.minecraft.entity.projectile.EntitySmallFireball;
import net.minecraft.entity.projectile.EntitySnowball;
import net.minecraft.entity.projectile.EntitySpectralArrow;
import net.minecraft.entity.projectile.EntityTippedArrow;
import net.minecraft.entity.projectile.EntityWitherSkull;
import net.minecraft.inventory.EntityEquipmentSlot;
import net.minecraft.item.ItemStack;
import net.minecraft.network.EnumConnectionState;
import net.minecraft.network.EnumPacketDirection;
import net.minecraft.network.Packet;
import net.minecraft.network.PacketBuffer;
import net.minecraft.network.datasync.EntityDataManager;
import net.minecraft.network.play.server.SPacketChunkData;
import net.minecraft.network.play.server.SPacketDestroyEntities;
import net.minecraft.network.play.server.SPacketEntityEffect;
import net.minecraft.network.play.server.SPacketEntityEquipment;
import net.minecraft.network.play.server.SPacketEntityMetadata;
import net.minecraft.network.play.server.SPacketEntityProperties;
import net.minecraft.network.play.server.SPacketEntityVelocity;
import net.minecraft.network.play.server.SPacketSetPassengers;
import net.minecraft.network.play.server.SPacketSpawnExperienceOrb;
import net.minecraft.network.play.server.SPacketSpawnMob;
import net.minecraft.network.play.server.SPacketSpawnObject;
import net.minecraft.network.play.server.SPacketSpawnPainting;
import net.minecraft.network.play.server.SPacketSpawnPlayer;
import net.minecraft.network.play.server.SPacketUnloadChunk;
import net.minecraft.network.play.server.SPacketUseBed;
import net.minecraft.potion.PotionEffect;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.gen.ChunkProviderServer;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.fml.common.network.internal.FMLNetworkHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 跨维度视图服务端流式加载：玩家本体留在原维度，客户端按目标维度 lane 上报视图，
 * 服务端按 {@code (玩家, 视图 id)} 独立维护「区块 + 实体配对 + 虚拟玩家」。
 *
 * <p>1.12.2 适配：跨维度视图与同维度虚拟中心（{@link CameraCenterManager}）并行但互不干扰：
 * <ul>
 *   <li>区块：{@code ChunkProviderServer} 取 / 加载相机半径内的已加载区块，打包为原版
 *       {@code SPacketChunkData} 经 {@link S2CCameraViewPacket} 发到客户端目标视图；离开半径的区块补发
 *       {@code SPacketUnloadChunk}。区块加载中心即视图中心（由视图维持不卸载）。</li>
 *   <li>实体：按 {@code (玩家 UUID, 目标维度)} 维护共享实体流（{@link CameraEntityStream}）。初始状态
 *       用原版生成包 + 元数据 / 属性 / 装备 / 效果只发一次；持续更新由实体追踪广播的镜像
 *       （{@link #mirrorTrackedEntityPacket}）转发同一批原版包；视图只是订阅者，最后一个订阅者离开 /
 *       实体被移除时补发 {@code SPacketDestroyEntities}。</li>
 *   <li>刷怪：每个视图一个 {@link CameraAnchorVirtualPlayer}（纯坐标引用，不进世界），供
 *       刷怪 / 消失判定的「最近玩家」使用。</li>
 * </ul>
 *
 * 线程：所有入口都在服务端主线程；状态表只在主线程读写。
 */
public final class CameraViewManager {

    public static final CameraViewManager INSTANCE = new CameraViewManager();
    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/CameraView");

    /** 区块差集刷新间隔（tick）。 */
    private static final int CHUNK_INTERVAL = 5;
    /** 实体配对刷新间隔（tick）。 */
    private static final int ENTITY_INTERVAL = 10;
    /** 实体配对半径（格）。 */
    private static final double ENTITY_RANGE = 64.0;
    /** 刷怪门 / 消失判定的水平资格半径（格，同原版 128 格口径）。 */
    private static final double SPAWN_GATE_SQ = 16384.0;
    /** 服务端实际发送的区块半径上限（区块数）。 */
    private static final int MAX_CHUNK_RADIUS = 8;
    /** 自定义通道单包上限（1.12 Forge 客户端 / 服务端 CustomPayload 上限 1 MiB，留出信封头余量）。 */
    private static final int MAX_ENVELOPE_PAYLOAD = 1_000_000;

    private final Map<ViewKey, ViewState> views = new HashMap<ViewKey, ViewState>();
    /** 被相机视图保活的维度（Forge DimensionManager 会在无玩家维度时卸载下界 / 末地）。 */
    private final IntSet keptDimensions = new IntOpenHashSet();
    /** 实体流：{@code (玩家 UUID, 目标维度)} → 共享的实体通道（视图只是订阅者）。 */
    private final Map<StreamKey, CameraEntityStream> streams = new HashMap<StreamKey, CameraEntityStream>();

    /**
     * H6-5 计量：当前 100 tick 窗口内已提交的信封数与载荷字节数。
     * {@link Config#debugLogging} 关闭时仍累加（两个 {@code long} 自增，无分配），
     * 只是不进入格式化 / 日志分支。
     */
    private long statEnvelopes;
    private long statBytes;

    private CameraViewManager() {}

    // ===== 包入口 =====

    /** 客户端视图上报：{@code active=false} 释放；否则新建 / 更新并确保区块加载。 */
    public void handle(C2SCameraViewPacket packet, EntityPlayerMP player) {
        if (player == null || packet.viewId() == null || packet.viewId().isEmpty() || packet.viewId().length() > 128) {
            return;
        }
        ViewKey key = new ViewKey(player.getUniqueID(), packet.viewId());
        if (!packet.active()) {
            release(key, "client-end");
            return;
        }
        MinecraftServer server = player.getServer();
        if (server == null) {
            return;
        }
        // 1.12.2 维度标识是整数维度 id；只接受服务端已加载的维度。
        int dimensionId = packet.dimension();
        WorldServer level = resolveLevel(server, dimensionId);
        if (level == null) {
            if (Config.debugLogging) {
                LOGGER.info("[camera-view] 忽略未知维度 玩家={} 视图={} 维度={}",
                        player.getName(), packet.viewId(), dimensionId);
            }
            return;
        }
        // 1.12.2 Forge 会把没有玩家的维度排队卸载（Queueing dimension to unload）：
        // 视图期间保持目标维度常驻，最后一个视图释放后再交还卸载权。
        keepDimension(dimensionId);

        if (player.world == level) {
            // 玩家本体已在目标维度：原版追踪负责该维度，视图流只会造成重复配对
            release(key, "player-in-dimension");
            return;
        }

        ViewState st = views.get(key);
        if (st == null) {
            st = new ViewState(key, player);
            views.put(key, st);
            if (Config.debugLogging) {
                LOGGER.info("[camera-view] 新建视图 玩家={} 视图={} 维度={}",
                        player.getName(), packet.viewId(), dimensionId);
            }
        }
        st.player = player;
        st.lastReportTick = server.getTickCounter();
        st.radius = MathHelper.clamp(packet.radius(), 2, 12);

        Vec3d pos = new Vec3d(packet.x(), packet.y(), packet.z());
        if (st.level != level) {
            // 维度变化：旧维度的区块 / 实体全部作废（仍按旧维度标签补发 forget），再按新维度重建
            releaseStream(st, "dimension-change");
            st.level = level;
            st.lastChunkTick = 0L;
            st.lastEntityTick = 0L;
        }
        st.dimension = dimensionId;
        st.pos = pos;
        updateVirtual(st);
        ensureTicket(st);
        level.resetUpdateEntityTick();
    }

    // ===== tick =====

    /**
     * 每 tick：超时 / 玩家消失 / 维度卸载兜底释放，并刷新区块与实体流。
     * 客户端停发（崩溃 / 断线 / END 丢失）时不会让目标维度的区块加载与流永久留在服务端。
     */
    public void tick(MinecraftServer server) {
        if (views.isEmpty()) {
            return;
        }
        long now = server.getTickCounter();
        long timeout = Math.max(100L, 5L * Config.cameraCenterReportInterval);
        for (ViewState st : new ArrayList<ViewState>(views.values())) {
            EntityPlayerMP player = st.player;
            if (player == null || player.isDead) {
                release(st.key, "player-gone");
                continue;
            }
            if (st.level == null || !isLoadedLevel(server, st.level)) {
                release(st.key, "level-unloaded");
                continue;
            }
            if (now - st.lastReportTick > timeout) {
                release(st.key, "timeout");
                continue;
            }
            if (player.world == st.level) {
                // 玩家自己进入目标维度：原版追踪接管，服务端流必须让位（否则重复配对 / 误删）
                release(st.key, "player-in-dimension");
                continue;
            }
            st.level.resetUpdateEntityTick();
            // 1.12 无全区块票据：每 tick 触碰已发送区块，清掉区块卸载队列标记，保持视图范围内区块常驻。
            keepChunksLoaded(st);
            if (now - st.lastChunkTick >= CHUNK_INTERVAL) {
                sendChunks(st, now);
            }
            if (now - st.lastEntityTick >= ENTITY_INTERVAL) {
                sendEntities(st, now);
            }
        }
        if (Config.debugLogging && server.getTickCounter() % 100 == 0) {
            logStats(server);
        }
    }

    /**
     * H6-5 计量：每 100 tick 汇总本窗口的信封数 / 字节数 / 活跃流与实体数，然后清零。
     * 只在 {@link Config#debugLogging} 下进入；{@code entities} 是各流 {@code interests} 的大小之和
     * （同一实体被多个视图订阅时按流各计一次）。
     */
    private void logStats(MinecraftServer server) {
        int entities = 0;
        for (CameraEntityStream stream : streams.values()) {
            entities += stream.interests.size();
        }
        LOGGER.info("[camera-view] stats tick={} streams={} views={} envelopes={} bytes={} entities={}",
                server.getTickCounter(), streams.size(), views.size(), statEnvelopes, statBytes, entities);
        statEnvelopes = 0L;
        statBytes = 0L;
    }

    // ===== 释放 =====

    public void onPlayerQuit(EntityPlayerMP player) {
        if (player == null) {
            return;
        }
        UUID uuid = player.getUniqueID();
        for (ViewState st : new ArrayList<ViewState>(views.values())) {
            if (st.key.player.equals(uuid)) {
                release(st.key, "quit");
            }
        }
        // release 已按视图退订；这里兜底清掉该玩家残留的空流（断线时不再发包）
        streams.keySet().removeIf(key -> key.player.equals(uuid));
    }

    /** 服务端停止：只清表，不碰 chunk source（可能已关闭），也不发包。 */
    public void clearAll() {
        if ((!views.isEmpty() || !streams.isEmpty()) && Config.debugLogging) {
            LOGGER.info("[camera-view] 服务端停止，清空 {} 个视图 / {} 条实体流",
                    views.size(), streams.size());
        }
        views.clear();
        streams.clear();
        for (IntIterator it = keptDimensions.iterator(); it.hasNext(); ) {
            DimensionManager.keepDimensionLoaded(it.nextInt(), false);
        }
        keptDimensions.clear();
        statEnvelopes = 0L;
        statBytes = 0L;
    }

    /** 维度卸载：释放该维度的视图（尽量补发 forget / remove，区块卸载失败可忽略）。 */
    public void onLevelUnload(WorldServer level) {
        if (level == null) {
            return;
        }
        for (ViewState st : new ArrayList<ViewState>(views.values())) {
            if (st.level == level) {
                release(st.key, "level-unload");
            }
        }
        // release 已退订该维度的视图；维度卸载后残留的流（无视图 / 无订阅）一并清掉
        streams.entrySet().removeIf(entry -> entry.getValue().level == level);
    }

    private void release(ViewKey key, String reason) {
        ViewState st = views.remove(key);
        if (st == null) {
            return;
        }
        releaseStream(st, reason);
        releaseDimensionIfUnused(st.level != null ? st.level.provider.getDimension() : st.dimension);
        if (Config.debugLogging) {
            LOGGER.info("[camera-view] 释放视图 玩家={} 视图={} 原因={} 剩余={}",
                    st.player != null ? st.player.getName() : "?",
                    key.viewId, reason, views.size());
        }
    }

    private void keepDimension(int dimension) {
        if (keptDimensions.add(dimension)) {
            DimensionManager.keepDimensionLoaded(dimension, true);
        }
    }

    private void releaseDimensionIfUnused(int dimension) {
        if (!keptDimensions.contains(dimension)) {
            return;
        }
        for (ViewState other : views.values()) {
            if (other.level != null && other.level.provider.getDimension() == dimension) {
                return;
            }
        }
        keptDimensions.remove(dimension);
        DimensionManager.keepDimensionLoaded(dimension, false);
    }

    /** 释放一条视图的流资源（区块 / 实体 / 虚拟玩家），保留 ViewState 以便换维度复用。 */
    private void releaseStream(ViewState st, String reason) {
        boolean canSend = st.player != null && !st.player.isDead && !st.player.hasDisconnected();
        if (st.level != null) {
            if (canSend && !st.sentChunks.isEmpty()) {
                for (LongIterator it = st.sentChunks.iterator(); it.hasNext(); ) {
                    long packed = it.nextLong();
                    // 同一玩家的另一视图还在同一维度用它：客户端是同一份 WorldClient，不能替对方遗忘
                    if (otherViewHasChunk(st, packed)) {
                        continue;
                    }
                    sendEnvelope(st, new SPacketUnloadChunk(unpackX(packed), unpackZ(packed)));
                }
            }
            unsubscribeView(st, canSend);
            if (st.ticketAdded) {
                removeTicket(st);
            }
        }
        st.sentChunks.clear();
        st.sentEntities.clear();
        st.ticketAdded = false;
        st.section = null;
        st.virtual = null;
        if (Config.debugLogging) {
            LOGGER.info("[camera-view] 释放流 视图={} 原因={}", st.key.viewId, reason);
        }
    }

    /**
     * 退订视图在实体流里的全部实体：实体失去最后一个订阅者时补发一条 remove，
     * 流失去全部订阅者后删除。客户端同一 {@code (玩家, 维度)} 只有一份 {@code WorldClient}，
     * 所以 remove 按流只发一次。
     */
    private void unsubscribeView(ViewState st, boolean canSend) {
        if (st.level == null || st.player == null) {
            return;
        }
        StreamKey key = new StreamKey(st.key.player, st.level.provider.getDimension());
        CameraEntityStream stream = streams.get(key);
        if (stream == null) {
            return;
        }
        List<Integer> removed = stream.releaseAllViews(st.key.viewId);
        if (canSend && !removed.isEmpty()) {
            int[] ids = new int[removed.size()];
            for (int i = 0; i < ids.length; i++) {
                ids[i] = removed.get(i);
            }
            sendEnvelope(st, new SPacketDestroyEntities(ids));
        }
        if (!stream.hasSubscribers()) {
            streams.remove(key);
        }
    }

    // ===== 区块加载中心 =====

    /** 相机中心区块变化时移动加载中心（1.12 通过确保中心区块加载并记录 section）。 */
    private void ensureTicket(ViewState st) {
        if (st.level == null || st.player == null || st.pos == null) {
            return;
        }
        ChunkPos section = new ChunkPos(MathHelper.floor(st.pos.x) >> 4, MathHelper.floor(st.pos.z) >> 4);
        if (st.ticketAdded && section.equals(st.section)) {
            return;
        }
        if (st.ticketAdded) {
            removeTicket(st);
        }
        try {
            st.level.getChunkProvider().provideChunk(section.x, section.z);
            st.ticketAdded = true;
            st.section = section;
            // section 变化后立即刷新区块差集
            st.lastChunkTick = st.level.getMinecraftServer().getTickCounter() - CHUNK_INTERVAL;
        } catch (Exception e) {
            st.ticketAdded = false;
            st.section = null;
            LOGGER.warn("[camera-view] 加载相机中心区块失败（视图 {}，section {}）：该视图区块可能不加载",
                    st.key.viewId, section, e);
        }
    }

    /**
     * 移除相机加载中心。1.12 无原版票据表：仅清本地标记，区块由 {@code keepChunksLoaded} 停止续期后自然卸载。
     */
    private void removeTicket(ViewState st) {
        if (!st.ticketAdded || st.section == null || st.level == null || st.player == null) {
            return;
        }
        st.ticketAdded = false;
        st.section = null;
    }

    private void updateVirtual(ViewState st) {
        if (st.level == null || st.pos == null) {
            return;
        }
        if (st.virtual == null) {
            st.virtual = new CameraAnchorVirtualPlayer(st.level, st.pos.x, st.pos.y, st.pos.z);
        } else {
            st.virtual.setLocationAndAngles(st.pos.x, st.pos.y, st.pos.z, 0.0F, 0.0F);
        }
    }

    /** 1.12 区块续期：触碰已发送区块（清 {@code unloadQueued}），无玩家维度不会在 tick 中把它们卸掉。 */
    private void keepChunksLoaded(ViewState st) {
        if (st.level == null || st.sentChunks.isEmpty()) {
            return;
        }
        ChunkProviderServer cache = st.level.getChunkProvider();
        for (LongIterator it = st.sentChunks.iterator(); it.hasNext(); ) {
            long packed = it.nextLong();
            cache.getLoadedChunk(unpackX(packed), unpackZ(packed));
        }
    }

    // ===== 区块流 =====

    private void sendChunks(ViewState st, long now) {
        st.lastChunkTick = now;
        if (st.level == null || st.pos == null) {
            return;
        }
        int radius = Math.min(st.radius, MAX_CHUNK_RADIUS);
        int centerX = MathHelper.floor(st.pos.x) >> 4;
        int centerZ = MathHelper.floor(st.pos.z) >> 4;
        ChunkProviderServer cache = st.level.getChunkProvider();
        // 先确保半径 +1 的邻区块都存在：1.12.2 的 Chunk#checkLight 依赖邻居已加载才能算光，
        // 单独 provideChunk 时邻居缺失会把光照标成完成但实际全黑（无玩家维度也不会有后续 tick 补算）。
        for (int dx = -radius - 1; dx <= radius + 1; dx++) {
            for (int dz = -radius - 1; dz <= radius + 1; dz++) {
                cache.provideChunk(centerX + dx, centerZ + dz);
            }
        }
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int x = centerX + dx;
                int z = centerZ + dz;
                long packed = ChunkPos.asLong(x, z);
                if (st.sentChunks.contains(packed)) {
                    continue;
                }
                Chunk chunk = cache.getLoadedChunk(x, z);
                if (chunk == null) {
                    chunk = cache.provideChunk(x, z);
                }
                if (chunk == null) {
                    continue;
                }
                // 邻居已齐，重算一次光照（含天空光与高度图）；已发过的区块不再重复。
                chunk.checkLight();
                // 1.12.2 的 Chunk#isPopulated 还要求 chunk.ticked（WorldServer 对无玩家维度不 tick 区块，
                // 永远为 false）；地形是否已生成 / 装饰以 isTerrainPopulated 为准。
                if (!chunk.isTerrainPopulated()) {
                    continue;
                }
                sendEnvelope(st, new SPacketChunkData(chunk, 65535));
                st.sentChunks.add(packed);
            }
        }
        // 离开半径的区块补发 forget，客户端目标视图不保留旧块。
        // 先收集、后删除：不在 fastutil 迭代器遍历中直接改集合。
        if (!st.sentChunks.isEmpty()) {
            LongSet forget = st.forgetScratch;
            forget.clear();
            for (LongIterator it = st.sentChunks.iterator(); it.hasNext(); ) {
                long packed = it.nextLong();
                int x = unpackX(packed);
                int z = unpackZ(packed);
                if (Math.abs(x - centerX) > radius || Math.abs(z - centerZ) > radius) {
                    // 另一视图仍在用同一区块时不发 forget（客户端共享一份 WorldClient）
                    if (!otherViewHasChunk(st, packed)) {
                        sendEnvelope(st, new SPacketUnloadChunk(x, z));
                    }
                    forget.add(packed);
                }
            }
            for (LongIterator it = forget.iterator(); it.hasNext(); ) {
                st.sentChunks.remove(it.nextLong());
            }
        }
    }

    // ===== 实体流 =====

    private void sendEntities(ViewState st, long now) {
        st.lastEntityTick = now;
        if (st.level == null || st.pos == null || st.player == null) {
            return;
        }
        CameraEntityStream stream = stream(st.player, st.level);
        String viewId = st.key.viewId;
        Vec3d center = st.pos;
        AxisAlignedBB box = new AxisAlignedBB(center.x - ENTITY_RANGE, center.y - ENTITY_RANGE, center.z - ENTITY_RANGE,
                center.x + ENTITY_RANGE, center.y + ENTITY_RANGE, center.z + ENTITY_RANGE);
        List<Entity> entities = st.level.getEntitiesWithinAABB(Entity.class, box,
                e -> !e.isDead && e != st.virtual);
        IntSet present = st.presentScratch;
        present.clear();
        for (int i = 0; i < entities.size(); i++) {
            Entity entity = entities.get(i);
            int id = entity.getEntityId();
            present.add(id);
            if (st.sentEntities.contains(id)) {
                continue;
            }
            // 实体所在区块还没发到目标视图：客户端 AddEntity 会落在未加载区块里，等下一轮
            if (!viewHasChunk(st, new ChunkPos(entity.getPosition()))) {
                continue;
            }
            CameraEntityStream.Interest interest = stream.peek(id);
            if (interest != null && interest.paired) {
                // 同一 (玩家, 维度) 的另一视图已配对：客户端共享一份 WorldClient，只登记订阅
                stream.retain(id, viewId);
                st.sentEntities.add(id);
                continue;
            }
            // 只发初始配对；持续同步由实体追踪广播镜像负责
            try {
                sendPairingData(entity, st);
                stream.interest(id, entity).paired = true;
                stream.retain(id, viewId);
                st.sentEntities.add(id);
            } catch (Exception e) {
                LOGGER.warn("[camera-view] 实体配对失败（视图 {}，实体 {}）：该实体本 tick 跳过",
                        viewId, id, e);
            }
        }
        if (!st.sentEntities.isEmpty()) {
            IntSet missing = st.missingScratch;
            missing.clear();
            for (IntIterator it = st.sentEntities.iterator(); it.hasNext(); ) {
                int id = it.nextInt();
                if (!present.contains(id)) {
                    missing.add(id);
                }
            }
            // 先收集、后删除：fastutil 的迭代器不允许在遍历中直接改集合
            List<Integer> removals = null;
            for (IntIterator it = missing.iterator(); it.hasNext(); ) {
                int id = it.nextInt();
                st.sentEntities.remove(id);
                // 最后一个订阅者离开时才发 remove；否则客户端仍需要该实体
                if (stream.release(id, viewId)) {
                    if (removals == null) {
                        removals = new ArrayList<Integer>();
                    }
                    removals.add(id);
                }
            }
            if (removals != null) {
                int[] ids = new int[removals.size()];
                for (int i = 0; i < ids.length; i++) {
                    ids[i] = removals.get(i);
                }
                sendEnvelope(st, new SPacketDestroyEntities(ids));
            }
        }
        logEntityTicking(st, now, entities);
    }

    /**
     * 实体初始配对：按 1.12 原版实体追踪的首次同步口径产出生成包 + 元数据 / 属性 / 装备 / 效果 / 乘客包。
     * 只生成包，不修改实体追踪表与玩家已追踪实体表（与 1.21 的 {@code ServerEntity.sendPairingData} 等价）。
     */
    private void sendPairingData(Entity entity, ViewState st) {
        Packet<?> spawn = createSpawnPacket(entity);
        sendEnvelope(st, spawn);
        EntityDataManager dataManager = entity.getDataManager();
        if (!dataManager.isEmpty()) {
            sendEnvelope(st, new SPacketEntityMetadata(entity.getEntityId(), dataManager, true));
        }
        boolean sendVelocity = entity instanceof EntityLivingBase;
        if (entity instanceof EntityLivingBase) {
            EntityLivingBase living = (EntityLivingBase) entity;
            AttributeMap attributes = (AttributeMap) living.getAttributeMap();
            Collection<IAttributeInstance> watched = attributes.getWatchedAttributes();
            if (!watched.isEmpty()) {
                sendEnvelope(st, new SPacketEntityProperties(entity.getEntityId(), watched));
            }
            if (living.isElytraFlying()) {
                sendVelocity = true;
            }
            for (PotionEffect effect : living.getActivePotionEffects()) {
                sendEnvelope(st, new SPacketEntityEffect(entity.getEntityId(), effect));
            }
            for (EntityEquipmentSlot slot : EntityEquipmentSlot.values()) {
                ItemStack stack = living.getItemStackFromSlot(slot);
                if (!stack.isEmpty()) {
                    sendEnvelope(st, new SPacketEntityEquipment(entity.getEntityId(), slot, stack));
                }
            }
        }
        if (sendVelocity && !(spawn instanceof SPacketSpawnMob)) {
            sendEnvelope(st, new SPacketEntityVelocity(entity.getEntityId(),
                    entity.motionX, entity.motionY, entity.motionZ));
        }
        if (entity instanceof EntityPlayer) {
            EntityPlayer player = (EntityPlayer) entity;
            if (player.isPlayerSleeping()) {
                sendEnvelope(st, new SPacketUseBed(player, new BlockPos(entity)));
            }
        }
        if (!entity.getPassengers().isEmpty()) {
            sendEnvelope(st, new SPacketSetPassengers(entity));
        }
        if (entity.isRiding()) {
            sendEnvelope(st, new SPacketSetPassengers(entity.getRidingEntity()));
        }
    }

    /** 原版首次生成包：先让 Forge 处理模组实体，其余按 1.12 原版实体类型映射。 */
    private static Packet<?> createSpawnPacket(Entity entity) {
        Packet<?> pkt = FMLNetworkHandler.getEntitySpawningPacket(entity);
        if (pkt != null) {
            return pkt;
        }
        if (entity instanceof EntityPlayerMP) {
            return new SPacketSpawnPlayer((EntityPlayer) entity);
        }
        if (entity instanceof IAnimals) {
            return new SPacketSpawnMob((EntityLivingBase) entity);
        }
        if (entity instanceof EntityPainting) {
            return new SPacketSpawnPainting((EntityPainting) entity);
        }
        if (entity instanceof EntityItem) {
            return new SPacketSpawnObject(entity, 2, 1);
        }
        if (entity instanceof EntityMinecart) {
            EntityMinecart minecart = (EntityMinecart) entity;
            return new SPacketSpawnObject(entity, 10, minecart.getType().getId());
        }
        if (entity instanceof EntityBoat) {
            return new SPacketSpawnObject(entity, 1);
        }
        if (entity instanceof EntityXPOrb) {
            return new SPacketSpawnExperienceOrb((EntityXPOrb) entity);
        }
        if (entity instanceof EntityFishHook) {
            Entity angler = ((EntityFishHook) entity).getAngler();
            return new SPacketSpawnObject(entity, 90, angler == null ? entity.getEntityId() : angler.getEntityId());
        }
        if (entity instanceof EntitySpectralArrow) {
            Entity shooter = ((EntityArrow) entity).shootingEntity;
            return new SPacketSpawnObject(entity, 91, 1 + (shooter == null ? entity.getEntityId() : shooter.getEntityId()));
        }
        if (entity instanceof EntityTippedArrow) {
            Entity shooter = ((EntityArrow) entity).shootingEntity;
            return new SPacketSpawnObject(entity, 60, 1 + (shooter == null ? entity.getEntityId() : shooter.getEntityId()));
        }
        if (entity instanceof EntitySnowball) {
            return new SPacketSpawnObject(entity, 61);
        }
        if (entity instanceof EntityLlamaSpit) {
            return new SPacketSpawnObject(entity, 68);
        }
        if (entity instanceof EntityPotion) {
            return new SPacketSpawnObject(entity, 73);
        }
        if (entity instanceof EntityExpBottle) {
            return new SPacketSpawnObject(entity, 75);
        }
        if (entity instanceof EntityEnderPearl) {
            return new SPacketSpawnObject(entity, 65);
        }
        if (entity instanceof EntityEnderEye) {
            return new SPacketSpawnObject(entity, 72);
        }
        if (entity instanceof EntityFireworkRocket) {
            return new SPacketSpawnObject(entity, 76);
        }
        if (entity instanceof EntityFireball) {
            EntityFireball fireball = (EntityFireball) entity;
            SPacketSpawnObject spawn;
            int type = 63;
            if (entity instanceof EntitySmallFireball) {
                type = 64;
            } else if (entity instanceof EntityDragonFireball) {
                type = 93;
            } else if (entity instanceof EntityWitherSkull) {
                type = 66;
            }
            if (fireball.shootingEntity != null) {
                spawn = new SPacketSpawnObject(entity, type, fireball.shootingEntity.getEntityId());
            } else {
                spawn = new SPacketSpawnObject(entity, type, 0);
            }
            spawn.setSpeedX((int) (fireball.accelerationX * 8000.0));
            spawn.setSpeedY((int) (fireball.accelerationY * 8000.0));
            spawn.setSpeedZ((int) (fireball.accelerationZ * 8000.0));
            return spawn;
        }
        if (entity instanceof EntityShulkerBullet) {
            SPacketSpawnObject spawn = new SPacketSpawnObject(entity, 67, 0);
            spawn.setSpeedX((int) (entity.motionX * 8000.0));
            spawn.setSpeedY((int) (entity.motionY * 8000.0));
            spawn.setSpeedZ((int) (entity.motionZ * 8000.0));
            return spawn;
        }
        if (entity instanceof EntityEgg) {
            return new SPacketSpawnObject(entity, 62);
        }
        if (entity instanceof EntityEvokerFangs) {
            return new SPacketSpawnObject(entity, 79);
        }
        if (entity instanceof EntityTNTPrimed) {
            return new SPacketSpawnObject(entity, 50);
        }
        if (entity instanceof EntityEnderCrystal) {
            return new SPacketSpawnObject(entity, 51);
        }
        if (entity instanceof EntityFallingBlock) {
            EntityFallingBlock falling = (EntityFallingBlock) entity;
            return new SPacketSpawnObject(entity, 70, Block.getStateId(falling.getBlock()));
        }
        if (entity instanceof EntityArmorStand) {
            return new SPacketSpawnObject(entity, 78);
        }
        if (entity instanceof EntityItemFrame) {
            EntityItemFrame frame = (EntityItemFrame) entity;
            return new SPacketSpawnObject(entity, 71, frame.facingDirection.getHorizontalIndex(),
                    frame.getHangingPosition());
        }
        if (entity instanceof EntityLeashKnot) {
            EntityLeashKnot knot = (EntityLeashKnot) entity;
            return new SPacketSpawnObject(entity, 77, 0, knot.getHangingPosition());
        }
        if (entity instanceof EntityAreaEffectCloud) {
            return new SPacketSpawnObject(entity, 3);
        }
        throw new IllegalArgumentException("Don't know how to add " + entity.getClass() + "!");
    }

    /**
     * 实体活性诊断：每 20 tick 打一行范围内实体的 tick 状态（{@link Config#debugLogging} 关闭时整段跳过）。
     *
     * <p>只读实体字段，不改配对 / 订阅 / 同步；采样最多 8 个，数值保留 2 位小数，无实体时也打
     * {@code count=0}，用于区分「服务端没 tick」「包没镜像」「客户端没 tick」。
     */
    private void logEntityTicking(ViewState st, long now, List<Entity> entities) {
        if (!Config.debugLogging || now - st.lastEntityLogTick < 20) {
            return;
        }
        st.lastEntityLogTick = now;
        StringBuilder line = new StringBuilder(320);
        line.append("[camera-view] entity view=").append(st.key.viewId)
                .append(" dim=").append(st.dimension)
                .append(" count=").append(entities.size());
        int samples = Math.min(entities.size(), 8);
        for (int i = 0; i < samples; i++) {
            Entity entity = entities.get(i);
            // noActionTime / isNoAi 只在生物上：非生物实体记 noAction=-1 / noAi=false
            EntityLiving living = entity instanceof EntityLiving ? (EntityLiving) entity : null;
            line.append(" sample=[id=").append(entity.getEntityId())
                    .append(" type=").append(EntityList.getKey(entity))
                    .append(" tick=").append(entity.ticksExisted)
                    .append(" pos=(");
            appendFixed2(line, entity.posX).append(',');
            appendFixed2(line, entity.posY).append(',');
            appendFixed2(line, entity.posZ).append(") delta=(");
            appendFixed2(line, entity.motionX).append(',');
            appendFixed2(line, entity.motionY).append(',');
            appendFixed2(line, entity.motionZ)
                    .append(") noAction=").append(living != null ? living.getIdleTime() : -1)
                    .append(" noAi=").append(living != null && living.isAIDisabled())
                    .append(" ticking=").append(st.level.isBlockLoaded(entity.getPosition(), true))
                    .append(']');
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

    /** 目标视图是否已收到实体所在区块（本视图或同玩家同维度的其他视图发过）。 */
    private boolean viewHasChunk(ViewState st, ChunkPos chunkPos) {
        long packed = ChunkPos.asLong(chunkPos.x, chunkPos.z);
        return st.sentChunks.contains(packed) || otherViewHasChunk(st, packed);
    }

    /** 惰性建 / 取 {@code (玩家, 维度)} 的实体流。 */
    private CameraEntityStream stream(EntityPlayerMP player, WorldServer level) {
        int dimension = level.provider.getDimension();
        StreamKey key = new StreamKey(player.getUniqueID(), dimension);
        CameraEntityStream stream = streams.get(key);
        if (stream == null) {
            stream = new CameraEntityStream(player.getUniqueID(), level, dimension);
            streams.put(key, stream);
        }
        return stream;
    }

    // ===== 实体包镜像 =====

    /**
     * 把原版实体追踪广播产出的实体包镜像给相机视图。
     *
     * <p>只发给已经配对（{@code Interest.paired}）且仍有订阅者的流；流身份是
     * {@code (玩家 UUID, 目标维度)}，所以同一份客户端 {@code WorldClient} 每包只发一次，不按 lane 重复。
     * 单个流的异常只丢该流本包，不影响原版广播，也不影响其他玩家。
     *
     * @param entity 原版追踪的实体
     * @param packet 原版刚广播给玩家的包
     */
    public void mirrorTrackedEntityPacket(Entity entity, Packet<?> packet) {
        if (entity == null || packet == null || streams.isEmpty()) {
            return;
        }
        if (!(entity.world instanceof WorldServer)) {
            return;
        }
        WorldServer level = (WorldServer) entity.world;
        int id = entity.getEntityId();
        // 遍历期间不修改 streams（只读订阅表 / 发消息），无需快照拷贝
        for (CameraEntityStream stream : streams.values()) {
            try {
                if (stream.level != level || !stream.hasSubscribers()) {
                    continue;
                }
                CameraEntityStream.Interest interest = stream.peek(id);
                if (interest == null || !interest.paired) {
                    continue;
                }
                ViewState st = activeSubscriberView(stream);
                if (st == null) {
                    continue;
                }
                sendEnvelope(st.player, st.key.viewId, st.dimension, packet);
            } catch (Exception e) {
                ErrorLog.logRateLimited("CameraView", "mirror:" + stream.dimension, 30_000L,
                        "实体包镜像失败（维度 " + stream.dimension + "，实体 " + id + "，包 "
                                + packet.getClass().getSimpleName() + "）：本包丢弃，原版跟踪继续", e);
            }
        }
    }

    /**
     * 原版实体被移除 / 卸载：给订阅者补一条 remove，清掉流里的实体记录与各订阅视图的
     * {@code sentEntities}。原版随后仍会对真实玩家发 remove。
     */
    public void onTrackedEntityRemoved(Entity entity) {
        if (entity == null || streams.isEmpty()) {
            return;
        }
        if (!(entity.world instanceof WorldServer)) {
            return;
        }
        WorldServer level = (WorldServer) entity.world;
        int id = entity.getEntityId();
        List<StreamKey> prune = null;
        // 遍历期间只改订阅记录（不同 map），流本身在循环后统一删除
        for (Map.Entry<StreamKey, CameraEntityStream> entry : streams.entrySet()) {
            CameraEntityStream stream = entry.getValue();
            try {
                if (stream.level != level) {
                    continue;
                }
                if (stream.peek(id) == null) {
                    continue;
                }
                // 先取出发包目标并清理各视图的 sentEntities，再删兴趣（删完订阅表可能被清空）
                ViewState target = stream.hasSubscribers() ? activeSubscriberView(stream) : null;
                for (ViewKey key : stream.subscribers.values()) {
                    ViewState st = views.get(key);
                    if (st != null) {
                        st.sentEntities.remove(id);
                    }
                }
                stream.forget(id);
                if (target != null) {
                    // 同一 (玩家, 维度) 只有一份 WorldClient：remove 按流发一次即可
                    sendEnvelope(target.player, target.key.viewId, target.dimension,
                            new SPacketDestroyEntities(id));
                }
            } catch (Exception e) {
                ErrorLog.logRateLimited("CameraView", "removed:" + stream.dimension, 30_000L,
                        "实体移除镜像失败（维度 " + stream.dimension + "，实体 " + id
                                + "）：跳过该流，原版跟踪继续", e);
            }
            if (!stream.hasSubscribers() && stream.isEmpty()) {
                if (prune == null) {
                    prune = new ArrayList<StreamKey>();
                }
                prune.add(entry.getKey());
            }
        }
        if (prune != null) {
            for (StreamKey key : prune) {
                streams.remove(key);
            }
        }
    }

    /** 取该流任一仍在目标维度的订阅视图（用于信封的视图标签与玩家连接）。 */
    private ViewState activeSubscriberView(CameraEntityStream stream) {
        for (ViewKey key : stream.subscribers.values()) {
            ViewState st = views.get(key);
            if (st != null && st.level == stream.level && st.player != null) {
                return st;
            }
        }
        return null;
    }

    // ===== 同玩家多视图去重（客户端同一维度共享一份 WorldClient）=====

    /** 同一玩家在目标维度的另一视图是否也发送过该区块（是则不能替对方遗忘）。 */
    private boolean otherViewHasChunk(ViewState st, long packed) {
        for (ViewState other : views.values()) {
            if (other != st && other.level == st.level
                    && other.key.player.equals(st.key.player)
                    && other.sentChunks.contains(packed)) {
                return true;
            }
        }
        return false;
    }

    // ===== 发包 =====

    /** 把一条原版 PLAY 客户端包编码进带维度标签的信封包（视图入口，取视图的玩家与维度标签）。 */
    private void sendEnvelope(ViewState st, Packet<?> packet) {
        if (st == null || st.player == null) {
            return;
        }
        sendEnvelope(st.player, st.key.viewId, st.dimension, packet);
    }

    /** 同 {@link #sendEnvelope(ViewState, Packet)}，但由调用方给定玩家 / 视图标签 / 目标维度（实体流共用）。 */
    private void sendEnvelope(EntityPlayerMP player, String viewId, int dimension, Packet<?> packet) {
        if (player == null || player.isDead || player.hasDisconnected()) {
            return;
        }
        // H6-5 计量：每次进入都计一个信封；未编码（无 id / 编码异常）时字节按 0 计。
        // 只做自增，不改变发送目标、包内容或丢弃判定。
        statEnvelopes++;
        if (packet == null) {
            LOGGER.warn("[camera-view] 原版包为空（视图 {}）：丢弃", viewId);
            return;
        }
        Integer id;
        try {
            id = EnumConnectionState.PLAY.getPacketId(EnumPacketDirection.CLIENTBOUND, packet);
        } catch (Exception e) {
            id = null;
        }
        if (id == null) {
            LOGGER.warn("[camera-view] 原版包未注册（视图 {}，包 {}）：丢弃",
                    viewId, packet.getClass().getName());
            return;
        }
        PacketBuffer buf = new PacketBuffer(Unpooled.buffer());
        try {
            packet.writePacketData(buf);
            byte[] payload = new byte[buf.readableBytes()];
            buf.readBytes(payload);
            if (payload.length > MAX_ENVELOPE_PAYLOAD) {
                // 原版 CustomPayload 上限 1 MiB：超长区块包只能丢弃（客户端该区块留空，其余流继续）
                ErrorLog.logRateLimited("CameraView", "oversize:" + viewId, 30_000L,
                        "跨维度视图包超过自定义通道上限（视图 " + viewId
                                + "，包 " + packet.getClass().getSimpleName() + "，" + payload.length
                                + " 字节）：该包已丢弃，客户端对应区块 / 实体可能缺失");
                return;
            }
            NetworkHandler.sendToPlayer(player,
                    new S2CCameraViewPacket(viewId, dimension, id.intValue(), payload));
            statBytes += payload.length;
        } catch (Exception e) {
            // 单个坏包（超长区块 / 编码异常）只丢本包，不影响同一 tick 的其它视图
            LOGGER.warn("[camera-view] 原版包编码失败（视图 {}，包 {}）：本包丢弃",
                    viewId, packet.getClass().getName(), e);
        } finally {
            buf.release();
        }
    }

    // ===== 刷怪 / 消失查询（平台钩子用）=====

    /** 某区块附近是否存在相机视图（区块中心到相机 x/z 的 2D 距离 < 128 格，同原版刷怪门）。 */
    public boolean isAnyViewNear(WorldServer level, ChunkPos chunkPos) {
        for (ViewState st : views.values()) {
            if (st.level != level || st.pos == null) {
                continue;
            }
            double dx = (chunkPos.x << 4) + 8 - st.pos.x;
            double dz = (chunkPos.z << 4) + 8 - st.pos.z;
            if (dx * dx + dz * dz < SPAWN_GATE_SQ) {
                return true;
            }
        }
        return false;
    }

    /**
     * 刷怪局部上限记账用的真实玩家：取 128 格内最近的视图属主。
     * 返回真实 {@link EntityPlayerMP}（不是虚拟玩家）。
     */
    public EntityPlayerMP playerForSpawn(WorldServer level, ChunkPos chunkPos) {
        EntityPlayerMP best = null;
        double bestSq = SPAWN_GATE_SQ;
        for (ViewState st : views.values()) {
            if (st.level != level || st.pos == null || st.player == null) {
                continue;
            }
            double dx = (chunkPos.x << 4) + 8 - st.pos.x;
            double dz = (chunkPos.z << 4) + 8 - st.pos.z;
            double d2 = dx * dx + dz * dz;
            if (d2 < bestSq) {
                bestSq = d2;
                best = st.player;
            }
        }
        return best;
    }

    /**
     * 给刷怪 / 消失判定返回最近的视图虚拟玩家。
     * 128 格水平资格过滤与原版刷怪门一致，3D 距离取最近；没有视图返回 {@code null}。
     */
    public CameraAnchorVirtualPlayer getVirtualPlayer(WorldServer level, BlockPos pos) {
        CameraAnchorVirtualPlayer best = null;
        double bestSq = Double.MAX_VALUE;
        for (ViewState st : views.values()) {
            if (st.level != level || st.virtual == null || st.pos == null) {
                continue;
            }
            double dx = pos.getX() - st.pos.x;
            double dz = pos.getZ() - st.pos.z;
            if (dx * dx + dz * dz >= SPAWN_GATE_SQ) {
                continue;
            }
            double d2 = st.virtual.getDistanceSq(pos.getX(), pos.getY(), pos.getZ());
            if (d2 < bestSq) {
                bestSq = d2;
                best = st.virtual;
            }
        }
        return best;
    }

    // ===== 维度元数据 =====

    /** 玩家加入时下发维度 id → 维度类型表（客户端建目标 {@code WorldClient} 用）。 */
    public void sendDimensionInfo(EntityPlayerMP player) {
        S2CDimensionInfoPacket.send(player, player != null ? player.getServer() : null);
    }

    // ===== 维度 / 区块辅助 =====

    /**
     * 把客户端上报的整数维度 id 解析为 {@link WorldServer}；未注册返回 {@code null}。
     *
     * <p>1.12.2 只在玩家首次传送时创建下界 / 末地，{@code server.worlds} 数组里一开始没有它们；
     * {@code server.getWorld(dim)} 会经 {@code DimensionManager.initDimension} 按需加载（与传送同路径），
     * 否则单人游戏的跨维度视图永远拿不到目标世界、服务端会忽略视图请求。</p>
     */
    private static WorldServer resolveLevel(MinecraftServer server, int dimension) {
        if (server == null || !DimensionManager.isDimensionRegistered(dimension)) {
            return null;
        }
        try {
            return server.getWorld(dimension);
        } catch (RuntimeException e) {
            ErrorLog.logRateLimited("CameraView", "resolve-level:" + dimension, 5000L,
                    "跨维度视图目标世界加载失败（维度 " + dimension + "）：该视图本包忽略", e);
            return null;
        }
    }

    private static boolean isLoadedLevel(MinecraftServer server, WorldServer level) {
        return level != null
                && DimensionManager.getWorld(level.provider.getDimension(), false) == level;
    }

    private static int unpackX(long packed) {
        return (int) packed;
    }

    private static int unpackZ(long packed) {
        return (int) (packed >> 32);
    }

    // ===== 内部类型 =====

    /** 视图身份：玩家 + 客户端视图 id（{@code captureId@维度}）。 */
    public static final class ViewKey {
        public final UUID player;
        public final String viewId;

        public ViewKey(UUID player, String viewId) {
            this.player = player;
            this.viewId = viewId;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof ViewKey)) {
                return false;
            }
            ViewKey other = (ViewKey) obj;
            return player.equals(other.player) && viewId.equals(other.viewId);
        }

        @Override
        public int hashCode() {
            return 31 * player.hashCode() + viewId.hashCode();
        }

        public UUID player() {
            return player;
        }

        public String viewId() {
            return viewId;
        }
    }

    /** 实体流身份：玩家 + 目标维度 id（同一玩家同一目标维度共享一份客户端 {@code WorldClient}）。 */
    public static final class StreamKey {
        public final UUID player;
        public final int dimension;

        public StreamKey(UUID player, int dimension) {
            this.player = player;
            this.dimension = dimension;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof StreamKey)) {
                return false;
            }
            StreamKey other = (StreamKey) obj;
            return dimension == other.dimension && player.equals(other.player);
        }

        @Override
        public int hashCode() {
            return 31 * player.hashCode() + dimension;
        }

        public UUID player() {
            return player;
        }

        public int dimension() {
            return dimension;
        }
    }

    private static final class ViewState {
        final ViewKey key;
        EntityPlayerMP player;
        WorldServer level;
        int dimension;
        Vec3d pos;
        int radius = 8;
        long lastReportTick;
        ChunkPos section;
        boolean ticketAdded;
        final LongSet sentChunks = new LongOpenHashSet();
        /** 区块差集复用的待遗忘集合（先收集后删除，避免遍历中改集合）。 */
        final LongSet forgetScratch = new LongOpenHashSet();
        final IntSet sentEntities = new IntOpenHashSet();
        /** 实体刷新复用的存在集合（避免每 10 tick 分配）。 */
        final IntSet presentScratch = new IntOpenHashSet();
        /** 实体刷新复用的待删除集合（先收集后删除，避免遍历中改集合）。 */
        final IntSet missingScratch = new IntOpenHashSet();
        CameraAnchorVirtualPlayer virtual;
        long lastChunkTick;
        long lastEntityTick;
        /** 实体活性诊断上次输出的服务端 tick（仅日志节流，不参与同步）。 */
        long lastEntityLogTick;

        ViewState(ViewKey key, EntityPlayerMP player) {
            this.key = key;
            this.player = player;
        }
    }
}
