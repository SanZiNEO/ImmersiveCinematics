package com.immersivecinematics.immersive_cinematics.trigger.network;

import com.immersivecinematics.immersive_cinematics.trigger.client.ClientEntitySelectorCache;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.PacketBuffer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * 服务端 → 客户端：实体选择器解析结果（UUID 列表）。
 */
public class S2CResolveEntitySelectorResultPacket implements CinematicS2CPacket {

    private static final int MAX_UUIDS = 64;

    private int requestId;
    private boolean success;
    private String error;
    private List<UUID> uuids;

    /** 1.12.2 反序列化用（SimpleNetworkWrapper 反射创建）。 */
    public S2CResolveEntitySelectorResultPacket() {
    }

    public S2CResolveEntitySelectorResultPacket(int requestId, boolean success, String error, List<UUID> uuids) {
        this.requestId = requestId;
        this.success = success;
        this.error = error != null ? error : "";
        this.uuids = uuids != null ? uuids : Collections.<UUID>emptyList();
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        PacketBuffer pb = new PacketBuffer(buf);
        this.requestId = pb.readInt();
        this.success = pb.readBoolean();
        this.error = pb.readString(512);
        int size = pb.readInt();
        if (size < 0 || size > MAX_UUIDS) {
            throw new IllegalArgumentException("invalid uuid count: " + size);
        }
        List<UUID> list = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            list.add(pb.readUniqueId());
        }
        this.uuids = list;
    }

    @Override
    public void toBytes(ByteBuf buf) {
        PacketBuffer pb = new PacketBuffer(buf);
        pb.writeInt(requestId);
        pb.writeBoolean(success);
        String err = error != null ? error : "";
        if (err.length() > 512) {
            throw new IllegalArgumentException("error string too long: " + err.length() + " > 512");
        }
        pb.writeString(err);
        pb.writeInt(uuids.size());
        for (UUID uuid : uuids) {
            pb.writeUniqueId(uuid);
        }
    }

    @Override
    public void handle() {
        ClientEntitySelectorCache.onResult(requestId, success, error, uuids);
    }
}
