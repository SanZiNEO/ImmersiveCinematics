package com.immersivecinematics.immersive_cinematics.trigger.network;

import com.immersivecinematics.immersive_cinematics.trigger.client.ClientScriptReceiver;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.PacketBuffer;

/**
 * 服务端 → 客户端：某一播放实例的跳过投票进度（已投票人数 / 观看者总数）。
 *
 * <p>{@code youVoted} 是「收包者本人是否已投票」——每个观众各拿一份，故逐人发送而非广播同一份数值：
 * 客户端据此停止显示长按提示、不再响应长按。
 */
public class S2CSkipVoteUpdatePacket implements CinematicS2CPacket {

    private String scriptId;
    private String instanceId;
    private int voterCount;
    private int totalViewers;
    private boolean youVoted;

    /** 1.12.2 反序列化用（SimpleNetworkWrapper 反射创建）。 */
    public S2CSkipVoteUpdatePacket() {
    }

    public S2CSkipVoteUpdatePacket(String scriptId, String instanceId, int voterCount, int totalViewers,
                                   boolean youVoted) {
        this.scriptId = scriptId;
        this.instanceId = instanceId != null ? instanceId : "";
        this.voterCount = voterCount;
        this.totalViewers = totalViewers;
        this.youVoted = youVoted;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        PacketBuffer pb = new PacketBuffer(buf);
        this.scriptId = pb.readString(32767);
        this.instanceId = pb.readString(32767);
        this.voterCount = pb.readVarInt();
        this.totalViewers = pb.readVarInt();
        this.youVoted = pb.readBoolean();
    }

    @Override
    public void toBytes(ByteBuf buf) {
        PacketBuffer pb = new PacketBuffer(buf);
        pb.writeString(scriptId == null ? "" : scriptId);
        pb.writeString(instanceId != null ? instanceId : "");
        pb.writeVarInt(voterCount);
        pb.writeVarInt(totalViewers);
        pb.writeBoolean(youVoted);
    }

    @Override
    public void handle() {
        ClientScriptReceiver.handleSkipVoteUpdate(this);
    }

    public String getScriptId() { return scriptId; }
    public String getInstanceId() { return instanceId; }
    public int getVoterCount() { return voterCount; }
    public int getTotalViewers() { return totalViewers; }
    public boolean isYouVoted() { return youVoted; }

    public static void send(EntityPlayerMP player, String scriptId, String instanceId, int voterCount,
                            int totalViewers, boolean youVoted) {
        NetworkHandler.sendToPlayer(player,
                new S2CSkipVoteUpdatePacket(scriptId, instanceId, voterCount, totalViewers, youVoted));
    }
}
