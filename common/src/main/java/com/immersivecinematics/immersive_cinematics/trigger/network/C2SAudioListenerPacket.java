package com.immersivecinematics.immersive_cinematics.trigger.network;

import com.immersivecinematics.immersive_cinematics.trigger.server.AudioListenerServerState;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

/**
 * 客户端 → 服务端：上报/释放音频听者位置。
 *
 * 相机听者模式激活期间，客户端在位置变化、换维度或连接换代时发送；离开相机听者（脚本结束、
 * 没有活跃 CAMERA clip）时发送 active=false 释放，服务端回落到只按玩家位置广播。
 *
 * <p>新格式在坐标后附带客户端捕获的玩家真实维度：服务端处理时与实际玩家维度比对，不匹配的
 * 在途包（换维度前发出、换维度后才到）直接丢弃，不会把旧维度镜头坐标写成新维度记录。
 * 旧格式没有该字段（缓冲区已读完），只接受其中的释放包；旧格式的激活包无法核验维度，
 * 一律忽略，避免幽灵启用旧镜头状态。
 */
public class C2SAudioListenerPacket implements CinematicC2SPacket {

    private final boolean active;
    private final double x;
    private final double y;
    private final double z;
    /** 客户端捕获的玩家真实维度；{@code null} = 旧格式未携带。 */
    private final ResourceLocation dimension;

    public C2SAudioListenerPacket(boolean active, double x, double y, double z, ResourceLocation dimension) {
        this.active = active;
        this.x = x;
        this.y = y;
        this.z = z;
        this.dimension = dimension;
    }

    public C2SAudioListenerPacket(FriendlyByteBuf buf) {
        this.active = buf.readBoolean();
        this.x = buf.readDouble();
        this.y = buf.readDouble();
        this.z = buf.readDouble();
        this.dimension = buf.isReadable() ? buf.readResourceLocation() : null;
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeBoolean(active);
        buf.writeDouble(x);
        buf.writeDouble(y);
        buf.writeDouble(z);
        if (dimension != null) {
            buf.writeResourceLocation(dimension);
        }
    }

    @Override
    public void handle(ServerPlayer player) {
        if (!active) {
            // 释放不看维度：迟到 / 旧格式的释放也必须能清掉服务端记录
            AudioListenerServerState.clear(player.getUUID());
            return;
        }
        if (dimension == null) {
            // 旧格式激活包没有捕获维度，无法核验：忽略而不是按当前维度启用旧镜头状态
            return;
        }
        if (!dimension.equals(player.level().dimension().location())) {
            // 换维度前发出、到达时玩家已在新维度的在途报告：丢弃，等新维度的下一次上报
            return;
        }
        AudioListenerServerState.set(player.getUUID(), new Vec3(x, y, z), player.level().dimension());
    }
}
