package com.immersivecinematics.immersive_cinematics.script.object.position;

/**
 * 位置规格：模式 + 偏移表达空间 + 点源 + 三轴分量。
 *
 * <p>语义（见 {@code track-camera.md} §3.2）：</p>
 * <ul>
 *   <li>{@link PositionMode#ABSOLUTE}：{@code (x, y, z)} 直接是世界坐标，无点源、无参考系；</li>
 *   <li>{@link PositionMode#RELATIVE} + {@link PointSpace#WORLD}：点源 + 世界轴偏移；</li>
 *   <li>{@link PositionMode#RELATIVE} + {@link PointSpace#BASE}：点源 + 基准系偏移，
 *       {@code (x, y, z)} 读作 {@code (fwd, up, right)}。</li>
 * </ul>
 *
 * <p>{@code relative} 且点源为 {@code null} 时按 {@link #space()} 补缺省（{@code world} = 玩家激活位置，
 * {@code base} = 隐式 {@code @p}），与 {@link PointSourceSpec#positionOrigin} 同一口径；这样求值层
 * 只会看到完整的相对规格，不在每帧重复判断"原点没写"。{@code absolute} 不补点源（validator 要求为空）。</p>
 */
public final class PositionSpec {

    private final PositionMode mode;
    private final PointSpace space;
    private final PointSourceSpec origin;
    private final double x;
    private final double y;
    private final double z;

    public PositionSpec(PositionMode mode, PointSpace space, PointSourceSpec origin, double x, double y,
                        double z) {
        this.mode = mode == null ? PositionMode.RELATIVE : mode;
        this.space = space == null ? PointSpace.WORLD : space;
        this.origin = this.mode == PositionMode.RELATIVE && origin == null
                ? PointSourceSpec.positionOrigin("", this.space, 0.0, 0.0, 0.0, false)
                : origin;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public PositionMode mode() {
        return mode;
    }

    public PointSpace space() {
        return space;
    }

    public PointSourceSpec origin() {
        return origin;
    }

    public double x() {
        return x;
    }

    public double y() {
        return y;
    }

    public double z() {
        return z;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof PositionSpec)) {
            return false;
        }
        PositionSpec that = (PositionSpec) other;
        return mode == that.mode
                && space == that.space
                && java.util.Objects.equals(origin, that.origin)
                && Double.compare(x, that.x) == 0
                && Double.compare(y, that.y) == 0
                && Double.compare(z, that.z) == 0;
    }

    @Override
    public int hashCode() {
        int result = java.util.Objects.hashCode(mode);
        result = 31 * result + java.util.Objects.hashCode(space);
        result = 31 * result + java.util.Objects.hashCode(origin);
        result = 31 * result + Double.hashCode(x);
        result = 31 * result + Double.hashCode(y);
        result = 31 * result + Double.hashCode(z);
        return result;
    }

    @Override
    public String toString() {
        return "PositionSpec[mode=" + mode + ", space=" + space + ", origin=" + origin
                + ", x=" + x + ", y=" + y + ", z=" + z + "]";
    }

    /** 绝对位置：直接世界坐标。 */
    public static PositionSpec absolute(double x, double y, double z) {
        return new PositionSpec(PositionMode.ABSOLUTE, PointSpace.WORLD, null, x, y, z);
    }

    /** 相对位置：点源 + 偏移（{@code origin} 为 {@code null} = 按 {@code space} 补缺省点源）。 */
    public static PositionSpec relative(PointSpace space, PointSourceSpec origin, double x, double y, double z) {
        return new PositionSpec(PositionMode.RELATIVE, space, origin, x, y, z);
    }
}
