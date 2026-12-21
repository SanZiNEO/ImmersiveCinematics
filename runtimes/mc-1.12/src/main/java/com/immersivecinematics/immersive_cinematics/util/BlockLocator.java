package com.immersivecinematics.immersive_cinematics.util;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.WorldServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 方块搜索基准 — 在玩家附近搜索最近匹配方块（如传送门框架 obsidian），作为相对坐标 / 注视目标的基准点。
 *
 * 成功坐标由调用方缓存（与结构基准同语义：成功永久、失败短重试）。
 * xz 平面按格遍历 + y 范围限制（玩家 y ± {@link #Y_RANGE}），返回与中心最近距离的匹配方块。
 *
 * 1.12.2 适配：服务端世界为 {@link WorldServer}；世界高度 0~255（{@link WorldServer#getActualHeight()}），
 * 方块 id 经 {@link Block#getBlockFromName(String)} 解析。
 */
public final class BlockLocator {

    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/BlockLocator");

    /** y 搜索范围（玩家 y ± 此值，格） */
    private static final int Y_RANGE = 12;

    private BlockLocator() {}

    /**
     * 在 center 附近（xz 半径 radius 格、y ± Y_RANGE）找最近的 blockId 匹配方块。
     *
     * @param level   服务端世界（客户端编辑器预览通过 singleplayer server 获取）
     * @param blockId 方块 id（如 {@code "minecraft:obsidian"}）
     * @param center  搜索圆心（世界坐标，一般为玩家位置）
     * @param radius  xz 搜索半径（格，如 16）
     * @return 匹配方块坐标；未找到 / id 非法返回 null
     */
    public static BlockPos findNearest(WorldServer level, String blockId, BlockPos center, int radius) {
        if (blockId == null || blockId.isEmpty()) return null;
        Block target;
        try {
            target = Block.getBlockFromName(blockId);
        } catch (Exception e) {
            LOGGER.warn("无效的方块 id '{}': {}", blockId, e.getMessage());
            return null;
        }
        if (target == null || target == Blocks.AIR) return null;

        int minY = Math.max(0, center.getY() - Y_RANGE);
        int maxY = Math.min(level.getActualHeight() - 1, center.getY() + Y_RANGE);
        double bestDistSq = Double.MAX_VALUE;
        BlockPos best = null;
        BlockPos.MutableBlockPos cur = new BlockPos.MutableBlockPos();

        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int y = minY; y <= maxY; y++) {
                    cur.setPos(center.getX() + dx, y, center.getZ() + dz);
                    if (level.getBlockState(cur).getBlock() == target) {
                        double distSq = cur.distanceSq(center);
                        if (distSq < bestDistSq) {
                            bestDistSq = distSq;
                            best = cur.toImmutable();
                        }
                    }
                }
            }
        }
        return best;
    }
}
