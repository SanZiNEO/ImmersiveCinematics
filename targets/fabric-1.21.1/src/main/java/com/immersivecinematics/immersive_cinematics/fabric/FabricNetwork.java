package com.immersivecinematics.immersive_cinematics.fabric;

import com.immersivecinematics.immersive_cinematics.ImmersiveCinematics;
import com.immersivecinematics.immersive_cinematics.trigger.network.*;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * Fabric 网络桥接：1.21.1 的自定义 payload API。
 *
 * <p>C2S / S2C 的 payload 类型在 common init 注册；C2S 接收器在 common init 注册，
 * S2C 接收器由客户端入口 {@link #registerClientReceivers()} 注册（先于客户端进入世界）。
 * 包字节格式沿用共享层 {@link CinematicPacket} 的 {@code write} 与 {@code FriendlyByteBuf} 构造器，
 * 通道 ID 与 {@link NetworkHandler} 常量一一对应。</p>
 */
public final class FabricNetwork implements NetworkBridge {

    private static final Map<Class<?>, CustomPacketPayload.Type<CinematicPayload>> C2S_TYPES = new HashMap<>();
    private static final Map<Class<?>, CustomPacketPayload.Type<CinematicPayload>> S2C_TYPES = new HashMap<>();

    public static void init() {
        NetworkHandler.setBridge(new FabricNetwork());

        // ===== payload 类型 + C2S 接收器 =====
        registerC2S(NetworkHandler.SCRIPT_FINISHED, C2SScriptFinishedPacket.class, C2SScriptFinishedPacket::new);
        registerC2S(NetworkHandler.SKIP_VOTE, C2SSkipVotePacket.class, C2SSkipVotePacket::new);
        registerC2S(NetworkHandler.PLAYBACK_STARTED, C2SPlaybackStartedPacket.class, C2SPlaybackStartedPacket::new);
        registerC2S(NetworkHandler.SCRIPT_PAUSE, C2SScriptPausePacket.class, C2SScriptPausePacket::new);
        registerC2S(NetworkHandler.SCRIPT_SAVED, C2SScriptSavedPacket.class, C2SScriptSavedPacket::new);
        registerC2S(NetworkHandler.SCRIPT_SEEK, C2SScriptSeekPacket.class, C2SScriptSeekPacket::new);
        registerC2S(NetworkHandler.CAMERA_CENTER_REQUEST, C2SCameraCenterRequestPacket.class, C2SCameraCenterRequestPacket::new);
        registerC2S(NetworkHandler.CAMERA_CENTER_POSITION, C2SCameraCenterPositionPacket.class, C2SCameraCenterPositionPacket::new);
        registerC2S(NetworkHandler.AUDIO_LISTENER, C2SAudioListenerPacket.class, C2SAudioListenerPacket::new);
        registerC2S(NetworkHandler.RESOLVE_ENTITY_SELECTOR, C2SResolveEntitySelectorPacket.class, C2SResolveEntitySelectorPacket::new);
        registerC2S(NetworkHandler.RULE_COMMAND, C2SRuleCommandPacket.class, C2SRuleCommandPacket::new);
        registerC2S(NetworkHandler.CAMERA_VIEW, C2SCameraViewPacket.class, C2SCameraViewPacket::new);

        // ===== S2C 类型（接收器由客户端入口注册） =====
        registerS2C(NetworkHandler.PLAY_SCRIPT, S2CPlayScriptPacket.class, S2CPlayScriptPacket::new);
        registerS2C(NetworkHandler.STOP_SCRIPT, S2CStopScriptPacket.class, S2CStopScriptPacket::new);
        registerS2C(NetworkHandler.SKIP_VOTE_UPDATE, S2CSkipVoteUpdatePacket.class, S2CSkipVoteUpdatePacket::new);
        registerS2C(NetworkHandler.SCRIPT_PAUSE_ACK, S2CScriptPauseAckPacket.class, S2CScriptPauseAckPacket::new);
        registerS2C(NetworkHandler.SCRIPT_SEEK_ACK, S2CScriptSeekAckPacket.class, S2CScriptSeekAckPacket::new);
        registerS2C(NetworkHandler.SCRIPT_RELOAD, S2CScriptReloadPacket.class, S2CScriptReloadPacket::new);
        registerS2C(NetworkHandler.RESOLVE_ENTITY_SELECTOR_RESULT, S2CResolveEntitySelectorResultPacket.class, S2CResolveEntitySelectorResultPacket::new);
        registerS2C(NetworkHandler.CAMERA_VIEW, S2CCameraViewPacket.class, S2CCameraViewPacket::new);
        registerS2C(NetworkHandler.DIMENSION_INFO, S2CDimensionInfoPacket.class, S2CDimensionInfoPacket::new);
        registerS2C(NetworkHandler.LEVEL_EVENT_AUDIO, S2CLevelEventAudioPacket.class, S2CLevelEventAudioPacket::new);
    }

    /** 客户端入口调用：注册 S2C 全局接收器。只能从客户端侧加载。 */
    public static void registerClientReceivers() {
        registerClientReceiver(NetworkHandler.PLAY_SCRIPT, S2CPlayScriptPacket.class);
        registerClientReceiver(NetworkHandler.STOP_SCRIPT, S2CStopScriptPacket.class);
        registerClientReceiver(NetworkHandler.SKIP_VOTE_UPDATE, S2CSkipVoteUpdatePacket.class);
        registerClientReceiver(NetworkHandler.SCRIPT_PAUSE_ACK, S2CScriptPauseAckPacket.class);
        registerClientReceiver(NetworkHandler.SCRIPT_SEEK_ACK, S2CScriptSeekAckPacket.class);
        registerClientReceiver(NetworkHandler.SCRIPT_RELOAD, S2CScriptReloadPacket.class);
        registerClientReceiver(NetworkHandler.RESOLVE_ENTITY_SELECTOR_RESULT, S2CResolveEntitySelectorResultPacket.class);
        registerClientReceiver(NetworkHandler.CAMERA_VIEW, S2CCameraViewPacket.class);
        registerClientReceiver(NetworkHandler.DIMENSION_INFO, S2CDimensionInfoPacket.class);
        registerClientReceiver(NetworkHandler.LEVEL_EVENT_AUDIO, S2CLevelEventAudioPacket.class);
    }

    @Override
    public void sendToPlayer(ServerPlayer player, CinematicS2CPacket packet) {
        CustomPacketPayload.Type<CinematicPayload> type = S2C_TYPES.get(packet.getClass());
        if (type == null) {
            throw new IllegalArgumentException("Unknown cinematic packet: " + packet.getClass().getName());
        }
        // 仅声音包只有注册了接收端的客户端才能解析；旧客户端没有该频道时直接跳过，避免发送不可解析包
        if (packet instanceof S2CLevelEventAudioPacket && !ServerPlayNetworking.canSend(player, type)) {
            return;
        }
        ServerPlayNetworking.send(player, new CinematicPayload(type, packet));
    }

    @Override
    public void sendToServer(CinematicC2SPacket packet) {
        CustomPacketPayload.Type<CinematicPayload> type = C2S_TYPES.get(packet.getClass());
        if (type == null) {
            throw new IllegalArgumentException("Unknown cinematic packet: " + packet.getClass().getName());
        }
        ClientPlayNetworking.send(new CinematicPayload(type, packet));
    }

    private static <T extends CinematicC2SPacket> void registerC2S(String path, Class<T> packetClass,
                                                                   Function<FriendlyByteBuf, T> decoder) {
        CustomPacketPayload.Type<CinematicPayload> type = new CustomPacketPayload.Type<>(id(path));
        PayloadTypeRegistry.playC2S().register(type, codec(type, decoder));
        C2S_TYPES.put(packetClass, type);
        ServerPlayNetworking.registerGlobalReceiver(type, (payload, context) -> {
            T packet = packetClass.cast(payload.packet());
            ServerPlayer player = context.player();
            context.server().execute(() -> PacketGuard.handle("C2S", path, player, () -> packet.handle(player)));
        });
    }

    private static <T extends CinematicS2CPacket> void registerS2C(String path, Class<T> packetClass,
                                                                   Function<FriendlyByteBuf, T> decoder) {
        CustomPacketPayload.Type<CinematicPayload> type = new CustomPacketPayload.Type<>(id(path));
        PayloadTypeRegistry.playS2C().register(type, codec(type, decoder));
        S2C_TYPES.put(packetClass, type);
    }

    private static <T extends CinematicS2CPacket> void registerClientReceiver(String path, Class<T> packetClass) {
        CustomPacketPayload.Type<CinematicPayload> type = S2C_TYPES.get(packetClass);
        if (type == null) {
            throw new IllegalStateException("S2C payload type not registered: " + packetClass.getName());
        }
        ClientPlayNetworking.registerGlobalReceiver(type, (payload, context) -> {
            T packet = packetClass.cast(payload.packet());
            context.client().execute(() -> PacketGuard.handle("S2C", path, () -> packet.handle()));
        });
    }

    private static StreamCodec<RegistryFriendlyByteBuf, CinematicPayload> codec(
            CustomPacketPayload.Type<CinematicPayload> type,
            Function<FriendlyByteBuf, ? extends CinematicPacket> decoder) {
        return StreamCodec.of(
                (buf, payload) -> payload.packet().write(buf),
                buf -> new CinematicPayload(type, decoder.apply(buf)));
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(ImmersiveCinematics.MOD_ID, path);
    }

    /** 通用 payload 包装：按通道 Type 携带共享层 {@link CinematicPacket}，字节格式由包自身的 write 决定。 */
    private static final class CinematicPayload implements CustomPacketPayload {

        private final CustomPacketPayload.Type<CinematicPayload> type;
        private final CinematicPacket packet;

        private CinematicPayload(CustomPacketPayload.Type<CinematicPayload> type, CinematicPacket packet) {
            this.type = type;
            this.packet = packet;
        }

        private CinematicPacket packet() {
            return packet;
        }

        @Override
        public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
            return type;
        }
    }
}
