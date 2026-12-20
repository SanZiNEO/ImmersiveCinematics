package com.immersivecinematics.immersive_cinematics.neoforge;

import com.immersivecinematics.immersive_cinematics.ImmersiveCinematics;
import com.immersivecinematics.immersive_cinematics.trigger.network.*;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.HandlerThread;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * NeoForge 网络桥接：每个平台无关包注册为独立的 {@link CustomPacketPayload}，
 * 编码仍复用共享包的 {@code write(FriendlyByteBuf)} / 单参构造。
 */
public final class NeoForgeNetwork implements NetworkBridge {

    // 新增仅声音/仅粒子的 S2C 包后，严格握手版本必须与接收端一致（同版本部署）
    private static final String PROTOCOL_VERSION = "3";

    private static final Map<Class<? extends CinematicPacket>, CustomPacketPayload.Type<NeoForgePayload>> TYPES =
            new ConcurrentHashMap<>();

    // NeoForge 按 (protocol, payload id) 全局唯一注册：共享常量 CAMERA_VIEW 同时用于双向的
    // C2S/S2C 两个不同包，这里按方向拆分成两个 payload id。
    private static final String CAMERA_VIEW_C2S = NetworkHandler.CAMERA_VIEW + "_c2s";
    private static final String CAMERA_VIEW_S2C = NetworkHandler.CAMERA_VIEW + "_s2c";

    public static void init(IEventBus modBus) {
        NetworkHandler.setBridge(new NeoForgeNetwork());
        modBus.addListener(NeoForgeNetwork::onRegisterPayloadHandlers);
    }

    private static void onRegisterPayloadHandlers(RegisterPayloadHandlersEvent event) {
        // 与 Forge 版 SimpleChannel 一致：处理回调在网络线程进入，业务逻辑统一经 enqueueWork 回主线程。
        PayloadRegistrar registrar = event.registrar(PROTOCOL_VERSION).executesOn(HandlerThread.NETWORK);

        // ===== C2S =====
        registerC2S(registrar, NetworkHandler.SCRIPT_FINISHED, C2SScriptFinishedPacket.class, C2SScriptFinishedPacket::new);
        registerC2S(registrar, NetworkHandler.PLAYBACK_STARTED, C2SPlaybackStartedPacket.class, C2SPlaybackStartedPacket::new);
        registerC2S(registrar, NetworkHandler.SCRIPT_PAUSE, C2SScriptPausePacket.class, C2SScriptPausePacket::new);
        registerC2S(registrar, NetworkHandler.SCRIPT_SAVED, C2SScriptSavedPacket.class, C2SScriptSavedPacket::new);
        registerC2S(registrar, NetworkHandler.CAMERA_CENTER_REQUEST, C2SCameraCenterRequestPacket.class, C2SCameraCenterRequestPacket::new);
        registerC2S(registrar, NetworkHandler.CAMERA_CENTER_POSITION, C2SCameraCenterPositionPacket.class, C2SCameraCenterPositionPacket::new);
        registerC2S(registrar, NetworkHandler.RESOLVE_ENTITY_SELECTOR, C2SResolveEntitySelectorPacket.class, C2SResolveEntitySelectorPacket::new);
        registerC2S(registrar, NetworkHandler.AUDIO_LISTENER, C2SAudioListenerPacket.class, C2SAudioListenerPacket::new);
        registerC2S(registrar, NetworkHandler.RULE_COMMAND, C2SRuleCommandPacket.class, C2SRuleCommandPacket::new);
        registerC2S(registrar, CAMERA_VIEW_C2S, C2SCameraViewPacket.class, C2SCameraViewPacket::new);
        registerC2S(registrar, NetworkHandler.SCRIPT_SEEK, C2SScriptSeekPacket.class, C2SScriptSeekPacket::new);
        registerC2S(registrar, NetworkHandler.SKIP_VOTE, C2SSkipVotePacket.class, C2SSkipVotePacket::new);

        // ===== S2C =====
        registerS2C(registrar, NetworkHandler.PLAY_SCRIPT, S2CPlayScriptPacket.class, S2CPlayScriptPacket::new);
        registerS2C(registrar, NetworkHandler.STOP_SCRIPT, S2CStopScriptPacket.class, S2CStopScriptPacket::new);
        registerS2C(registrar, NetworkHandler.SKIP_VOTE_UPDATE, S2CSkipVoteUpdatePacket.class, S2CSkipVoteUpdatePacket::new);
        registerS2C(registrar, NetworkHandler.SCRIPT_PAUSE_ACK, S2CScriptPauseAckPacket.class, S2CScriptPauseAckPacket::new);
        registerS2C(registrar, NetworkHandler.SCRIPT_RELOAD, S2CScriptReloadPacket.class, S2CScriptReloadPacket::new);
        registerS2C(registrar, NetworkHandler.RESOLVE_ENTITY_SELECTOR_RESULT, S2CResolveEntitySelectorResultPacket.class, S2CResolveEntitySelectorResultPacket::new);
        registerS2C(registrar, CAMERA_VIEW_S2C, S2CCameraViewPacket.class, S2CCameraViewPacket::new);
        registerS2C(registrar, NetworkHandler.DIMENSION_INFO, S2CDimensionInfoPacket.class, S2CDimensionInfoPacket::new);
        registerS2C(registrar, NetworkHandler.SCRIPT_SEEK_ACK, S2CScriptSeekAckPacket.class, S2CScriptSeekAckPacket::new);
        // 音频单侧包保持 optional：只有声明该通道的客户端才接收
        registerS2C(registrar.optional(), NetworkHandler.LEVEL_EVENT_AUDIO, S2CLevelEventAudioPacket.class, S2CLevelEventAudioPacket::new);
    }

    private static void registerC2S(PayloadRegistrar registrar, String packetId,
                                     Class<? extends CinematicC2SPacket> packetClass,
                                     Function<FriendlyByteBuf, ? extends CinematicC2SPacket> reader) {
        CustomPacketPayload.Type<NeoForgePayload> type = registerType(packetClass, packetId);
        registrar.playToServer(type, codec(type, reader), (payload, context) ->
                context.enqueueWork(() -> {
                    if (context.player() instanceof ServerPlayer sender) {
                        PacketGuard.handle("C2S", packetId, sender, () -> {
                            CinematicC2SPacket packet = (CinematicC2SPacket) payload.packet();
                            packet.handle(sender);
                        });
                    }
                }));
    }

    private static void registerS2C(PayloadRegistrar registrar, String packetId,
                                     Class<? extends CinematicS2CPacket> packetClass,
                                     Function<FriendlyByteBuf, ? extends CinematicS2CPacket> reader) {
        CustomPacketPayload.Type<NeoForgePayload> type = registerType(packetClass, packetId);
        registrar.playToClient(type, codec(type, reader), (payload, context) ->
                context.enqueueWork(() -> PacketGuard.handle("S2C", packetId, () -> {
                    CinematicS2CPacket packet = (CinematicS2CPacket) payload.packet();
                    packet.handle();
                })));
    }

    private static CustomPacketPayload.Type<NeoForgePayload> registerType(
            Class<? extends CinematicPacket> packetClass, String packetId) {
        CustomPacketPayload.Type<NeoForgePayload> type = new CustomPacketPayload.Type<>(
                ResourceLocation.fromNamespaceAndPath(ImmersiveCinematics.MOD_ID, packetId));
        TYPES.put(packetClass, type);
        return type;
    }

    private static <P extends CinematicPacket> StreamCodec<FriendlyByteBuf, NeoForgePayload> codec(
            CustomPacketPayload.Type<NeoForgePayload> type, Function<FriendlyByteBuf, P> reader) {
        return StreamCodec.of(
                (FriendlyByteBuf buf, NeoForgePayload payload) -> payload.packet().write(buf),
                (FriendlyByteBuf buf) -> new NeoForgePayload(type, reader.apply(buf)));
    }

    @Override
    public void sendToPlayer(ServerPlayer player, CinematicS2CPacket packet) {
        PacketDistributor.sendToPlayer(player, new NeoForgePayload(typeOf(packet), packet));
    }

    @Override
    public void sendToServer(CinematicC2SPacket packet) {
        PacketDistributor.sendToServer(new NeoForgePayload(typeOf(packet), packet));
    }

    private static CustomPacketPayload.Type<NeoForgePayload> typeOf(CinematicPacket packet) {
        CustomPacketPayload.Type<NeoForgePayload> type = TYPES.get(packet.getClass());
        if (type == null) {
            throw new IllegalArgumentException("Unknown cinematic packet: " + packet.getClass().getName());
        }
        return type;
    }

    private static final class NeoForgePayload implements CustomPacketPayload {
        private final CustomPacketPayload.Type<NeoForgePayload> type;
        private final CinematicPacket packet;

        private NeoForgePayload(CustomPacketPayload.Type<NeoForgePayload> type, CinematicPacket packet) {
            this.type = type;
            this.packet = packet;
        }

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return type;
        }

        private CinematicPacket packet() {
            return packet;
        }
    }
}
