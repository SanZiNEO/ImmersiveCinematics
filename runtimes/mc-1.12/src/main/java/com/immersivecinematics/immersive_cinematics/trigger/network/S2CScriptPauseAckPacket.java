package com.immersivecinematics.immersive_cinematics.trigger.network;

import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.PacketBuffer;

/**
 * 服务端 → 客户端：暂停/恢复包的 ACK 回执。
 *
 * 客户端收到后 {@link AckTracker#ack} 对应 refId，确认包不丢。
 */
public class S2CScriptPauseAckPacket implements CinematicS2CPacket {

    private String refId;

    /** 1.12.2 反序列化用（SimpleNetworkWrapper 反射创建）。 */
    public S2CScriptPauseAckPacket() {
    }

    public S2CScriptPauseAckPacket(String refId) {
        this.refId = refId;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        this.refId = new PacketBuffer(buf).readString(32767);
    }

    @Override
    public void toBytes(ByteBuf buf) {
        new PacketBuffer(buf).writeString(refId == null ? "" : refId);
    }

    @Override
    public void handle() {
        AckTracker.ack(refId);
    }

    public String getRefId() { return refId; }

    public static void send(EntityPlayerMP player, String refId) {
        NetworkHandler.sendToPlayer(player, new S2CScriptPauseAckPacket(refId));
    }
}
