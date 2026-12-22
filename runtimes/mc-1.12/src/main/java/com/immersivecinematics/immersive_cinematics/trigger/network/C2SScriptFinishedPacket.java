package com.immersivecinematics.immersive_cinematics.trigger.network;

import com.immersivecinematics.immersive_cinematics.control.CompletionReason;
import com.immersivecinematics.immersive_cinematics.trigger.server.CameraCenterManager;
import com.immersivecinematics.immersive_cinematics.trigger.server.TriggerEngine;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraftforge.fml.common.network.ByteBufUtils;

/**
 * 客户端 → 服务端：脚本播放结束回执（含完成原因枚举）。
 *
 * {@code instanceId} 为 {@link S2CPlayScriptPacket#getInstanceId()} 的原样回传，
 * 服务端据此在账本中按 {@code (scriptId, instanceId)} 精确解析本条结束信号所属的播放实例；
 * 无实例 id 的来源（本地播放）回传空串，对应 {@code (scriptId, "")} 的退化账本键。
 */
public class C2SScriptFinishedPacket implements CinematicC2SPacket {

    private String scriptId;
    /** 播放实例 id；空串=无实例 id 的来源 */
    private String instanceId;
    private CompletionReason reason;
    private String refId;

    /** Forge 反序列化构造器（{@code FMLIndexedMessageToMessageCodec} 反射实例化时使用）。 */
    public C2SScriptFinishedPacket() {}

    public C2SScriptFinishedPacket(String scriptId, String instanceId, CompletionReason reason, String refId) {
        this.scriptId = scriptId;
        this.instanceId = instanceId == null ? "" : instanceId;
        this.reason = reason;
        this.refId = refId;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        this.scriptId = ByteBufUtils.readUTF8String(buf);
        this.instanceId = ByteBufUtils.readUTF8String(buf);
        this.reason = readReason(buf);
        this.refId = ByteBufUtils.readUTF8String(buf);
    }

    @Override
    public void toBytes(ByteBuf buf) {
        ByteBufUtils.writeUTF8String(buf, scriptId == null ? "" : scriptId);
        ByteBufUtils.writeUTF8String(buf, instanceId == null ? "" : instanceId);
        writeReason(buf, reason);
        ByteBufUtils.writeUTF8String(buf, refId == null ? "" : refId);
    }

    /** 完成原因按 varint 枚举序号编码（-1 = {@code null}，与 1.21 版 {@code writeEnum} 同口径）。 */
    private static void writeReason(ByteBuf buf, CompletionReason value) {
        ByteBufUtils.writeVarInt(buf, value == null ? -1 : value.ordinal(), 5);
    }

    private static CompletionReason readReason(ByteBuf buf) {
        int ordinal = ByteBufUtils.readVarInt(buf, 5);
        if (ordinal < 0) return null;
        CompletionReason[] values = CompletionReason.values();
        if (ordinal >= values.length) {
            throw new IllegalArgumentException("invalid CompletionReason ordinal: " + ordinal);
        }
        return values[ordinal];
    }

    @Override
    public void handle(EntityPlayerMP player) {
        // stop 包的自然回执：顺带清掉发送方的重发登记
        AckTracker.ack(refId);
        TriggerEngine.INSTANCE.onScriptFinished(player, scriptId, instanceId, reason);
        // 相机中心保底：任意退出（含强退）都释放，但只在脚本匹配时生效，旧脚本的结束包不会杀掉新播放
        CameraCenterManager.INSTANCE.onScriptFinished(player, scriptId);
    }

    public String getScriptId() { return scriptId; }
    public String getInstanceId() { return instanceId; }
    public String getRefId() { return refId; }
}
