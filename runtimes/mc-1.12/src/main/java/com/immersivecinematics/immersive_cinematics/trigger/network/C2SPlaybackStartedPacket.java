package com.immersivecinematics.immersive_cinematics.trigger.network;

import com.immersivecinematics.immersive_cinematics.trigger.server.TriggerEngine;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraftforge.fml.common.network.ByteBufUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 客户端 → 服务端播放回执，承载两件事，二者可分离：
 *
 * 传输层 ACK：{@link AckTracker#ack} —— 只要包被处理就回执（含"排队等待/被拒绝"），
 * 否则发送方的 {@code AckTracker.expect} 会超时重发 play 包，客户端会重复入队。
 *
 * 播放账本：{@link TriggerEngine#onPlaybackStarted} —— 只有脚本真正开始播放时才记账，
 * 由 {@code started} 控制。排队等待 / 被拒绝 / 编辑器预览都必须带 {@code started=false}，
 * 否则服务端 {@code ScriptEventManager} 的观看者集合与触发去重（{@code shouldSkip}）会与实际播放状态错位。
 *
 * {@code instanceId} 为 {@link S2CPlayScriptPacket#getInstanceId()} 的原样回传（账本按实例键）；
 * 无实例 id 的来源（本地播放）回传空串，服务端退化为 {@code (scriptId, "")} 单实例键。
 */
public class C2SPlaybackStartedPacket implements CinematicC2SPacket {

    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/PlaybackStarted");

    private String scriptId;
    /** 播放实例 id（服务端下发，原样回传）；空串=无实例 id 的来源 */
    private String instanceId;
    private String refId;
    /** true=脚本已真正开始播放（记入服务端账本）；false=仅传输层 ACK（排队/拒绝，不记账） */
    private boolean started;

    /** Forge 反序列化构造器（{@code FMLIndexedMessageToMessageCodec} 反射实例化时使用）。 */
    public C2SPlaybackStartedPacket() {}

    public C2SPlaybackStartedPacket(String scriptId, String instanceId, boolean started) {
        this(scriptId, instanceId, "", started);
    }

    public C2SPlaybackStartedPacket(String scriptId, String instanceId, String refId, boolean started) {
        this.scriptId = scriptId;
        this.instanceId = instanceId == null ? "" : instanceId;
        this.refId = refId == null ? "" : refId;
        this.started = started;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        this.scriptId = ByteBufUtils.readUTF8String(buf);
        this.instanceId = ByteBufUtils.readUTF8String(buf);
        this.refId = ByteBufUtils.readUTF8String(buf);
        this.started = buf.readBoolean();
    }

    @Override
    public void toBytes(ByteBuf buf) {
        ByteBufUtils.writeUTF8String(buf, scriptId == null ? "" : scriptId);
        ByteBufUtils.writeUTF8String(buf, instanceId == null ? "" : instanceId);
        ByteBufUtils.writeUTF8String(buf, refId == null ? "" : refId);
        buf.writeBoolean(started);
    }

    @Override
    public void handle(EntityPlayerMP player) {
        // play 包的自然回执：无论是否真的开始播放都要 ACK，避免发送方超时重发
        AckTracker.ack(refId);
        if (started) {
            TriggerEngine.INSTANCE.onPlaybackStarted(player, scriptId, instanceId);
        } else {
            LOGGER.debug("Playback not started on client (queued/rejected), ledger unchanged: player={} script={} instance={}",
                    player.getName(), scriptId, instanceId);
        }
    }

    public String getScriptId() { return scriptId; }
    public String getInstanceId() { return instanceId; }
    public String getRefId() { return refId; }
}
