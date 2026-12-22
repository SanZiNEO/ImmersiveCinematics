package com.immersivecinematics.immersive_cinematics.trigger.network;

import com.immersivecinematics.immersive_cinematics.trigger.server.ScriptEventManager;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.PacketBuffer;

/**
 * 客户端 → 服务端：观众对当前播放实例投出一张跳过票。
 *
 * <p>投票只计票，不结束投票者自己的播放：票数达到比例后由服务端统一向该批全部在场者广播停止。
 * 重复投票在服务端由 {@code FactLedger} 幂等吞掉，网络层不做去重。
 */
public class C2SSkipVotePacket implements CinematicC2SPacket {

    private String scriptId;
    /** 播放实例 id；空串 = 无实例 id 的来源（退化账本键） */
    private String instanceId = "";

    /** 1.12.2 反序列化用（SimpleNetworkWrapper 反射创建）。 */
    public C2SSkipVotePacket() {
    }

    public C2SSkipVotePacket(String scriptId, String instanceId) {
        this.scriptId = scriptId == null ? "" : scriptId;
        this.instanceId = instanceId == null ? "" : instanceId;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        PacketBuffer pb = new PacketBuffer(buf);
        this.scriptId = pb.readString(32767);
        this.instanceId = pb.readString(32767);
    }

    @Override
    public void toBytes(ByteBuf buf) {
        PacketBuffer pb = new PacketBuffer(buf);
        pb.writeString(scriptId);
        pb.writeString(instanceId);
    }

    @Override
    public void handle(EntityPlayerMP player) {
        ScriptEventManager.INSTANCE.onSkipVote(player, scriptId, instanceId);
    }

    public String getScriptId() { return scriptId; }
    public String getInstanceId() { return instanceId; }
}
