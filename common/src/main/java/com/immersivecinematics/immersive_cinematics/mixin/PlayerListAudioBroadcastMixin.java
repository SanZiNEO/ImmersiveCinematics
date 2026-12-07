package com.immersivecinematics.immersive_cinematics.mixin;

import com.immersivecinematics.immersive_cinematics.trigger.network.NetworkHandler;
import com.immersivecinematics.immersive_cinematics.trigger.network.S2CLevelEventAudioPacket;
import com.immersivecinematics.immersive_cinematics.trigger.network.S2CSoundEntityAudioPacket;
import com.immersivecinematics.immersive_cinematics.trigger.server.AudioListenerServerState;
import com.immersivecinematics.immersive_cinematics.util.AudioConstants;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * 相机听者模式下的服务端声音广播补丁。
 *
 * <p>原版 {@code PlayerList.broadcast} 只按玩家实体坐标筛选声音包，且普通音效半径只有 16 格。
 * 本补丁沿用发包原半径、原维度和原排除规则，只把「距离判定原点」在相机听者有效时换成镜头坐标：
 * 镜头在该半径内 → 下发；否则不下发。镜头远离玩家时，玩家附近的声音不会因为玩家在半径内而
 * 继续进入镜头听者的客户端（听者=镜头，可听边界只由镜头决定）。
 *
 * <ul>
 *   <li>{@code ClientboundSoundPacket}：原包下发（坐标已在包内）。</li>
 *   <li>{@code ClientboundSoundEntityPacket}：相机听者改发
 *       {@link S2CSoundEntityAudioPacket}——带发包时声源坐标与实体 id；客户端能解析实体时走原版跟随，
 *       解析不到时走坐标原版音效，单发不双播。</li>
 *   <li>{@code ClientboundLevelEventPacket}：混合包按「玩家侧 / 镜头侧」分别只发声音或只发粒子；
 *       两侧都在原半径内才发原包；两侧都不在则不发。全局世界事件（{@code broadcastAll} / globalEvent）
 *       完全走原版，不在此处拦截。</li>
 * </ul>
 */
@Mixin(PlayerList.class)
public abstract class PlayerListAudioBroadcastMixin {

    @Shadow
    @Final
    private List<ServerPlayer> players;

    @Inject(method = "broadcast", at = @At("HEAD"), cancellable = true)
    private void immersivecinematics_broadcastWithAudioListener(
            @Nullable Player except,
            double x, double y, double z,
            double range,
            ResourceKey<Level> dimension,
            Packet<?> packet,
            CallbackInfo ci) {
        if (packet instanceof ClientboundSoundPacket || packet instanceof ClientboundSoundEntityPacket) {
            broadcastSound(except, x, y, z, range, dimension, packet);
            ci.cancel();
            return;
        }
        if (packet instanceof ClientboundLevelEventPacket levelEvent) {
            // 全局世界事件由 broadcastAll / globalEvent 分发，保持原版（粒子与声音都不拆）
            if (levelEvent.isGlobalEvent()) {
                return;
            }
            broadcastLevelEvent(except, x, y, z, range, dimension, levelEvent);
            ci.cancel();
        }
    }

    private void broadcastSound(@Nullable Player except,
                                double x, double y, double z,
                                double range,
                                ResourceKey<Level> dimension,
                                Packet<?> packet) {
        double rangeSqr = range * range;

        for (ServerPlayer serverPlayer : this.players) {
            if (!isEligible(serverPlayer, except, dimension)) {
                continue;
            }

            Vec3 listener = AudioListenerServerState.get(serverPlayer.getUUID(), dimension);
            boolean within = listener != null
                    ? isWithin(listener.x, listener.y, listener.z, x, y, z, rangeSqr)
                    : isWithin(serverPlayer.getX(), serverPlayer.getY(), serverPlayer.getZ(), x, y, z, rangeSqr);
            if (!within) {
                continue;
            }

            if (listener != null && packet instanceof ClientboundSoundEntityPacket entityPacket) {
                // 相机听者：实体可能尚未被该客户端追踪；带坐标与实体 id 的单发包让客户端自行二选一
                NetworkHandler.sendToPlayer(serverPlayer, new S2CSoundEntityAudioPacket(
                        entityPacket.getSound(),
                        entityPacket.getSource(),
                        entityPacket.getId(),
                        x, y, z,
                        entityPacket.getVolume(),
                        entityPacket.getPitch(),
                        entityPacket.getSeed()));
            } else {
                serverPlayer.connection.send(packet);
            }
        }
    }

    private void broadcastLevelEvent(@Nullable Player except,
                                     double x, double y, double z,
                                     double range,
                                     ResourceKey<Level> dimension,
                                     ClientboundLevelEventPacket levelEvent) {
        double rangeSqr = range * range;

        for (ServerPlayer serverPlayer : this.players) {
            if (!isEligible(serverPlayer, except, dimension)) {
                continue;
            }

            boolean playerInRange = isWithin(serverPlayer.getX(), serverPlayer.getY(), serverPlayer.getZ(),
                    x, y, z, rangeSqr);
            Vec3 listener = AudioListenerServerState.get(serverPlayer.getUUID(), dimension);

            if (listener == null) {
                if (playerInRange) {
                    serverPlayer.connection.send(levelEvent);
                }
                continue;
            }

            boolean cameraInRange = isWithin(listener.x, listener.y, listener.z, x, y, z, rangeSqr);
            if (playerInRange && cameraInRange) {
                // 原版分发：粒子和声音都按原包走，声音的实际可听边界由客户端镜头衰减决定
                serverPlayer.connection.send(levelEvent);
            } else if (playerInRange) {
                // 听者是镜头且镜头在半径外：只保留原版粒子分发，不发事件声音
                NetworkHandler.sendToPlayer(serverPlayer, new S2CLevelEventAudioPacket(
                        levelEvent.getType(), levelEvent.getPos(), levelEvent.getData(),
                        AudioConstants.LEVEL_EVENT_PARTICLES_ONLY));
            } else if (cameraInRange) {
                // 镜头在半径内但玩家不在：只补声音，粒子仍按原版（玩家侧）分发
                NetworkHandler.sendToPlayer(serverPlayer, new S2CLevelEventAudioPacket(
                        levelEvent.getType(), levelEvent.getPos(), levelEvent.getData(),
                        AudioConstants.LEVEL_EVENT_SOUND_ONLY));
            }
        }
    }

    private static boolean isEligible(ServerPlayer serverPlayer,
                                      @Nullable Player except,
                                      ResourceKey<Level> dimension) {
        return serverPlayer != except
                && serverPlayer.level().dimension() == dimension;
    }

    private static boolean isWithin(double px, double py, double pz,
                                    double sx, double sy, double sz,
                                    double rangeSqr) {
        double dx = sx - px;
        double dy = sy - py;
        double dz = sz - pz;
        return dx * dx + dy * dy + dz * dz < rangeSqr;
    }
}
