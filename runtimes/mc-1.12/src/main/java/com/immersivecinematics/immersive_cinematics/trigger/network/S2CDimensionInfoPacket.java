package com.immersivecinematics.immersive_cinematics.trigger.network;

import com.immersivecinematics.immersive_cinematics.client.dimension.DimensionViews;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.PacketBuffer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.DimensionType;
import net.minecraft.world.WorldServer;

import java.util.HashMap;
import java.util.Map;

/**
 * 维度元数据（S2C）：维度 id → 维度类型 id。
 *
 * 客户端创建目标维度 {@code WorldClient} 时需要维度类型（天空 / 光照 / 坐标缩放）；
 * 原版只下发玩家当前维度的类型，跨维度视图必须由服务端补一份。玩家加入时整表下发一次，
 * 客户端写入 {@link DimensionViews#registerDimensionType}（并发 map，网络线程安全）。
 *
 * <p>1.12.2 维度 / 类型以数字 id 标识：统一映射为 {@code minecraft:overworld / the_nether / the_end}
 * 或 {@code dim:<数字id>}，与 {@link DimensionViews} 的字符串口径一致。</p>
 */
public class S2CDimensionInfoPacket implements CinematicS2CPacket {

    private Map<ResourceLocation, ResourceLocation> dimensionToType;

    /** 1.12.2 反序列化用（SimpleNetworkWrapper 反射创建）。 */
    public S2CDimensionInfoPacket() {
    }

    public S2CDimensionInfoPacket(Map<ResourceLocation, ResourceLocation> dimensionToType) {
        this.dimensionToType = dimensionToType;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        PacketBuffer pb = new PacketBuffer(buf);
        int count = pb.readVarInt();
        Map<ResourceLocation, ResourceLocation> map = new HashMap<>(Math.max(4, count));
        for (int i = 0; i < count; i++) {
            ResourceLocation dimension = pb.readResourceLocation();
            ResourceLocation type = pb.readResourceLocation();
            map.put(dimension, type);
        }
        this.dimensionToType = map;
    }

    @Override
    public void toBytes(ByteBuf buf) {
        PacketBuffer pb = new PacketBuffer(buf);
        pb.writeVarInt(dimensionToType.size());
        for (Map.Entry<ResourceLocation, ResourceLocation> entry : dimensionToType.entrySet()) {
            pb.writeResourceLocation(entry.getKey());
            pb.writeResourceLocation(entry.getValue());
        }
    }

    @Override
    public void handle() {
        for (Map.Entry<ResourceLocation, ResourceLocation> entry : dimensionToType.entrySet()) {
            DimensionViews.registerDimensionType(entry.getKey(), entry.getValue());
        }
    }

    /** 汇总服务端全部维度的 id → 类型，发给单个玩家（玩家加入时调用一次）。 */
    public static void send(EntityPlayerMP player, MinecraftServer server) {
        if (player == null || server == null) {
            return;
        }
        Map<ResourceLocation, ResourceLocation> map = new HashMap<>();
        WorldServer[] worlds = server.worlds;
        if (worlds != null) {
            for (WorldServer level : worlds) {
                if (level == null) {
                    continue;
                }
                ResourceLocation dimension = dimensionLocation(level.provider.getDimension());
                DimensionType type = level.provider.getDimensionType();
                ResourceLocation typeLocation = type != null ? dimensionLocation(type.getId()) : dimension;
                map.put(dimension, typeLocation);
            }
        }
        NetworkHandler.sendToPlayer(player, new S2CDimensionInfoPacket(map));
    }

    /**
     * 1.12.2 维度 / 类型数字 id → 字符串维度 id：原版三维沿用固定名称，其余用 {@code dim:<数字id>}。
     */
    private static ResourceLocation dimensionLocation(int id) {
        if (id == 0) {
            return new ResourceLocation("minecraft", "overworld");
        }
        if (id == -1) {
            return new ResourceLocation("minecraft", "the_nether");
        }
        if (id == 1) {
            return new ResourceLocation("minecraft", "the_end");
        }
        return new ResourceLocation("dim", Integer.toString(id));
    }

    public Map<ResourceLocation, ResourceLocation> dimensionToType() {
        return dimensionToType;
    }
}
