package com.immersivecinematics.immersive_cinematics.trigger.server.fact;

import java.util.Objects;

/**
 * 事实发生时的场景快照：维度 / 群系 / 坐标。
 *
 * <p>字符串为空串表示未知；坐标是事件发生时刻的玩家位置，不是查询时刻的位置。
 */
public final class FactScene {

    private final String dimension;
    private final String biome;
    private final double x;
    private final double y;
    private final double z;

    public FactScene(String dimension, String biome, double x, double y, double z) {
        this.dimension = dimension == null ? "" : dimension;
        this.biome = biome == null ? "" : biome;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public String dimension() {
        return dimension;
    }

    public String biome() {
        return biome;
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
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof FactScene)) {
            return false;
        }
        FactScene other = (FactScene) obj;
        return Double.compare(x, other.x) == 0
                && Double.compare(y, other.y) == 0
                && Double.compare(z, other.z) == 0
                && Objects.equals(dimension, other.dimension)
                && Objects.equals(biome, other.biome);
    }

    @Override
    public int hashCode() {
        int result = 0;
        result = 31 * result + Objects.hashCode(dimension);
        result = 31 * result + Objects.hashCode(biome);
        result = 31 * result + Double.hashCode(x);
        result = 31 * result + Double.hashCode(y);
        result = 31 * result + Double.hashCode(z);
        return result;
    }

    @Override
    public String toString() {
        return "FactScene[dimension=" + dimension + ", biome=" + biome
                + ", x=" + x + ", y=" + y + ", z=" + z + "]";
    }
}
