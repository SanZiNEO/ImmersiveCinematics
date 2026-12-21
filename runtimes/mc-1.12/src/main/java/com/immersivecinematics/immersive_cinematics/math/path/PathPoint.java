package com.immersivecinematics.immersive_cinematics.math.path;

import net.minecraft.util.math.Vec3d;

/**
 * 路径控制点：{@code relative=true} 用 dx/dy/dz（相对段起点），否则用 x/y/z（世界坐标）。
 * 相对点只在 {@link #resolve(Vec3d)} 时依赖段起点；{@link #toVec3()} 返回原始分量，不做相对解析。
 */
public final class PathPoint {

    private final boolean relative;
    private final double x;
    private final double y;
    private final double z;

    public PathPoint(boolean relative, double x, double y, double z) {
        this.relative = relative;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public boolean relative() {
        return relative;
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

    /** 绝对世界坐标控制点。 */
    public static PathPoint absolute(double x, double y, double z) {
        return new PathPoint(false, x, y, z);
    }

    /** 相对段起点的控制点。 */
    public static PathPoint relative(double dx, double dy, double dz) {
        return new PathPoint(true, dx, dy, dz);
    }

    /** 解析为世界坐标：relative → {@code segmentStart + (x,y,z)}，absolute → {@code (x,y,z)}。 */
    public Vec3d resolve(Vec3d segmentStart) {
        if (!relative) {
            return new Vec3d(x, y, z);
        }
        if (segmentStart == null) {
            throw new IllegalArgumentException("相对控制点需要段起点: segmentStart=null");
        }
        return segmentStart.add(x, y, z);
    }

    /** 原始分量打包成向量；relative 时不做相对解析。 */
    public Vec3d toVec3() {
        return new Vec3d(x, y, z);
    }

    /** 三个分量是否都有限。 */
    public boolean isFinite() {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof PathPoint)) {
            return false;
        }
        PathPoint other = (PathPoint) obj;
        return relative == other.relative
                && Double.compare(x, other.x) == 0
                && Double.compare(y, other.y) == 0
                && Double.compare(z, other.z) == 0;
    }

    @Override
    public int hashCode() {
        int result = Boolean.hashCode(relative);
        result = 31 * result + Double.hashCode(x);
        result = 31 * result + Double.hashCode(y);
        result = 31 * result + Double.hashCode(z);
        return result;
    }

    @Override
    public String toString() {
        return "PathPoint[relative=" + relative + ", x=" + x + ", y=" + y + ", z=" + z + "]";
    }
}
