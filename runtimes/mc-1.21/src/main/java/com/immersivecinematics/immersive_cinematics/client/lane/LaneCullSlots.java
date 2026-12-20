package com.immersivecinematics.immersive_cinematics.client.lane;

import java.util.ArrayDeque;

/**
 * 1.21.1 原版路径的 lane 剔除槽池。
 *
 * <p>1.21.1 原版渲染不按 lane 换入 / 换出 {@code LevelRenderer} 的剔除字段（见 {@code LaneCullStateMixin}
 * 的 no-op 降级），因此这里只保留调用方需要的槽生命周期接口：{@code CameraLeasePool} / {@code LaneRenderer}
 * 通过 {@link #acquire()} / {@link #release(LaneCullSlot)} 借还句柄，{@code DimensionViews#closeAll()} 通过
 * {@link #dropOwners()} 通知清理。</p>
 */
public final class LaneCullSlots {

    /** 停播归还的槽（无状态，可复用）。 */
    private static final ArrayDeque<LaneCullSlot> POOL = new ArrayDeque<>();

    private LaneCullSlots() {
    }

    /** 取一个空槽；调用方（{@code CameraLeasePool} / {@code LaneRenderer}）负责跨帧持有，停播时 {@link #release}。 */
    public static LaneCullSlot acquire() {
        LaneCullSlot slot = POOL.poll();
        return slot != null ? slot : new LaneCullSlot();
    }

    /** 归还槽（入池复用）。 */
    public static void release(LaneCullSlot slot) {
        if (slot != null) {
            POOL.add(slot);
        }
    }

    /** 目标维度视图关闭后丢弃槽的渲染器归属；1.21.1 原版路径槽内不持有渲染器引用，无需清理。 */
    public static void dropOwners() {
        // no-op
    }
}
