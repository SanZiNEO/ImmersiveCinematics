package com.immersivecinematics.immersive_cinematics.trigger.server;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 服务端保存每个玩家的“音频听者位置”（相机听者模式）。
 *
 * <p>原版 {@code PlayerList.broadcast} 只按玩家实体坐标筛选声音包，相机听者离玩家很远时
 * 生物音 / 方块音根本不会下发。客户端通过 {@code C2SAudioListenerPacket} 上报相机位置，
 * 混合注入 {@code PlayerList} 后用这里的值作为距离判定原点。
 *
 * <p>条目连同玩家上报时的维度一起保存：读取时校验捕获维度，不匹配则视为不可用并返回 {@code null}
 * （不清理其他维度的有效记录）；玩家真正换维度时由 {@code ServerPlayerDimensionCleanupMixin}
 * 立即清除。加入 / 退出 / 开服 / 停服 / 维度卸载由 {@code ServerEventHandler} 统一清理。
 */
public final class AudioListenerServerState {

    private static final Map<UUID, Listener> LISTENERS = new ConcurrentHashMap<>();

    private AudioListenerServerState() {}

    public static void set(UUID playerId, @Nullable Vec3 position, ResourceKey<Level> dimension) {
        if (position == null) {
            LISTENERS.remove(playerId);
        } else {
            LISTENERS.put(playerId, new Listener(position, dimension));
        }
    }

    /**
     * 取该玩家在指定维度的听者位置；维度不匹配的残留条目会被清除并返回 {@code null}（调用方回落玩家坐标）。
     */
    @Nullable
    public static Vec3 get(UUID playerId, ResourceKey<Level> dimension) {
        Listener listener = LISTENERS.get(playerId);
        if (listener == null) {
            return null;
        }
        if (!listener.dimension().equals(dimension)) {
            return null;
        }
        return listener.position();
    }

    public static void clear(UUID playerId) {
        LISTENERS.remove(playerId);
    }

    /** 维度卸载：只移除该维度的条目，不影响其他维度。 */
    public static void clearDimension(ResourceKey<Level> dimension) {
        for (Map.Entry<UUID, Listener> entry : LISTENERS.entrySet()) {
            if (entry.getValue().dimension().equals(dimension)) {
                LISTENERS.remove(entry.getKey(), entry.getValue());
            }
        }
    }

    /** 开服 / 停服 / 换档：清空所有条目，避免静态表跨存档继承。 */
    public static void clearAll() {
        LISTENERS.clear();
    }

    private record Listener(Vec3 position, ResourceKey<Level> dimension) {}
}
