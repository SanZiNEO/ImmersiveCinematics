package com.immersivecinematics.immersive_cinematics.trigger.server.continuity;

/**
 * 一次运动采样的不可变快照：位置 + 朝向 + 采样 tick。
 *
 * <p>{@link SegmentSweep} 把相邻两次采样之间的运动近似为
 * <b>直线段</b>（位置）与 <b>最短弧</b>（yaw / pitch），不是真连续时间轨迹；
 * 只用于把「两次采样之间是否碰到过条件区域」从点判定扩展为段判定。
 *
 * <p>{@code tick} 只用于采样去重与时间窗口判定，不参与几何计算。
 * 纯数据载体，无 MC 依赖，可无头直调。
 *
 * @param x     世界坐标 X
 * @param y     世界坐标 Y
 * @param z     世界坐标 Z
 * @param yaw   朝向 yaw（度，任意范围；判定时内部 wrap 到 ±180°）
 * @param pitch 朝向 pitch（度，正 = 向下看）
 * @param tick  采样所属服务端 tick
 */
public final class MotionSample {

    private final double x;
    private final double y;
    private final double z;
    private final float yaw;
    private final float pitch;
    private final int tick;

    public MotionSample(double x, double y, double z, float yaw, float pitch, int tick) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.yaw = yaw;
        this.pitch = pitch;
        this.tick = tick;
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

    public float yaw() {
        return yaw;
    }

    public float pitch() {
        return pitch;
    }

    public int tick() {
        return tick;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof MotionSample)) {
            return false;
        }
        MotionSample other = (MotionSample) obj;
        return Double.compare(x, other.x) == 0
                && Double.compare(y, other.y) == 0
                && Double.compare(z, other.z) == 0
                && Float.compare(yaw, other.yaw) == 0
                && Float.compare(pitch, other.pitch) == 0
                && tick == other.tick;
    }

    @Override
    public int hashCode() {
        int result = 0;
        result = 31 * result + Double.hashCode(x);
        result = 31 * result + Double.hashCode(y);
        result = 31 * result + Double.hashCode(z);
        result = 31 * result + Float.hashCode(yaw);
        result = 31 * result + Float.hashCode(pitch);
        result = 31 * result + Integer.hashCode(tick);
        return result;
    }

    @Override
    public String toString() {
        return "MotionSample[x=" + x + ", y=" + y + ", z=" + z
                + ", yaw=" + yaw + ", pitch=" + pitch + ", tick=" + tick + "]";
    }
}
