package com.immersivecinematics.immersive_cinematics.script.object.position;

import net.minecraft.util.math.Vec3d;

/**
 * 本帧基准坐标系（表达空间 {@link PointSpace#BASE} 的参照系）：
 * 原点 + 三轴（单位向量，{@code fwd} / {@code right} / {@code up}）。
 *
 * <p>由位置通道建立，每帧一套；{@code null} = 本帧没有基准坐标系。</p>
 */
public final class PointFrame {

    private final Vec3d origin;
    private final Vec3d fwd;
    private final Vec3d right;
    private final Vec3d up;

    public PointFrame(Vec3d origin, Vec3d fwd, Vec3d right, Vec3d up) {
        this.origin = origin;
        this.fwd = fwd;
        this.right = right;
        this.up = up;
    }

    public Vec3d origin() {
        return origin;
    }

    public Vec3d fwd() {
        return fwd;
    }

    public Vec3d right() {
        return right;
    }

    public Vec3d up() {
        return up;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof PointFrame)) {
            return false;
        }
        PointFrame that = (PointFrame) other;
        return java.util.Objects.equals(origin, that.origin)
                && java.util.Objects.equals(fwd, that.fwd)
                && java.util.Objects.equals(right, that.right)
                && java.util.Objects.equals(up, that.up);
    }

    @Override
    public int hashCode() {
        int result = java.util.Objects.hashCode(origin);
        result = 31 * result + java.util.Objects.hashCode(fwd);
        result = 31 * result + java.util.Objects.hashCode(right);
        result = 31 * result + java.util.Objects.hashCode(up);
        return result;
    }

    @Override
    public String toString() {
        return "PointFrame[origin=" + origin + ", fwd=" + fwd + ", right=" + right + ", up=" + up + "]";
    }
}
