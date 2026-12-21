package com.immersivecinematics.immersive_cinematics.script.object.position;

import net.minecraft.util.math.Vec3d;

/**
 * 位置求值结果：世界坐标 + 本帧基准坐标系（{@code null} = 本帧没有参考系，例如绝对位置 /
 * 世界轴偏移）。
 *
 * <p>{@code frame} 的 {@code origin} 是基准锚点（点源解析点；冻结时换成冻结后的世界点），
 * 三轴由方向源给出（单位向量，{@code up} 固定世界竖直）。</p>
 */
public final class PositionResult {

    private final Vec3d world;
    private final PointFrame frame;

    public PositionResult(Vec3d world, PointFrame frame) {
        this.world = world;
        this.frame = frame;
    }

    public Vec3d world() {
        return world;
    }

    public PointFrame frame() {
        return frame;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof PositionResult)) {
            return false;
        }
        PositionResult that = (PositionResult) other;
        return java.util.Objects.equals(world, that.world)
                && java.util.Objects.equals(frame, that.frame);
    }

    @Override
    public int hashCode() {
        int result = java.util.Objects.hashCode(world);
        result = 31 * result + java.util.Objects.hashCode(frame);
        return result;
    }

    @Override
    public String toString() {
        return "PositionResult[world=" + world + ", frame=" + frame + "]";
    }
}
