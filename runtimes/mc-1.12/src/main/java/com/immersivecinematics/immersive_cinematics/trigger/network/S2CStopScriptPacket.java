package com.immersivecinematics.immersive_cinematics.trigger.network;

import com.immersivecinematics.immersive_cinematics.trigger.client.ClientScriptReceiver;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.PacketBuffer;

/**
 * 服务端 → 客户端：停止指定脚本（或全部脚本）。
 *
 * {@code instanceId} 为该次播放请求的实例 id（空串=无实例 id 的来源，或 scriptId 为空
 * 的"停止全部"广播）。客户端回执 {@link C2SScriptFinishedPacket} 时原样带回，服务端按
 * {@code (scriptId, instanceId)} 精确移除该实例的观看者。
 */
public class S2CStopScriptPacket implements CinematicS2CPacket {

    private String scriptId;
    /** 播放实例 id；空串=无实例 id 的来源 / 停止全部 */
    private String instanceId;
    private String refId;

    /** 1.12.2 反序列化用（SimpleNetworkWrapper 反射创建）。 */
    public S2CStopScriptPacket() {
    }

    public S2CStopScriptPacket(String scriptId, String instanceId, String refId) {
        this.scriptId = scriptId;
        this.instanceId = instanceId == null ? "" : instanceId;
        this.refId = refId;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        PacketBuffer pb = new PacketBuffer(buf);
        this.scriptId = pb.readString(32767);
        this.instanceId = pb.readString(32767);
        this.refId = pb.readString(32767);
    }

    @Override
    public void toBytes(ByteBuf buf) {
        PacketBuffer pb = new PacketBuffer(buf);
        pb.writeString(scriptId == null ? "" : scriptId);
        pb.writeString(instanceId != null ? instanceId : "");
        pb.writeString(refId == null ? "" : refId);
    }

    @Override
    public void handle() {
        ClientScriptReceiver.handleStopScript(this);
    }

    public String getScriptId() { return scriptId; }
    public String getInstanceId() { return instanceId; }
    public String getRefId() { return refId; }

    public static void send(EntityPlayerMP player, String scriptId, String instanceId, String refId) {
        NetworkHandler.sendToPlayer(player, new S2CStopScriptPacket(scriptId, instanceId, refId));
    }
}
