package com.immersivecinematics.immersive_cinematics.trigger.server;

import com.immersivecinematics.immersive_cinematics.Config;
import com.immersivecinematics.immersive_cinematics.script.CinematicScript;
import com.immersivecinematics.immersive_cinematics.script.ScriptManager;
import com.immersivecinematics.immersive_cinematics.script.TimelineTrack;
import com.immersivecinematics.immersive_cinematics.trigger.network.C2SCameraCenterRequestPacket;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.WorldServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 相机中心同步（服务端）— 虚拟相机中心方案：调原版 {@code PlayerChunkMap.updateMovingPlayer} 前，由
 * 区块移动钩子把玩家的位置视图临时换成相机眼位（位置 / 方块位置 / 区块坐标），让区块加载与
 * 发送 / 遗忘自动围绕相机中心运转；清除虚拟中心后再刷新即交还原版玩家差集。
 * 不自建差集、不手动发包。
 *
 * <p>1.12.2 适配：原版中心入口为 {@code WorldServer.getPlayerChunkMap().updateMovingPlayer(player)}，
 * 玩家位置视图由平台侧字节码钩子按 {@link CameraVirtualCenterState} 临时替换。
 *
 * <p>状态以客户端生成的 {@code sessionId} 定代：START 替换会话，位置包只接受当前会话，END 只释放匹配会话，
 * 旧播放的迟到包不会误杀新播放。所有入口都在主线程。
 */
public final class CameraCenterManager {

    public static final CameraCenterManager INSTANCE = new CameraCenterManager();
    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/CameraCenter");

    private final Map<UUID, PlayerState> states = new HashMap<UUID, PlayerState>();

    private CameraCenterManager() {}

    /**
     * 客户端相机中心请求。加载半径与发送范围全交原版，本方法只写入中心与锚点。
     */
    public void handleRequest(EntityPlayerMP player, int mode, String scriptId, long sessionId,
                              double x, double y, double z, boolean cameraMode) {
        UUID uuid = player.getUniqueID();
        if (Config.debugLogging) {
            LOGGER.info("[camera center req] 玩家={} mode={} script={} session={} 中心=({},{},{}) 玩家块=({},{}) cameraMode={}",
                    player.getName(), mode, scriptId, sessionId, x, y, z,
                    player.getPosition().getX() >> 4, player.getPosition().getZ() >> 4, cameraMode);
        }
        if (mode == C2SCameraCenterRequestPacket.MODE_END) {
            PlayerState st = states.get(uuid);
            if (st != null && st.sessionId == sessionId) {
                release(uuid, player, "stop");
            } else if (st != null && Config.debugLogging) {
                LOGGER.info("[camera center] 忽略过期 END 玩家={} session={} current={}",
                        player.getName(), sessionId, st.sessionId);
            }
            return;
        }
        if (mode != C2SCameraCenterRequestPacket.MODE_START) return;

        CinematicScript script = ScriptManager.INSTANCE.getScript(scriptId);
        if (script != null && !hasCameraTrack(script)) {
            return;
        }

        PlayerState st = states.computeIfAbsent(uuid, k -> new PlayerState());
        st.player = player;
        st.scriptId = scriptId;
        st.sessionId = sessionId;
        // 新播放开始：旧中心作废，首报必须让原版做一次 old/new 差集
        st.lastAppliedCenter = null;
        st.lastReportTick = tickCount(player);
        // 诊断会话必须先于首次区块刷新建立：刷新会把相机区实体批量配对，那些配对才是
        // pairSeen 的主要来源；会话内的 paired 按实体 id 去重，旧位置的取消配对因 id 不在集合中
        // 天然被忽略，不会反向污染计数（因此无需像「刷新之后再建会话」那样丢掉首次批量配对）。
        CameraCenterDiagnostics.onStart(player, scriptId, sessionId);
        applyVirtualCamera(player, st, x, y, z, cameraMode);
    }

    /** 只有非空 CAMERA 轨道才允许同步中心；纯 OVERLAY/EVENT 脚本由服务端兜底拒绝 */
    private static boolean hasCameraTrack(CinematicScript script) {
        if (script == null || script.getTimeline() == null) return false;
        Optional<TimelineTrack> track = script.getTimeline().getCameraTrack();
        return track.isPresent() && !track.get().getClips().isEmpty();
    }

    /**
     * 相机中心位置上报：更新虚拟相机中心，交给原版区块移动刷新做差集。
     * 只接受当前会话；会话不匹配（旧播放的迟到包）直接丢弃。
     */
    public void handlePosition(EntityPlayerMP player, long sessionId, double x, double y, double z, boolean cameraMode) {
        PlayerState st = states.get(player.getUniqueID());
        if (st == null || st.sessionId != sessionId) return;
        st.lastReportTick = tickCount(player);
        if (Config.debugLogging) {
            LOGGER.info("[camera center pos] 玩家={} session={} 中心=({},{},{}) cameraMode={}",
                    player.getName(), sessionId, x, y, z, cameraMode);
        }
        applyVirtualCamera(player, st, x, y, z, cameraMode);
    }

    /** 玩家断线清理（强制释放：连接已断，不再等 END） */
    public void onDisconnect(UUID uuid, EntityPlayerMP player) {
        release(uuid, player, "disconnect");
    }

    /** 客户端上报脚本结束 → 只在脚本匹配时释放，避免旧脚本的结束包杀掉新播放的中心 */
    public void onScriptFinished(EntityPlayerMP player, String scriptId) {
        PlayerState st = states.get(player.getUniqueID());
        if (st == null) return;
        if (!scriptId.isEmpty() && !scriptId.equals(st.scriptId)) {
            if (Config.debugLogging) {
                LOGGER.info("[camera center] 忽略脚本结束 玩家={} script={} current={}",
                        player.getName(), scriptId, st.scriptId);
            }
            return;
        }
        release(player.getUniqueID(), player, "stop");
    }

    /** 包处理异常兜底：强制释放半更新的虚拟相机中心 / 锚点 / 玩家状态，避免坏状态留在服务端。 */
    public void releaseOnFailure(EntityPlayerMP player) {
        release(player.getUniqueID(), player, "failure");
    }

    // ===== 超时 =====

    /**
     * 每 tick 兜底：玩家已移除，或客户端超过 {@code max(100, 5 * interval)} tick 没有上报 → 释放。
     * 客户端停发（崩溃 / 断线 / END 丢失）时不会让旧相机中心永久留在服务端。
     */
    public void tick(MinecraftServer server) {
        CameraCenterDiagnostics.onServerTick(server);
        if (states.isEmpty()) return;
        long now = server.getTickCounter();
        long timeout = Math.max(100L, 5L * Config.cameraCenterReportInterval);
        for (Map.Entry<UUID, PlayerState> entry : new ArrayList<Map.Entry<UUID, PlayerState>>(states.entrySet())) {
            UUID uuid = entry.getKey();
            PlayerState st = entry.getValue();
            EntityPlayerMP player = st.player;
            long age = now - st.lastReportTick;
            if (player == null || player.isDead) {
                CameraCenterDiagnostics.onTimeout(uuid, st.scriptId, st.sessionId, age, timeout);
                release(uuid, player, "timeout");
                continue;
            }
            if (age > timeout) {
                CameraCenterDiagnostics.onTimeout(uuid, st.scriptId, st.sessionId, age, timeout);
                release(uuid, player, "timeout");
                continue;
            }
            CameraCenterDiagnostics.onState(server, player, st.moves,
                    st.moves > 0 ? now - st.lastMoveTick : -1L);
        }
    }

    // ===== 释放 =====

    private void release(UUID uuid, EntityPlayerMP player, String reason) {
        PlayerState st = states.remove(uuid);
        CameraAnchorManager.INSTANCE.removeAnchor(uuid);
        CameraCenterDiagnostics.onRelease(uuid,
                st != null ? st.scriptId : "", st != null ? st.sessionId : 0L,
                reason, states.size(), st != null);
        if (player != null) {
            clearVirtualCamera(player);
        } else {
            // 玩家对象已不可用（超时 / 卸载）：必须无条件清表，不能再依赖刷新
            CameraVirtualCenterState.clearCamera(uuid);
        }
    }

    /** 服务端停止 / 换档：只清三张表与诊断会话，不做刷新（chunk source 可能已关闭）。 */
    public void clearAll() {
        states.clear();
        CameraAnchorManager.INSTANCE.clearAll();
        CameraVirtualCenterState.clearAll();
        CameraCenterDiagnostics.clearAll();
    }

    /** 维度卸载：移除该维度的状态 / 锚点 / 虚拟中心，不触发刷新；逐条输出 level-unload 释放日志。 */
    public void onLevelUnload(WorldServer level) {
        List<UUID> removedIds = new ArrayList<UUID>();
        List<PlayerState> removedStates = new ArrayList<PlayerState>();
        for (Map.Entry<UUID, PlayerState> entry : states.entrySet()) {
            PlayerState st = entry.getValue();
            if (st.level == level || (st.player != null && st.player.world == level)) {
                removedIds.add(entry.getKey());
                removedStates.add(st);
            }
        }
        for (UUID uuid : removedIds) {
            states.remove(uuid);
        }
        for (int i = 0; i < removedIds.size(); i++) {
            PlayerState st = removedStates.get(i);
            CameraCenterDiagnostics.onRelease(removedIds.get(i), st.scriptId, st.sessionId,
                    "level-unload", states.size(), true);
        }
        CameraAnchorManager.INSTANCE.removeForLevel(level);
        CameraVirtualCenterState.clearLevel(level);
    }

    // ===== 虚拟相机中心 =====

    /**
     * 写入虚拟相机中心（每次上报都写），再按阈值决定是否让原版区块移动刷新差集 / 配对。
     * 刷新条件：维度变化、cameraMode 翻转、中心区块变化，或位移 ≥ 4 格且距上次刷新 ≥ 2 tick。
     * {@code cameraMode == false} 时同时清虚拟中心与锚点（不留玩家位置锚点）。
     */
    private void applyVirtualCamera(EntityPlayerMP player, PlayerState st, double x, double y, double z, boolean cameraMode) {
        if (!(player.world instanceof WorldServer)) return;
        WorldServer serverLevel = (WorldServer) player.world;
        Vec3d center = new Vec3d(x, y, z);

        boolean wasCameraMode = CameraVirtualCenterState.cameraCenterFor(player) != null;
        if (cameraMode) {
            CameraVirtualCenterState.setCamera(player.getUniqueID(), serverLevel, x, y, z);
            CameraAnchorManager.INSTANCE.setAnchor(player.getUniqueID(), serverLevel, center);
        } else {
            CameraVirtualCenterState.clearCamera(player.getUniqueID());
            CameraAnchorManager.INSTANCE.removeAnchor(player.getUniqueID());
        }

        long now = serverLevel.getMinecraftServer().getTickCounter();
        boolean levelChanged = st.level != serverLevel;
        boolean flipped = wasCameraMode != cameraMode;
        boolean sectionChanged = st.lastAppliedCenter == null
                || chunkX(st.lastAppliedCenter.x) != chunkX(x)
                || chunkX(st.lastAppliedCenter.z) != chunkX(z);
        double movedSq = st.lastAppliedCenter == null ? Double.MAX_VALUE : center.squareDistanceTo(st.lastAppliedCenter);
        st.level = serverLevel;
        boolean shouldMove = levelChanged || flipped || sectionChanged
                || (movedSq >= 16.0 && now - st.lastMoveTick >= 2);
        if (!shouldMove) return;

        st.lastAppliedCenter = center;
        st.lastMoveTick = now;
        st.moves++;
        String reason = levelChanged ? "level" : flipped ? "flip" : sectionChanged ? "section" : "threshold";
        CameraCenterDiagnostics.onMove(player, reason, st.moves, center);
        if (!player.isDead) {
            serverLevel.getPlayerChunkMap().updateMovingPlayer(player);
        }
    }

    /** 清除虚拟相机中心，并让原版从相机中心切回玩家真实位置；玩家已移除时只清表。 */
    private void clearVirtualCamera(EntityPlayerMP player) {
        CameraVirtualCenterState.clearCamera(player.getUniqueID());
        if (player.isDead) return;
        if (player.world instanceof WorldServer) {
            ((WorldServer) player.world).getPlayerChunkMap().updateMovingPlayer(player);
        }
    }

    private static int chunkX(double coord) {
        return MathHelper.floor(coord) >> 4;
    }

    private static long tickCount(EntityPlayerMP player) {
        MinecraftServer server = player.getServer();
        return server != null ? server.getTickCounter() : 0L;
    }

    /** 单个玩家的相机中心同步状态 */
    private static final class PlayerState {
        EntityPlayerMP player;
        String scriptId = "";
        /** 客户端每次新 START 生成的会话 id；位置包 / END 只认当前会话 */
        long sessionId;
        /** 最近一次应用到的维度（维度变化强制刷新） */
        WorldServer level;
        /** 最近一次收到 START / POS 的 tick（超时兜底） */
        long lastReportTick;
        /** 最近一次真正应用到原版区块管理的中心（section 变化与位移阈值比较用） */
        Vec3d lastAppliedCenter;
        long lastMoveTick;
        int moves;
    }
}
