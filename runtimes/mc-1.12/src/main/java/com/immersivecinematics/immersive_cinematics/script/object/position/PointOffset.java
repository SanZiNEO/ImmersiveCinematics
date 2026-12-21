package com.immersivecinematics.immersive_cinematics.script.object.position;

import net.minecraft.util.math.Vec3d;

/**
 * 点源偏移：向量 + 表达空间。分量按表达空间对应：
 * {@link PointSpace#WORLD} = {@code (dx, dy, dz)} 世界轴；
 * {@link PointSpace#BASE} = {@code (fwd, up, right)} 基准坐标系三轴。
 */
public final class PointOffset {

    /** 无偏移。 */
    public static final PointOffset NONE = new PointOffset(Vec3d.ZERO, PointSpace.WORLD);

    private final Vec3d vector;
    private final PointSpace space;

    public PointOffset(Vec3d vector, PointSpace space) {
        this.vector = vector;
        this.space = space;
    }

    public Vec3d vector() {
        return vector;
    }

    public PointSpace space() {
        return space;
    }

    /** 世界轴偏移（dx / dy / dz）。 */
    public static PointOffset world(float dx, float dy, float dz) {
        return new PointOffset(new Vec3d(dx, dy, dz), PointSpace.WORLD);
    }

    /** 基准坐标系偏移（fwd / up / right）。 */
    public static PointOffset base(float fwd, float up, float right) {
        return new PointOffset(new Vec3d(fwd, up, right), PointSpace.BASE);
    }

    /**
     * 把偏移施加到来源取点上。
     * {@link PointSpace#BASE} 需要本帧基准坐标系：{@code frame} 为 {@code null}（本帧没有基准坐标系）= 偏移不生效。
     */
    public Vec3d apply(Vec3d point, PointFrame frame) {
        if (space == PointSpace.WORLD) return point.add(vector);
        if (frame == null) return point;
        return point.add(frame.fwd().scale(vector.x))
                .add(frame.right().scale(vector.z))
                .add(frame.up().scale(vector.y));
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof PointOffset)) {
            return false;
        }
        PointOffset that = (PointOffset) other;
        return java.util.Objects.equals(vector, that.vector) && space == that.space;
    }

    @Override
    public int hashCode() {
        int result = java.util.Objects.hashCode(vector);
        result = 31 * result + java.util.Objects.hashCode(space);
        return result;
    }

    @Override
    public String toString() {
        return "PointOffset[vector=" + vector + ", space=" + space + "]";
    }
}
