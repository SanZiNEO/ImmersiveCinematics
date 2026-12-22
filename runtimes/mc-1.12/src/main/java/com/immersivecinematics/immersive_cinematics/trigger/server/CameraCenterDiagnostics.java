package com.immersivecinematics.immersive_cinematics.trigger.server;

import com.immersivecinematics.immersive_cinematics.Config;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.EntityLiving;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.WorldServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 相机中心服务端诊断（C6）：把「配对 / 刷怪门 / 刷怪尝试 / 实际生成」按玩家会话分桶，
 * 每 {@value #PRINT_INTERVAL_TICKS} tick 输出一行可 grep 的 ASCII 汇总，供与客户端 {@code [camera-client]}
 * 行按 {@code gameTime} + 相机坐标对账。
 *
 * <p>只读诊断：不改变任何原版 / 模组行为，不写状态、不发包。所有计数只在 {@link Config#debugLogging}
 * 且存在会话时累加；{@code release} / {@code timeout} 属稀有事件，始终 INFO。
 *
 * <p>归因口径（读数前先看这两条）：
 * <ul>
 *   <li>配对计数只统计「会话开始之后」的配对增删，因此 {@code pairSeen} 是会话内配对集合大小，
 *       不是玩家当前全部已配对实体数：会话开始前已配对、且仍在相机范围内的实体会漏计。</li>
 *   <li>刷怪门 / 刷怪尝试 / 实际生成按「最近的相机锚点」归因（128 格 2D，与原版刷怪门同口径）。</li>
 * </ul>
 */
public final class CameraCenterDiagnostics {

    /** 打印周期（tick）：与客户端探针的 debug 周期一致，便于按 gameTime 对齐两侧日志。 */
    public static final int PRINT_INTERVAL_TICKS = 20;

    /** 每个周期最多输出的明细行数（汇总行不受限）。 */
    private static final int GATE_DETAIL_LIMIT = 3;
    private static final int SPAWN_DETAIL_LIMIT = 5;

    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/CameraCenter");

    private static final Map<UUID, Session> SESSIONS = new HashMap<UUID, Session>();

    private CameraCenterDiagnostics() {}

    // ===== 生命周期 =====

    /** 新播放会话开始（在该次中心刷新之前调用）：重置计数与配对集合，首次批量配对也能计入。 */
    public static void onStart(EntityPlayerMP player, String scriptId, long sessionId) {
        if (!Config.debugLogging) return;
        Session s = new Session(player.getUniqueID());
        s.scriptId = scriptId;
        s.sessionId = sessionId;
        SESSIONS.put(player.getUniqueID(), s);
    }

    /** 服务端停止 / 换档：丢弃全部会话，避免静态状态跨存档继承。 */
    public static void clearAll() {
        SESSIONS.clear();
    }

    /** 每 tick 的防御性清理：release 漏掉的离线玩家会话不会永久留存。 */
    public static void onServerTick(MinecraftServer server) {
        if (!Config.debugLogging || SESSIONS.isEmpty()) return;
        if (server.getTickCounter() % PRINT_INTERVAL_TICKS != 0) return;
        SESSIONS.keySet().removeIf(uuid -> server.getPlayerList().getPlayerByUUID(uuid) == null);
    }

    // ===== 汇总行 =====

    /**
     * 每个打印周期输出一次 {@code state} 行（每玩家），随后输出该会话的 {@code spawn} 汇总行。
     * 调用方每 tick 调一次即可；非打印周期在格式化前返回，不产生字符串分配。
     */
    public static void onState(MinecraftServer server, EntityPlayerMP player, int moves, long lastMoveAge) {
        if (!Config.debugLogging) return;
        if (server.getTickCounter() % PRINT_INTERVAL_TICKS != 0) return;

        Session s = SESSIONS.get(player.getUniqueID());
        String scriptId = s != null ? s.scriptId : "";
        long sessionId = s != null ? s.sessionId : 0L;

        Vec3d center = CameraVirtualCenterState.cameraCenterFor(player);
        boolean cameraMode = center != null;
        Vec3d cam = cameraMode ? center : player.getPositionVector();
        double anchorY = CameraAnchorManager.INSTANCE.anchorY(player.getUniqueID());

        LOGGER.info("[camera-center] state tick={} gameTime={} player={} level={} cam=({}) section=[{},{}] "
                        + "camMode={} anchorY={} script={} gen={} moves={} lastMoveAge={}",
                server.getTickCounter(), gameTime(server), player.getUniqueID(),
                dimensionId(player.world.provider.getDimension()), fmtVec(cam),
                chunkCoord(cam.x), chunkCoord(cam.z), cameraMode, fmt3(anchorY),
                scriptId, sessionId, moves, lastMoveAge);

        if (s != null) {
            logSpawn(server, s);
        }
    }

    private static void logSpawn(MinecraftServer server, Session s) {
        LOGGER.info("[camera-center] spawn tick={} gameTime={} player={} gateHit={} gateChunks={} attempts={} "
                        + "spawned={} pairs=+{}/-{} pairSeen={}",
                server.getTickCounter(), gameTime(server), s.player,
                s.gateHit, s.gateChunks.size(), s.attempts, s.spawned,
                s.pairAdd, s.pairRemove, s.paired.size());
        s.gateHit = 0;
        s.gateChunks.clear();
        s.attempts = 0;
        s.spawned = 0;
        s.pairAdd = 0;
        s.pairRemove = 0;
        s.gateDetail = 0;
        s.spawnDetail = 0;
    }

    // ===== 事件行 / 计数 =====

    /** 虚拟中心真正应用到区块移动刷新（reason = level | flip | section | threshold）。 */
    public static void onMove(EntityPlayerMP player, String reason, int moves, Vec3d center) {
        if (!Config.debugLogging) return;
        LOGGER.info("[camera-center] move player={} reason={} moves={} cam=({}) section=[{},{}]",
                player.getUniqueID(), reason, moves, fmtVec(center),
                chunkCoord(center.x), chunkCoord(center.z));
    }

    /** 超时兜底（始终 INFO；客户端崩溃 / 断线 / END 丢失时定位用）。 */
    public static void onTimeout(UUID uuid, String scriptId, long sessionId, long age, long limit) {
        LOGGER.info("[camera-center] timeout player={} age={} limit={} script={} gen={}",
                uuid, age, limit, scriptId, sessionId);
    }

    /**
     * 释放（始终 INFO）。{@code hadState == false} 时只有 debug 才输出，避免重复 END / 断线二次释放刷屏。
     * 无论是否输出都丢弃该玩家的诊断会话。
     */
    public static void onRelease(UUID uuid, String scriptId, long sessionId, String reason,
                                 int remaining, boolean hadState) {
        SESSIONS.remove(uuid);
        if (!hadState && !Config.debugLogging) return;
        LOGGER.info("[camera-center] release player={} script={} gen={} reason={} remaining={}",
                uuid, scriptId, sessionId, reason, remaining);
    }

    /** 刷怪门命中（原版刷怪距离门被相机锚点放行）。 */
    public static void onSpawnGateHit(WorldServer level, ChunkPos chunkPos) {
        if (!Config.debugLogging || SESSIONS.isEmpty()) return;
        UUID owner = CameraAnchorManager.INSTANCE.ownerNear(level, chunkPos);
        if (owner == null) return;
        Session s = SESSIONS.get(owner);
        if (s == null) return;
        s.gateHit++;
        s.gateChunks.add(ChunkPos.asLong(chunkPos.x, chunkPos.z));
        if (s.gateDetail >= GATE_DETAIL_LIMIT) return;
        Vec3d center = CameraAnchorManager.INSTANCE.anchorCenter(owner);
        if (center == null) return;
        s.gateDetail++;
        double dx = (chunkPos.x << 4) + 8 - center.x;
        double dz = (chunkPos.z << 4) + 8 - center.z;
        LOGGER.info("[camera-center] spawn gate chunk=[{},{}] hit=true src=camera d2cam={}",
                chunkPos.x, chunkPos.z, fmt3(dx * dx + dz * dz));
    }

    /** 相机影响范围内的一次刷怪尝试。 */
    public static void onSpawnAttempt(WorldServer level, ChunkPos chunkPos) {
        if (!Config.debugLogging || SESSIONS.isEmpty()) return;
        UUID owner = CameraAnchorManager.INSTANCE.ownerNear(level, chunkPos);
        if (owner == null) return;
        Session s = SESSIONS.get(owner);
        if (s != null) {
            s.attempts++;
        }
    }

    /** 实际生成（生成成功后回调）。 */
    public static void onSpawned(EntityLiving mob) {
        if (!Config.debugLogging || SESSIONS.isEmpty()) return;
        if (!(mob.world instanceof WorldServer)) return;
        WorldServer level = (WorldServer) mob.world;
        ChunkPos chunkPos = new ChunkPos(mob.getPosition());
        UUID owner = CameraAnchorManager.INSTANCE.ownerNear(level, chunkPos);
        if (owner == null) return;
        Session s = SESSIONS.get(owner);
        if (s == null) return;
        s.spawned++;
        if (s.spawnDetail >= SPAWN_DETAIL_LIMIT) return;
        s.spawnDetail++;
        Vec3d center = CameraAnchorManager.INSTANCE.anchorCenter(owner);
        EntityPlayerMP player = level.getMinecraftServer().getPlayerList().getPlayerByUUID(owner);
        double d2cam = center != null ? mob.getDistanceSq(center.x, center.y, center.z) : Double.NaN;
        double d2player = player != null ? mob.getDistanceSq(player) : Double.NaN;
        ResourceLocation typeKey = EntityList.getKey(mob);
        LOGGER.info("[camera-center] spawned type={} pos=({},{},{}) d2cam={} d2player={}",
                typeKey != null ? typeKey : "",
                fmt1(mob.posX), fmt1(mob.posY), fmt1(mob.posZ), fmt3(d2cam), fmt3(d2player));
    }

    /** 实体配对增删，只计入当前存在会话的玩家。 */
    public static void onPair(Entity entity, EntityPlayerMP player, boolean added) {
        if (!Config.debugLogging || SESSIONS.isEmpty()) return;
        Session s = SESSIONS.get(player.getUniqueID());
        if (s == null) return;
        int id = entity.getEntityId();
        if (added) {
            if (s.paired.add(id)) {
                s.pairAdd++;
            }
        } else if (s.paired.remove(id)) {
            s.pairRemove++;
        }
    }

    // ===== 格式化 =====

    private static long gameTime(MinecraftServer server) {
        WorldServer overworld = server.worlds.length > 0 ? server.worlds[0] : null;
        return overworld != null ? overworld.getTotalWorldTime() : 0L;
    }

    private static int chunkCoord(double coord) {
        return MathHelper.floor(coord) >> 4;
    }

    /** 1.12 数字维度 → 与原版日志一致的维度名（0 / -1 / 1 对应原版三维，其余 dim:<id>）。 */
    private static String dimensionId(int dimension) {
        if (dimension == 0) return "minecraft:overworld";
        if (dimension == -1) return "minecraft:the_nether";
        if (dimension == 1) return "minecraft:the_end";
        return "dim:" + dimension;
    }

    private static String fmtVec(Vec3d v) {
        return String.format(Locale.ROOT, "%.3f,%.3f,%.3f", v.x, v.y, v.z);
    }

    private static String fmt3(double value) {
        return String.format(Locale.ROOT, "%.3f", value);
    }

    private static String fmt1(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }

    /** 单玩家诊断会话；{@code paired} 跨周期保留，其余计数每个打印周期清零。 */
    private static final class Session {
        final UUID player;
        String scriptId = "";
        long sessionId;
        final IntOpenHashSet paired = new IntOpenHashSet();
        final LongOpenHashSet gateChunks = new LongOpenHashSet();
        int gateHit;
        int attempts;
        int spawned;
        int pairAdd;
        int pairRemove;
        int gateDetail;
        int spawnDetail;

        Session(UUID player) {
            this.player = player;
        }
    }
}
