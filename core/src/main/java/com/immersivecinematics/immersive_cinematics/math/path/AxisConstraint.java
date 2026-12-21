package com.immersivecinematics.immersive_cinematics.math.path;

/**
 * 轴约束选择：{@code true} = 该轴保留曲线自身分量，{@code false} = 该轴被约束为端点间线性。
 * 构造器不校验；三项全 {@code true} 即 {@link #ALL}（无约束）。
 */
public final class AxisConstraint {

    /** 三轴均保留曲线分量，即无约束。 */
    public static final AxisConstraint ALL = new AxisConstraint(true, true, true);

    private final boolean x;
    private final boolean y;
    private final boolean z;

    public AxisConstraint(boolean x, boolean y, boolean z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public boolean x() {
        return x;
    }

    public boolean y() {
        return y;
    }

    public boolean z() {
        return z;
    }

    /** 是否至少有一个轴被约束为线性。 */
    public boolean constrainsAny() {
        return !x || !y || !z;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof AxisConstraint)) {
            return false;
        }
        AxisConstraint other = (AxisConstraint) obj;
        return x == other.x && y == other.y && z == other.z;
    }

    @Override
    public int hashCode() {
        int result = 0;
        result = 31 * result + Boolean.hashCode(x);
        result = 31 * result + Boolean.hashCode(y);
        result = 31 * result + Boolean.hashCode(z);
        return result;
    }

    @Override
    public String toString() {
        return "AxisConstraint[x=" + x + ", y=" + y + ", z=" + z + "]";
    }
}
