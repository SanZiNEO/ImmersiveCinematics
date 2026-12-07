package com.immersivecinematics.immersive_cinematics.forge;

import com.immersivecinematics.immersive_cinematics.ImmersiveCinematics;
import com.immersivecinematics.immersive_cinematics.trigger.network.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.Optional;

/**
 * Forge 网络桥接：C2S/S2C 共用一条 {@link SimpleChannel}，包按注册序号区分。
 */
public final class ForgeNetwork implements NetworkBridge {

    // 新增仅声音/仅粒子与实体音效 S2C 包后，严格握手版本必须与接收端一致（同版本部署）
    private static final String PROTOCOL_VERSION = "3";
    private static SimpleChannel CHANNEL;

    public static void init() {
        CHANNEL = NetworkRegistry.newSimpleChannel(
                new ResourceLocation(ImmersiveCinematics.MOD_ID, "main"),
                () -> PROTOCOL_VERSION,
                PROTOCOL_VERSION::equals,
                PROTOCOL_VERSION::equals);

        NetworkHandler.setBridge(new ForgeNetwork());

        int id = 0;
        // ===== C2S =====
        CHANNEL.registerMessage(id++, C2SScriptFinishedPacket.class,
                CinematicPacket::write, C2SScriptFinishedPacket::new,
                (pkt, ctx) -> { ctx.get().enqueueWork(() -> PacketGuard.handle("C2S", NetworkHandler.SCRIPT_FINISHED, ctx.get().getSender(), () -> pkt.handle(ctx.get().getSender()))); ctx.get().setPacketHandled(true); });
        CHANNEL.registerMessage(id++, C2SPlaybackStartedPacket.class,
                CinematicPacket::write, C2SPlaybackStartedPacket::new,
                (pkt, ctx) -> { ctx.get().enqueueWork(() -> PacketGuard.handle("C2S", NetworkHandler.PLAYBACK_STARTED, ctx.get().getSender(), () -> pkt.handle(ctx.get().getSender()))); ctx.get().setPacketHandled(true); });
        CHANNEL.registerMessage(id++, C2SScriptPausePacket.class,
                CinematicPacket::write, C2SScriptPausePacket::new,
                (pkt, ctx) -> { ctx.get().enqueueWork(() -> PacketGuard.handle("C2S", NetworkHandler.SCRIPT_PAUSE, ctx.get().getSender(), () -> pkt.handle(ctx.get().getSender()))); ctx.get().setPacketHandled(true); });
        CHANNEL.registerMessage(id++, C2SScriptSavedPacket.class,
                CinematicPacket::write, C2SScriptSavedPacket::new,
                (pkt, ctx) -> { ctx.get().enqueueWork(() -> PacketGuard.handle("C2S", NetworkHandler.SCRIPT_SAVED, ctx.get().getSender(), () -> pkt.handle(ctx.get().getSender()))); ctx.get().setPacketHandled(true); });
        CHANNEL.registerMessage(id++, C2SCameraCenterRequestPacket.class,
                CinematicPacket::write, C2SCameraCenterRequestPacket::new,
                (pkt, ctx) -> { ctx.get().enqueueWork(() -> PacketGuard.handle("C2S", NetworkHandler.CAMERA_CENTER_REQUEST, ctx.get().getSender(), () -> pkt.handle(ctx.get().getSender()))); ctx.get().setPacketHandled(true); });
        CHANNEL.registerMessage(id++, C2SCameraCenterPositionPacket.class,
                CinematicPacket::write, C2SCameraCenterPositionPacket::new,
                (pkt, ctx) -> { ctx.get().enqueueWork(() -> PacketGuard.handle("C2S", NetworkHandler.CAMERA_CENTER_POSITION, ctx.get().getSender(), () -> pkt.handle(ctx.get().getSender()))); ctx.get().setPacketHandled(true); });
        CHANNEL.registerMessage(id++, C2SResolveEntitySelectorPacket.class,
                CinematicPacket::write, C2SResolveEntitySelectorPacket::new,
                (pkt, ctx) -> { ctx.get().enqueueWork(() -> PacketGuard.handle("C2S", NetworkHandler.RESOLVE_ENTITY_SELECTOR, ctx.get().getSender(), () -> pkt.handle(ctx.get().getSender()))); ctx.get().setPacketHandled(true); });

        // ===== S2C =====
        CHANNEL.registerMessage(id++, S2CPlayScriptPacket.class,
                CinematicPacket::write, S2CPlayScriptPacket::new,
                (pkt, ctx) -> { ctx.get().enqueueWork(() -> PacketGuard.handle("S2C", NetworkHandler.PLAY_SCRIPT, () -> pkt.handle())); ctx.get().setPacketHandled(true); });
        CHANNEL.registerMessage(id++, S2CStopScriptPacket.class,
                CinematicPacket::write, S2CStopScriptPacket::new,
                (pkt, ctx) -> { ctx.get().enqueueWork(() -> PacketGuard.handle("S2C", NetworkHandler.STOP_SCRIPT, () -> pkt.handle())); ctx.get().setPacketHandled(true); });
        CHANNEL.registerMessage(id++, S2CSkipVoteUpdatePacket.class,
                CinematicPacket::write, S2CSkipVoteUpdatePacket::new,
                (pkt, ctx) -> { ctx.get().enqueueWork(() -> PacketGuard.handle("S2C", NetworkHandler.SKIP_VOTE_UPDATE, () -> pkt.handle())); ctx.get().setPacketHandled(true); });
        CHANNEL.registerMessage(id++, S2CScriptPauseAckPacket.class,
                CinematicPacket::write, S2CScriptPauseAckPacket::new,
                (pkt, ctx) -> { ctx.get().enqueueWork(() -> PacketGuard.handle("S2C", NetworkHandler.SCRIPT_PAUSE_ACK, () -> pkt.handle())); ctx.get().setPacketHandled(true); });
        CHANNEL.registerMessage(id++, S2CScriptReloadPacket.class,
                CinematicPacket::write, S2CScriptReloadPacket::new,
                (pkt, ctx) -> { ctx.get().enqueueWork(() -> PacketGuard.handle("S2C", NetworkHandler.SCRIPT_RELOAD, () -> pkt.handle())); ctx.get().setPacketHandled(true); });
        CHANNEL.registerMessage(id++, S2CResolveEntitySelectorResultPacket.class,
                CinematicPacket::write, S2CResolveEntitySelectorResultPacket::new,
                (pkt, ctx) -> { ctx.get().enqueueWork(() -> PacketGuard.handle("S2C", NetworkHandler.RESOLVE_ENTITY_SELECTOR_RESULT, () -> pkt.handle())); ctx.get().setPacketHandled(true); });

        // 追加在最后：新增包只占新 ID，不插队改序（跨版本兼容不做保证，两端同版本部署）
        CHANNEL.registerMessage(id++, C2SAudioListenerPacket.class,
                CinematicPacket::write, C2SAudioListenerPacket::new,
                (pkt, ctx) -> { ctx.get().enqueueWork(() -> PacketGuard.handle("C2S", NetworkHandler.AUDIO_LISTENER, ctx.get().getSender(), () -> pkt.handle(ctx.get().getSender()))); ctx.get().setPacketHandled(true); });
        CHANNEL.registerMessage(id++, C2SRuleCommandPacket.class,
                CinematicPacket::write, C2SRuleCommandPacket::new,
                (pkt, ctx) -> { ctx.get().enqueueWork(() -> PacketGuard.handle("C2S", NetworkHandler.RULE_COMMAND, ctx.get().getSender(), () -> pkt.handle(ctx.get().getSender()))); ctx.get().setPacketHandled(true); });
        // 跨维度视图：同样追加在最后，不改变既有包 ID
        CHANNEL.registerMessage(id++, C2SCameraViewPacket.class,
                CinematicPacket::write, C2SCameraViewPacket::new,
                (pkt, ctx) -> { ctx.get().enqueueWork(() -> PacketGuard.handle("C2S", NetworkHandler.CAMERA_VIEW, ctx.get().getSender(), () -> pkt.handle(ctx.get().getSender()))); ctx.get().setPacketHandled(true); });
        CHANNEL.registerMessage(id++, S2CCameraViewPacket.class,
                CinematicPacket::write, S2CCameraViewPacket::new,
                (pkt, ctx) -> { ctx.get().enqueueWork(() -> PacketGuard.handle("S2C", NetworkHandler.CAMERA_VIEW, () -> pkt.handle())); ctx.get().setPacketHandled(true); });
        CHANNEL.registerMessage(id++, S2CDimensionInfoPacket.class,
                CinematicPacket::write, S2CDimensionInfoPacket::new,
                (pkt, ctx) -> { ctx.get().enqueueWork(() -> PacketGuard.handle("S2C", NetworkHandler.DIMENSION_INFO, () -> pkt.handle())); ctx.get().setPacketHandled(true); });
        // seek 协议同样追加在最后，不改变既有包 ID
        CHANNEL.registerMessage(id++, C2SScriptSeekPacket.class,
                CinematicPacket::write, C2SScriptSeekPacket::new,
                (pkt, ctx) -> { ctx.get().enqueueWork(() -> PacketGuard.handle("C2S", NetworkHandler.SCRIPT_SEEK, ctx.get().getSender(), () -> pkt.handle(ctx.get().getSender()))); ctx.get().setPacketHandled(true); });
        CHANNEL.registerMessage(id++, S2CScriptSeekAckPacket.class,
                CinematicPacket::write, S2CScriptSeekAckPacket::new,
                (pkt, ctx) -> { ctx.get().enqueueWork(() -> PacketGuard.handle("S2C", NetworkHandler.SCRIPT_SEEK_ACK, () -> pkt.handle())); ctx.get().setPacketHandled(true); });
        // 跳过投票同样追加在最后，不改变既有包 ID
        CHANNEL.registerMessage(id++, C2SSkipVotePacket.class,
                CinematicPacket::write, C2SSkipVotePacket::new,
                (pkt, ctx) -> { ctx.get().enqueueWork(() -> PacketGuard.handle("C2S", NetworkHandler.SKIP_VOTE, ctx.get().getSender(), () -> pkt.handle(ctx.get().getSender()))); ctx.get().setPacketHandled(true); });
        // 音频单侧包同样追加在最后，不改变既有包 ID
        CHANNEL.registerMessage(id++, S2CLevelEventAudioPacket.class,
                CinematicPacket::write, S2CLevelEventAudioPacket::new,
                (pkt, ctx) -> { ctx.get().enqueueWork(() -> PacketGuard.handle("S2C", NetworkHandler.LEVEL_EVENT_AUDIO, () -> pkt.handle())); ctx.get().setPacketHandled(true); },
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(id++, S2CSoundEntityAudioPacket.class,
                CinematicPacket::write, S2CSoundEntityAudioPacket::new,
                (pkt, ctx) -> { ctx.get().enqueueWork(() -> PacketGuard.handle("S2C", NetworkHandler.SOUND_ENTITY_AUDIO, () -> pkt.handle())); ctx.get().setPacketHandled(true); },
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
    }

    @Override
    public void sendToPlayer(ServerPlayer player, CinematicS2CPacket packet) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet);
    }

    @Override
    public void sendToServer(CinematicC2SPacket packet) {
        CHANNEL.sendToServer(packet);
    }
}
