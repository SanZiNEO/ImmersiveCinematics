package com.immersivecinematics.immersive_cinematics.trigger.client;

import com.immersivecinematics.immersive_cinematics.Config;
import com.immersivecinematics.immersive_cinematics.client.dimension.DimensionView;
import com.immersivecinematics.immersive_cinematics.client.dimension.DimensionViews;
import com.immersivecinematics.immersive_cinematics.trigger.network.S2CCameraViewPacket;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import com.immersivecinematics.immersive_cinematics.util.FatalErrors;
import io.netty.buffer.Unpooled;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.network.EnumConnectionState;
import net.minecraft.network.EnumPacketDirection;
import net.minecraft.network.Packet;
import net.minecraft.network.PacketBuffer;
import net.minecraft.network.play.INetHandlerPlayClient;
import net.minecraftforge.fml.relauncher.ReflectionHelper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.HashSet;
import java.util.Set;

/**
 * 跨维度视图数据包路由（客户端主线程）：把带维度标签的原版 PLAY 包送进目标 {@code WorldClient}。
 *
 * 流程：按维度取 {@link DimensionView} → 临时把全局 {@code Minecraft.world} / {@code renderGlobal}
 * 与 {@code NetHandlerPlayClient.world} 指向目标视图 → 用 1.12.2 原版 PLAY 包表重建包并交给原版处理器 →
 * finally 还原三个全局引用。
 *
 * 1.12.2 适配：原版协议绑定没有 1.21 的 {@code ProtocolInfo}，按包 id 从
 * {@code EnumConnectionState.PLAY.getPacket(CLIENTBOUND, id)} 实例化并 {@code readPacketData}；
 * 区块数据在 {@code SPacketChunkData} 处理内同步写入目标 WorldClient（无 1.21 的延迟光照队列）。
 * {@code NetHandlerPlayClient.world} 在 1.12 为私有字段，用 Forge {@link ReflectionHelper} 按
 * MCP / SRG 双名存取（开发与生产环境均可用）。
 *
 * 失败（目标视图不可用 / 包 id 非法 / 原版处理器异常）只丢弃本包并限频记录，绝不崩溃客户端；
 * 玩家本体所在世界与主画面渲染器在 finally 中无条件还原。
 */
public final class CameraViewPacketRouter {

    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/CameraView");
    private static final long FAIL_LOG_INTERVAL_MS = 5000L;

    /** 已记录过「目标视图不可用」的维度（每个维度只记一次，避免逐包刷屏）。 */
    private static final Set<String> DROPPED_DIMENSIONS = new HashSet<>();

    /** {@code NetHandlerPlayClient.world}（1.12.2 私有字段；MCP 名 world，SRG 名 field_147300_g）。 */
    private static final Field LISTENER_WORLD_FIELD = findListenerWorldField();

    private CameraViewPacketRouter() {}

    /** 由 {@link S2CCameraViewPacket#handle()} 调用（客户端主线程，网络层已切主线程）。 */
    public static void handle(S2CCameraViewPacket packet) {
        Minecraft mc = Minecraft.getMinecraft();
        NetHandlerPlayClient connection = mc.getConnection();
        if (mc.world == null || connection == null) {
            return;
        }
        String dimension = DimensionViews.dimensionIdString(packet.dimension());
        DimensionView view = DimensionViews.acquire(mc, dimension);
        if (view == null || view.isMain()) {
            if (Config.debugLogging && DROPPED_DIMENSIONS.add(dimension)) {
                LOGGER.info("[camera-view] 丢弃数据包：目标视图不可用（维度 {}，视图 {}）",
                        dimension, packet.viewId());
            }
            return;
        }
        WorldClient target = view.level();
        RenderGlobal targetRenderer = view.renderer();
        if (target == null || targetRenderer == null) {
            return;
        }
        WorldClient previousLevel = mc.world;
        RenderGlobal previousRenderer = mc.renderGlobal;
        WorldClient previousListenerLevel = getListenerWorld(connection);
        try {
            mc.world = target;
            mc.renderGlobal = targetRenderer;
            setListenerWorld(connection, target);
            int vanillaId = packet.vanillaPacketId();
            Packet<?> decoded;
            try {
                decoded = EnumConnectionState.PLAY.getPacket(EnumPacketDirection.CLIENTBOUND, vanillaId);
            } catch (IllegalAccessException | InstantiationException e) {
                throw new IOException("跨维度视图数据包原版包实例化失败（原版包 id " + vanillaId + "）", e);
            }
            if (decoded == null) {
                ErrorLog.logRateLimited("CameraView", "route-id:" + vanillaId, FAIL_LOG_INTERVAL_MS,
                        "跨维度视图数据包的原版包 id 未注册（id " + vanillaId
                                + "，维度 " + dimension + "）：本包已丢弃");
                return;
            }
            PacketBuffer buf = new PacketBuffer(Unpooled.wrappedBuffer(packet.payload()));
            try {
                decoded.readPacketData(buf);
                if (buf.isReadable()) {
                    throw new IOException("跨维度视图数据包解码后仍有 " + buf.readableBytes()
                            + " 字节未消费（原版包 id " + vanillaId + "）");
                }
                @SuppressWarnings("unchecked")
                Packet<INetHandlerPlayClient> gamePacket = (Packet<INetHandlerPlayClient>) decoded;
                gamePacket.processPacket(connection);
            } finally {
                buf.release();
            }
        } catch (Throwable t) {
            FatalErrors.rethrowIfFatal(t);
            ErrorLog.logRateLimited("CameraView", "route-fail:" + dimension, FAIL_LOG_INTERVAL_MS,
                    "跨维度视图数据包处理失败（维度 " + dimension + "，原版包 id "
                            + packet.vanillaPacketId() + "）：本包已丢弃，主画面继续", t);
        } finally {
            setListenerWorld(connection, previousListenerLevel);
            mc.world = previousLevel;
            mc.renderGlobal = previousRenderer;
        }
    }

    private static Field findListenerWorldField() {
        try {
            return ReflectionHelper.findField(NetHandlerPlayClient.class, "world", "field_147300_g");
        } catch (Throwable t) {
            LOGGER.warn("[camera-view] NetHandlerPlayClient.world 字段不可用，跨维度数据包可能落到主视图：{}",
                    t.toString());
            return null;
        }
    }

    private static WorldClient getListenerWorld(NetHandlerPlayClient connection) {
        Field field = LISTENER_WORLD_FIELD;
        if (field == null) {
            return null;
        }
        try {
            return (WorldClient) field.get(connection);
        } catch (Throwable t) {
            FatalErrors.rethrowIfFatal(t);
            return null;
        }
    }

    private static void setListenerWorld(NetHandlerPlayClient connection, WorldClient world) {
        Field field = LISTENER_WORLD_FIELD;
        if (field == null) {
            return;
        }
        try {
            field.set(connection, world);
        } catch (Throwable t) {
            FatalErrors.rethrowIfFatal(t);
            LOGGER.warn("[camera-view] 切换 NetHandlerPlayClient.world 失败，跨维度数据包可能落到错误世界：{}",
                    t.toString());
        }
    }
}
