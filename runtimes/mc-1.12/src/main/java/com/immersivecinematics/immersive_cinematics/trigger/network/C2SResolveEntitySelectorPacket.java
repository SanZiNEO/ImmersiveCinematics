package com.immersivecinematics.immersive_cinematics.trigger.network;

import com.immersivecinematics.immersive_cinematics.trigger.server.EntitySelectorResolver;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraftforge.fml.common.network.ByteBufUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * 客户端 → 服务端：请求用原版实体选择器（含 nbt=）解析实体。
 */
public class C2SResolveEntitySelectorPacket implements CinematicC2SPacket {

    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/EntitySelector");

    /** 选择器字符串最大长度（与 1.21 版 {@code readUtf/writeUtf(512)} 同口径）。 */
    private static final int MAX_SELECTOR_LENGTH = 512;

    private int requestId;
    private String selector;
    private double x;
    private double y;
    private double z;

    /** Forge 反序列化构造器（{@code FMLIndexedMessageToMessageCodec} 反射实例化时使用）。 */
    public C2SResolveEntitySelectorPacket() {}

    public C2SResolveEntitySelectorPacket(int requestId, String selector, double x, double y, double z) {
        this.requestId = requestId;
        this.selector = selector != null ? selector : "";
        this.x = x;
        this.y = y;
        this.z = z;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        this.requestId = buf.readInt();
        String raw = ByteBufUtils.readUTF8String(buf);
        if (raw.length() > MAX_SELECTOR_LENGTH) {
            throw new IllegalArgumentException("selector too long: " + raw.length());
        }
        this.selector = raw;
        this.x = buf.readDouble();
        this.y = buf.readDouble();
        this.z = buf.readDouble();
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeInt(requestId);
        String out = selector == null ? "" : selector;
        if (out.length() > MAX_SELECTOR_LENGTH) {
            out = out.substring(0, MAX_SELECTOR_LENGTH);
        }
        ByteBufUtils.writeUTF8String(buf, out);
        buf.writeDouble(x);
        buf.writeDouble(y);
        buf.writeDouble(z);
    }

    @Override
    public void handle(EntityPlayerMP player) {
        try {
            List<UUID> uuids = EntitySelectorResolver.resolve(player, selector, x, y, z);
            NetworkHandler.sendToPlayer(player, new S2CResolveEntitySelectorResultPacket(requestId, true, "", uuids));
        } catch (Exception e) {
            String message = e.getMessage();
            if (message == null || message.isEmpty()) {
                message = e.getClass().getSimpleName();
            }
            LOGGER.warn("实体选择器解析失败 player={} selector='{}': {}", player.getName(), selector, message);
            NetworkHandler.sendToPlayer(player,
                    new S2CResolveEntitySelectorResultPacket(requestId, false, message, Collections.<UUID>emptyList()));
        }
    }
}
