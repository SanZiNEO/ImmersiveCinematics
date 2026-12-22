package com.immersivecinematics.immersive_cinematics.trigger.server;

import net.minecraft.util.math.Vec3d;

import javax.annotation.Nullable;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 服务端保存每个玩家的“音频听者位置”（相机听者模式）。
 *
 * <p>1.12.2 适配：原版声音广播只按玩家实体坐标筛选声音包，相机听者离玩家很远时
 * 生物音 / 方块音根本不会下发。客户端通过 {@code C2SAudioListenerPacket} 上报相机位置，
 * 音频广播注入后用这里的值作为距离判定原点。
 *
 * <p>维度用 1.12.2 的整数维度 id（{@code WorldServer.provider.getDimension()}）标识：
 * 条目连同玩家上报时的维度一起保存，读取时校验维度，不匹配则视为不可用并返回 {@code null}
 * （不清理其他维度的有效记录）。加入 / 退出 / 开服 / 停服 / 维度卸载由 {@code ServerEventHandler} 统一清理。
 */
public final class AudioListenerServerState {

    private static final Map<UUID, Listener> LISTENERS = new ConcurrentHashMap<UUID, Listener>();

    private AudioListenerServerState() {}

    public static void set(UUID playerId, @Nullable Vec3d position, int dimension) {
        if (position == null) {
            LISTENERS.remove(playerId);
        } else {
            LISTENERS.put(playerId, new Listener(position, dimension));
        }
    }

    /**
     * 取该玩家在指定维度的听者位置；维度不匹配返回 {@code null}（调用方回落玩家坐标）。
     */
    @Nullable
    public static Vec3d get(UUID playerId, int dimension) {
        Listener listener = LISTENERS.get(playerId);
        if (listener == null) {
            return null;
        }
        if (listener.dimension != dimension) {
            return null;
        }
        return listener.position;
    }

    public static void clear(UUID playerId) {
        LISTENERS.remove(playerId);
    }

    /** 维度卸载：只移除该维度的条目，不影响其他维度。 */
    public static void clearDimension(int dimension) {
        for (Map.Entry<UUID, Listener> entry : LISTENERS.entrySet()) {
            if (entry.getValue().dimension == dimension) {
                LISTENERS.remove(entry.getKey(), entry.getValue());
            }
        }
    }

    /** 开服 / 停服 / 换档：清空所有条目，避免静态表跨存档继承。 */
    public static void clearAll() {
        LISTENERS.clear();
    }

    private static final class Listener {
        final Vec3d position;
        final int dimension;

        Listener(Vec3d position, int dimension) {
            this.position = position;
            this.dimension = dimension;
        }
    }
}
