package com.immersivecinematics.immersive_cinematics.api;

import net.minecraft.util.math.Vec3d;

import java.util.Objects;

/**
 * 相机统一只读状态：六参数不可变快照。
 *
 * 六参数 = 位置 {@code x/y/z}（世界坐标，方块）+ 朝向 {@code yaw/pitch}（度）+ 附加 {@code roll}（度）、
 * {@code fov}（度）、{@code zoom}（倍率）。这是渲染侧唯一允许读取的相机状态形态。
 * 不活跃的表示 = {@code null} 快照（{@link CameraApi#getCameraState()} 在无活跃相机时返回 {@code null}），
 * 读侧据此回落玩家相机；因此 {@link #position()} 在快照存在时恒非 {@code null}。
 * 分配契约：相机状态链每帧可多次产出（帧末快照 + 直写入口穿透刷新），同帧内多次读取同一份；快照跨帧不可变。
 * 线程契约：仅客户端主线程（tick 与渲染同线程）产生与读取。
 */
public final class CameraState {

    private final Vec3d position;
    private final float yaw;
    private final float pitch;
    private final float roll;
    private final float fov;
    private final float zoom;

    public CameraState(Vec3d position, float yaw, float pitch, float roll, float fov, float zoom) {
        this.position = position;
        this.yaw = yaw;
        this.pitch = pitch;
        this.roll = roll;
        this.fov = fov;
        this.zoom = zoom;
    }

    public Vec3d position() {
        return position;
    }

    public float yaw() {
        return yaw;
    }

    public float pitch() {
        return pitch;
    }

    public float roll() {
        return roll;
    }

    public float fov() {
        return fov;
    }

    public float zoom() {
        return zoom;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof CameraState)) {
            return false;
        }
        CameraState that = (CameraState) other;
        return Float.compare(yaw, that.yaw) == 0
                && Float.compare(pitch, that.pitch) == 0
                && Float.compare(roll, that.roll) == 0
                && Float.compare(fov, that.fov) == 0
                && Float.compare(zoom, that.zoom) == 0
                && Objects.equals(position, that.position);
    }

    @Override
    public int hashCode() {
        int result = Objects.hashCode(position);
        result = 31 * result + Float.hashCode(yaw);
        result = 31 * result + Float.hashCode(pitch);
        result = 31 * result + Float.hashCode(roll);
        result = 31 * result + Float.hashCode(fov);
        result = 31 * result + Float.hashCode(zoom);
        return result;
    }

    @Override
    public String toString() {
        return "CameraState[position=" + position + ", yaw=" + yaw + ", pitch=" + pitch
                + ", roll=" + roll + ", fov=" + fov + ", zoom=" + zoom + "]";
    }
}
