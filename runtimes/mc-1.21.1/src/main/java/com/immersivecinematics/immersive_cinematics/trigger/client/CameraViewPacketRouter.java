package com.immersivecinematics.immersive_cinematics.trigger.client;

import com.immersivecinematics.immersive_cinematics.Config;
import com.immersivecinematics.immersive_cinematics.client.dimension.DimensionView;
import com.immersivecinematics.immersive_cinematics.client.dimension.DimensionViews;
import com.immersivecinematics.immersive_cinematics.mixin.ClientPacketListenerAccessor;
import com.immersivecinematics.immersive_cinematics.mixin.MinecraftAccessor;
import com.immersivecinematics.immersive_cinematics.trigger.network.S2CCameraViewPacket;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import com.immersivecinematics.immersive_cinematics.util.FatalErrors;
import io.netty.buffer.Unpooled;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.GameProtocols;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

/**
 * 跨维度视图数据包路由（客户端主线程）：把带维度标签的原版 PLAY 包送进目标 {@code ClientLevel}。
 *
 * 流程：按维度取 {@link DimensionView} → 临时把全局 {@code Minecraft.level} / {@code levelRenderer}
 * 与 {@code ClientPacketListener.level} 指向目标视图 → 用原版协议表重建包并交给原版处理器 →
 * 立刻排空目标世界的光照更新队列 → finally 还原三个全局引用。
 *
 * 失败（目标视图不可用 / 包 id 非法 / 原版处理器异常）只丢弃本包并限频记录，绝不崩溃客户端；
 * 玩家本体所在世界与主画面渲染器在 finally 中无条件还原。
 */
public final class CameraViewPacketRouter {

    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/CameraView");
    private static final long FAIL_LOG_INTERVAL_MS = 5000L;

    /** 已记录过「目标视图不可用」的维度（每个维度只记一次，避免逐包刷屏）。 */
    private static final Set<String> DROPPED_DIMENSIONS = new HashSet<>();

    /** PLAY 客户端原版包 id 集合（1.21.1 协议表；未知 id 单独限频记录）。 */
    private static final Set<Integer> CLIENTBOUND_PACKET_IDS = new HashSet<>();

    static {
        GameProtocols.CLIENTBOUND_TEMPLATE.listPackets((type, id) -> CLIENTBOUND_PACKET_IDS.add(id));
    }

    /** 当前连接的 PLAY 客户端协议绑定缓存（按连接 / RegistryAccess 身份失效）。 */
    private static ClientPacketListener cachedConnection;
    private static RegistryAccess cachedRegistryAccess;
    private static ProtocolInfo<ClientGamePacketListener> cachedClientbound;

    private CameraViewPacketRouter() {}

    /** 由 {@link S2CCameraViewPacket#handle()} 调用（客户端主线程）。 */
    public static void handle(S2CCameraViewPacket packet) {
        Minecraft mc = Minecraft.getInstance();
        ClientPacketListener connection = mc.getConnection();
        if (mc.level == null || connection == null) {
            return;
        }
        String dimension = packet.dimension().toString();
        DimensionView view = DimensionViews.acquire(mc, dimension);
        if (view == null || view.isMain()) {
            if (Config.debugLogging && DROPPED_DIMENSIONS.add(dimension)) {
                LOGGER.info("[camera-view] 丢弃数据包：目标视图不可用（维度 {}，视图 {}）",
                        dimension, packet.viewId());
            }
            return;
        }
        ClientLevel target = view.level();
        LevelRenderer targetRenderer = view.renderer();
        if (target == null || targetRenderer == null) {
            return;
        }
        ClientPacketListenerAccessor accessor = (ClientPacketListenerAccessor) connection;
        ClientLevel previousLevel = mc.level;
        LevelRenderer previousRenderer = mc.levelRenderer;
        ClientLevel previousListenerLevel = accessor.ic$getLevel();
        try {
            mc.level = target;
            ((MinecraftAccessor) mc).ic$setLevelRenderer(targetRenderer);
            accessor.ic$setLevel(target);
            int vanillaId = packet.vanillaPacketId();
            if (!CLIENTBOUND_PACKET_IDS.contains(vanillaId)) {
                ErrorLog.logRateLimited("CameraView", "route-id:" + vanillaId, FAIL_LOG_INTERVAL_MS,
                        "跨维度视图数据包的原版包 id 未注册（id " + vanillaId
                                + "，维度 " + dimension + "）：本包已丢弃");
                return;
            }
            ProtocolInfo<ClientGamePacketListener> protocol = clientboundProtocol(connection);
            FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer(5 + packet.payload().length));
            try {
                buf.writeVarInt(vanillaId);
                buf.writeBytes(packet.payload());
                Packet<? super ClientGamePacketListener> decoded = protocol.codec().decode(buf);
                if (buf.isReadable()) {
                    throw new IOException("跨维度视图数据包解码后仍有 " + buf.readableBytes()
                            + " 字节未消费（原版包 id " + vanillaId + "）");
                }
                @SuppressWarnings("unchecked")
                Packet<ClientGamePacketListener> gamePacket = (Packet<ClientGamePacketListener>) decoded;
                gamePacket.handle(connection);
            } finally {
                buf.release();
            }
            // 区块包只入队光照更新；在全局仍指向目标视图时排空，脏区块才会落到目标渲染器
            target.pollLightUpdates();
        } catch (Throwable t) {
            FatalErrors.rethrowIfFatal(t);
            ErrorLog.logRateLimited("CameraView", "route-fail:" + dimension, FAIL_LOG_INTERVAL_MS,
                    "跨维度视图数据包处理失败（维度 " + dimension + "，原版包 id "
                            + packet.vanillaPacketId() + "）：本包已丢弃，主画面继续", t);
        } finally {
            accessor.ic$setLevel(previousListenerLevel);
            mc.level = previousLevel;
            ((MinecraftAccessor) mc).ic$setLevelRenderer(previousRenderer);
        }
    }

    /** 取（并缓存）当前连接的 PLAY 客户端协议绑定：解码走原版协议 codec（输入含包 id 前缀）。 */
    private static ProtocolInfo<ClientGamePacketListener> clientboundProtocol(ClientPacketListener connection) {
        RegistryAccess registryAccess = connection.registryAccess();
        if (cachedClientbound == null || cachedConnection != connection || cachedRegistryAccess != registryAccess) {
            cachedConnection = connection;
            cachedRegistryAccess = registryAccess;
            cachedClientbound = GameProtocols.CLIENTBOUND_TEMPLATE.bind(
                    buf -> new RegistryFriendlyByteBuf(buf, registryAccess));
        }
        return cachedClientbound;
    }
}
