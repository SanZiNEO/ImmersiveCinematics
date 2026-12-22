package com.immersivecinematics.immersive_cinematics.trigger.server;

import com.mojang.authlib.GameProfile;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.world.WorldServer;

import java.util.UUID;

/**
 * 纯计算用的“虚拟玩家”引用，仅用于让 1.12.2 的刷怪 / 消失判定能算相机位置到
 * 刷怪点 / 生物的距离。它不是世界里的实体：不会被加入世界实体列表，不进
 * {@code WorldServer.playerEntities} / {@code PlayerManager} / {@code PlayerChunkMap}，
 * 没有连接（不收发包），只提供坐标与距离计算；每个锚点复用一个实例，
 * 位置更新走 {@code setLocationAndAngles}。
 */
public class CameraAnchorVirtualPlayer extends EntityPlayer {

    public CameraAnchorVirtualPlayer(WorldServer level, double x, double y, double z) {
        super(level, new GameProfile(UUID.randomUUID(), "__ic_spawn_ref__"));
        this.setLocationAndAngles(x, y, z, 0.0F, 0.0F);
    }

    @Override
    public boolean isSpectator() {
        return false;
    }

    @Override
    public boolean isCreative() {
        return false;
    }

    @Override
    public void onUpdate() {
        // 不参与任何 tick
    }
}
