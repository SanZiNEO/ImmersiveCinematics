package com.immersivecinematics.immersive_cinematics.util;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.WorldServer;
import net.minecraft.world.gen.structure.MapGenStructureData;
import net.minecraft.world.storage.MapStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.Nullable;
import java.util.Locale;

/**
 * 结构定位工具 — 返回结构的几何中心（bounding box 中心）。
 *
 * 只在已生成 / 已加载区域附近查找：1.12.2 没有 {@code StructureManager} 的按 chunk 结构引用表，
 * 改为读取各 {@code MapGenStructure} 写入世界 per-world 存储的 {@link MapGenStructureData}
 * （与结构生成同源，包含已生成结构的 bounding box），在中心半径内选最近的结构并返回其几何中心。
 *
 * 不使用原版 {@code WorldServer#findNearestStructure}（/locate 同源）：它是网格环序 + 环内固定顺序命中，
 * 可能选到更远的未加载区域结构（相机飞到远处），且会强制加载 chunk。这里只读已生成数据。
 * 命中后取结构 bounding box 的几何中心作为注视 / 相对基准。
 * 服务端播放推送（CinematicCommand）与客户端编辑器预览（CameraTrackPlayer）共用此实现。
 *
 * 1.12.2 适配：现代结构 id 按结构族映射到 1.12 的 {@code MapGenStructure} 数据名
 * （Village / Stronghold / Mineshaft / Temple / Monument / Mansion / Fortress / EndCity）。
 */
public final class StructureLocator {

    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/StructureLocator");
    private static final int CHUNK_SIZE = 16;

    private StructureLocator() {}

    /**
     * 以 center 为圆心、radius 区块半径内查找匹配的结构并返回其 bounding box 中心。
     * 只在已生成数据中查找：玩家不在结构附近时找不到（返回 null，调用方按空片段处理）。
     *
     * @param level       服务端世界（客户端编辑器预览通过 singleplayer server 获取）
     * @param structureId 结构 id（精确匹配，如 {@code "minecraft:village_plains"}）
     * @param center      搜索圆心（世界坐标，一般为玩家位置）
     * @param radius      搜索半径（区块，建议 3 = 48 格；玩家在结构附近时必中）
     * @return 结构中心（含 +0.5 块中心偏移）；未找到/解析失败返回 null
     */
    @Nullable
    public static Vec3d locateCenter(WorldServer level, String structureId, BlockPos center, int radius) {
        try {
            String dataName = legacyStructureName(structureId);
            if (dataName == null) return null;

            MapStorage storage = level.getPerWorldStorage();
            if (storage == null) return null;
            MapGenStructureData data = (MapGenStructureData) storage.getOrLoadData(
                    MapGenStructureData.class, dataName);
            if (data == null) return null;
            NBTTagCompound features = data.getTagCompound();
            if (features == null) return null;

            // 触发器同款附近搜寻：以 center 为圆心、radius 个区块为半径，选最近的结构
            int range = Math.max(CHUNK_SIZE, radius * CHUNK_SIZE);
            double bestDistSq = Double.MAX_VALUE;
            BlockPos best = null;
            for (String key : features.getKeySet()) {
                NBTTagCompound start = features.getCompoundTag(key);
                if (start == null || !start.hasKey("BB", 11)) continue;
                int[] box = start.getIntArray("BB");
                if (box == null || box.length != 6) continue;
                int cx = (box[0] + box[3]) / 2;
                int cy = (box[1] + box[4]) / 2;
                int cz = (box[2] + box[5]) / 2;
                int dx = cx - center.getX();
                int dz = cz - center.getZ();
                if (Math.abs(dx) > range || Math.abs(dz) > range) continue;
                double distSq = (double) dx * dx + (double) dz * dz;
                if (distSq < bestDistSq) {
                    bestDistSq = distSq;
                    best = new BlockPos(cx, cy, cz);
                }
            }
            if (best == null) return null;
            return new Vec3d(best.getX() + 0.5, best.getY() + 0.5, best.getZ() + 0.5);
        } catch (Exception e) {
            // 定位失败 → null（调用方按「结构未找到」处理，片段空）；异常记 warn
            LOGGER.warn("结构定位异常 '{}': {}", structureId, e.getMessage());
            return null;
        }
    }

    /** 把现代结构 id（可带 {@code minecraft:} 前缀）映射为 1.12.2 {@link MapGenStructureData} 的存储名。 */
    @Nullable
    private static String legacyStructureName(String structureId) {
        if (structureId == null) return null;
        String id = structureId.trim().toLowerCase(Locale.ROOT);
        if (id.startsWith("minecraft:")) {
            id = id.substring("minecraft:".length());
        }
        if (id.equals("village") || id.startsWith("village_")) return "Village";
        if (id.equals("stronghold")) return "Stronghold";
        if (id.equals("mineshaft") || id.startsWith("mineshaft_")) return "Mineshaft";
        if (id.equals("temple") || id.equals("desert_pyramid") || id.equals("jungle_pyramid")
                || id.equals("swamp_hut") || id.equals("igloo")) return "Temple";
        if (id.equals("monument") || id.equals("ocean_monument")) return "Monument";
        if (id.equals("mansion") || id.equals("woodland_mansion")) return "Mansion";
        if (id.equals("fortress") || id.equals("nether_bridge")) return "Fortress";
        if (id.equals("end_city") || id.equals("endcity")) return "EndCity";
        return null;
    }
}
