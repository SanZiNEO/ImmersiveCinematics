package com.immersivecinematics.immersive_cinematics.trigger.network;

import com.immersivecinematics.immersive_cinematics.ModMetadata;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import com.immersivecinematics.immersive_cinematics.util.FatalErrors;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.NetHandlerPlayServer;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.common.network.NetworkRegistry;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;
import net.minecraftforge.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import net.minecraftforge.fml.relauncher.Side;

/**
 * 网络层：1.12.2 Forge {@link SimpleNetworkWrapper} 通道注册、派发与发送入口。
 * 由 {@link NetworkBridge} 隔离实际发送实现，包 ID 常量供平台注册时使用。
 *
 * <p>1.12.2 适配：所有包（C2S / S2C）共用一条 {@code SimpleNetworkWrapper} 通道，按注册序号（discriminator）
 * 区分；{@link #init()} 在两端都执行同一份注册清单，C2S handler 挂在 {@code Side.SERVER}、S2C handler 挂在
 * {@code Side.CLIENT}。{@code SimpleNetworkWrapper} 在 Netty 线程回调，本类统一用
 * {@code MinecraftServer#addScheduledTask} / {@code Minecraft#addScheduledTask} 切回各自主线程后再进
 * {@link PacketGuard}。注册在首次客户端/服务端 tick 幂等完成（主类 preInit 也可直接调用 {@link #init()}）。</p>
 */
@Mod.EventBusSubscriber(modid = ModMetadata.MOD_ID)
public final class NetworkHandler {

    // ===== 包 ID（平台注册用）=====

    public static final String PLAY_SCRIPT = "play_script";
    public static final String STOP_SCRIPT = "stop_script";
    public static final String SKIP_VOTE_UPDATE = "skip_vote_update";
    public static final String SCRIPT_PAUSE_ACK = "script_pause_ack";
    public static final String SCRIPT_SEEK_ACK = "script_seek_ack";
    public static final String SCRIPT_RELOAD = "script_reload";
    public static final String RESOLVE_ENTITY_SELECTOR = "resolve_entity_selector";
    public static final String RESOLVE_ENTITY_SELECTOR_RESULT = "resolve_entity_selector_result";

    public static final String SCRIPT_FINISHED = "script_finished";
    public static final String SKIP_VOTE = "skip_vote";
    public static final String PLAYBACK_STARTED = "playback_started";
    public static final String SCRIPT_PAUSE = "script_pause";
    public static final String SCRIPT_SEEK = "script_seek";
    public static final String SCRIPT_SAVED = "script_saved";
    public static final String CAMERA_CENTER_REQUEST = "camera_center_request";
    public static final String CAMERA_CENTER_POSITION = "camera_center_position";
    public static final String AUDIO_LISTENER = "audio_listener";
    public static final String LEVEL_EVENT_AUDIO = "level_event_audio";
    public static final String RULE_COMMAND = "rule_command";
    public static final String CAMERA_VIEW = "camera_view";
    public static final String DIMENSION_INFO = "dimension_info";

    /** 1.12.2 网络通道名（SimpleNetworkWrapper 单通道，所有包共用一个通道）。 */
    public static final String CHANNEL_NAME = ModMetadata.MOD_ID;

    private static final long SEND_LOG_INTERVAL_MS = 5000L;

    /** 所有包共用的派发处理器：按消息实现的接口区分 C2S / S2C。 */
    private static final IMessageHandler<CinematicPacket, IMessage> PACKET_HANDLER = new PacketHandler();

    private static volatile SimpleNetworkWrapper channel;
    private static volatile NetworkBridge bridge;

    private NetworkHandler() {}

    /**
     * 注册 1.12.2 网络通道与全部消息（幂等；客户端/服务端都执行）。
     * 同一份清单保证两端 discriminator 序号一致；新增包只追加在末尾，不插队改序。
     */
    public static synchronized void init() {
        if (channel != null) return;
        SimpleNetworkWrapper ch = NetworkRegistry.INSTANCE.newSimpleChannel(CHANNEL_NAME);

        // ===== C2S =====
        register(ch, 0, C2SScriptFinishedPacket.class, Side.SERVER);
        register(ch, 1, C2SPlaybackStartedPacket.class, Side.SERVER);
        register(ch, 2, C2SScriptPausePacket.class, Side.SERVER);
        register(ch, 3, C2SScriptSavedPacket.class, Side.SERVER);
        register(ch, 4, C2SCameraCenterRequestPacket.class, Side.SERVER);
        register(ch, 5, C2SCameraCenterPositionPacket.class, Side.SERVER);
        register(ch, 6, C2SResolveEntitySelectorPacket.class, Side.SERVER);

        // ===== S2C =====
        register(ch, 7, S2CPlayScriptPacket.class, Side.CLIENT);
        register(ch, 8, S2CStopScriptPacket.class, Side.CLIENT);
        register(ch, 9, S2CSkipVoteUpdatePacket.class, Side.CLIENT);
        register(ch, 10, S2CScriptPauseAckPacket.class, Side.CLIENT);
        register(ch, 11, S2CScriptReloadPacket.class, Side.CLIENT);
        register(ch, 12, S2CResolveEntitySelectorResultPacket.class, Side.CLIENT);

        // 追加在最后：新增包只占新 ID，不插队改序
        register(ch, 13, C2SAudioListenerPacket.class, Side.SERVER);
        register(ch, 14, C2SRuleCommandPacket.class, Side.SERVER);
        // 跨维度视图：C2S / S2C 两个不同包，各自独立序号
        register(ch, 15, C2SCameraViewPacket.class, Side.SERVER);
        register(ch, 16, S2CCameraViewPacket.class, Side.CLIENT);
        register(ch, 17, S2CDimensionInfoPacket.class, Side.CLIENT);
        // seek 协议同样追加在最后，不改变既有包 ID
        register(ch, 18, C2SScriptSeekPacket.class, Side.SERVER);
        register(ch, 19, S2CScriptSeekAckPacket.class, Side.CLIENT);
        // 跳过投票同样追加在最后，不改变既有包 ID
        register(ch, 20, C2SSkipVotePacket.class, Side.SERVER);
        // 音频单侧包同样追加在最后，不改变既有包 ID
        register(ch, 21, S2CLevelEventAudioPacket.class, Side.CLIENT);

        channel = ch;
        setBridge(new ForgeBridge());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void register(SimpleNetworkWrapper ch, int id,
                                 Class<? extends CinematicPacket> packetType, Side side) {
        ch.registerMessage((IMessageHandler) PACKET_HANDLER, (Class) packetType, id, side);
    }

    /** 平台在 common init 前注入实际实现；未注入时所有发送静默丢弃。 */
    public static void setBridge(NetworkBridge b) {
        bridge = b;
    }

    /** 发给单个玩家；bridge 为空（平台未注入）时静默丢弃。 */
    public static void sendToPlayer(EntityPlayerMP player, CinematicS2CPacket packet) {
        if (bridge == null) return;
        try {
            bridge.sendToPlayer(player, packet);
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            String name = packet != null ? packet.getClass().getSimpleName() : "null";
            ErrorLog.logRateLimited("Net", "send:S2C:" + name, SEND_LOG_INTERVAL_MS,
                    "发送 S2C 包失败（包: " + name + "，玩家: "
                            + (player != null ? player.getGameProfile().getName() + "/" + player.getUniqueID() : "null")
                            + "）：该包已丢弃，播放继续", e);
        }
    }

    /** 发给服务端；bridge 为空（客户端未注入）时静默丢弃。 */
    public static void sendToServer(CinematicC2SPacket packet) {
        if (bridge == null) return;
        try {
            bridge.sendToServer(packet);
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            String name = packet != null ? packet.getClass().getSimpleName() : "null";
            ErrorLog.logRateLimited("Net", "send:C2S:" + name, SEND_LOG_INTERVAL_MS,
                    "发送 C2S 包失败（包: " + name + "，方向: C2S）：该包已丢弃，播放继续", e);
        }
    }

    /**
     * 客户端 → 服务端：脚本 seek（内容时间线重定位）。走 {@link CinematicC2SPacket} 统一入口，
     * bridge 未注入（单人/专用服务端）时静默丢弃。
     */
    public static void sendScriptSeekToServer(String scriptId, String instanceId, double targetSeconds,
                                              String refId) {
        sendToServer(new C2SScriptSeekPacket(scriptId, instanceId, targetSeconds, refId));
    }

    /** 服务端 → 客户端：seek 回执（空 refId = 无握手，直接不发送）。 */
    public static void sendScriptSeekAck(EntityPlayerMP player, String refId) {
        if (player == null || refId == null || refId.isEmpty()) return;
        sendToPlayer(player, new S2CScriptSeekAckPacket(refId));
    }

    /** 首次客户端 tick 兜底完成注册（主类 preInit 已调用 {@link #init()} 时直接短路）。 */
    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END || channel != null) return;
        init();
    }

    /** 首次服务端 tick 兜底完成注册（主类 preInit 已调用 {@link #init()} 时直接短路）。 */
    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || channel != null) return;
        init();
    }

    /** 1.12.2 Forge 发送实现：C2S 走 {@code sendToServer}，S2C 走 {@code sendTo(player)}。 */
    private static final class ForgeBridge implements NetworkBridge {

        @Override
        public void sendToPlayer(EntityPlayerMP player, CinematicS2CPacket packet) {
            if (player == null || packet == null) return;
            SimpleNetworkWrapper ch = channel;
            if (ch == null) throw new IllegalStateException("网络通道尚未初始化");
            ch.sendTo(packet, player);
        }

        @Override
        public void sendToServer(CinematicC2SPacket packet) {
            if (packet == null) return;
            // 专用服务端没有客户端连接侧，直接丢弃（与 bridge 未注入同口径）
            if (FMLCommonHandler.instance().getSide() != Side.CLIENT) return;
            SimpleNetworkWrapper ch = channel;
            if (ch == null) throw new IllegalStateException("网络通道尚未初始化");
            ch.sendToServer(packet);
        }
    }

    /** SimpleNetworkWrapper 的 IMessageHandler：Netty 线程回调，切回主线程后交给 PacketGuard。 */
    private static final class PacketHandler implements IMessageHandler<CinematicPacket, IMessage> {

        @Override
        public IMessage onMessage(CinematicPacket message, MessageContext ctx) {
            if (message instanceof CinematicC2SPacket) {
                if (ctx.side != Side.SERVER || !(ctx.netHandler instanceof NetHandlerPlayServer)) return null;
                final EntityPlayerMP player = ((NetHandlerPlayServer) ctx.netHandler).player;
                if (player == null) return null;
                final CinematicC2SPacket packet = (CinematicC2SPacket) message;
                final String name = message.getClass().getSimpleName();
                Runnable work = () -> PacketGuard.handle("C2S", name, player, () -> packet.handle(player));
                MinecraftServer server = player.server;
                if (server != null) {
                    server.addScheduledTask(work);
                } else {
                    work.run();
                }
                return null;
            }
            if (message instanceof CinematicS2CPacket) {
                if (ctx.side != Side.CLIENT) return null;
                final CinematicS2CPacket packet = (CinematicS2CPacket) message;
                final String name = message.getClass().getSimpleName();
                Minecraft.getMinecraft().addScheduledTask(
                        () -> PacketGuard.handle("S2C", name, () -> packet.handle()));
                return null;
            }
            return null;
        }
    }
}
