package com.immersivecinematics.immersive_cinematics.client.lane;

/**
 * lane 剔除槽句柄（1.21.1 原版路径的无状态槽；1.12.2 同样无内置剔除换入实现）。
 *
 * <p>1.12 原版多 lane 渲染直接使用 {@code RenderGlobal} 共享的剔除字段，不按 lane 换入 / 换出剔除状态
 * （1.12 没有 Mixin，也没有光影模组兼容实现）。槽只作为 {@code CameraLease} / {@code LaneRenderer}
 * 持有的句柄存在，由 {@link LaneCullSlots} 池化复用。</p>
 */
public final class LaneCullSlot {
}
