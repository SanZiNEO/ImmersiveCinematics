package com.immersivecinematics.immersive_cinematics.client.lane;

/**
 * 1.21.1 原版路径的 lane 剔除槽句柄。
 *
 * <p>1.21.1 原版多 lane 渲染直接使用 {@code LevelRenderer} 共享的剔除字段，不按 lane 换入 / 换出剔除状态
 * （换入换出仅用于光影模组兼容，不在 1.21.1 原版迁移范围内）。槽只作为 {@code CameraLease} /
 * {@code LaneRenderer} 持有的句柄存在，由 {@link LaneCullSlots} 池化复用。</p>
 */
public final class LaneCullSlot {
}
