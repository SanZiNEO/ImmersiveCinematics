package com.immersivecinematics.immersive_cinematics.script.object.position;

/**
 * 朝向求值结果：世界角（度）。{@code yaw} = 水平角（0 = 南，90 = 西，与原版口径一致）；
 * {@code pitch} = 俯仰（0 = 水平，-90 = 正上）；{@code roll} 直接取自规格。
 */
public final class OrientationResult {

    private final float yaw;
    private final float pitch;
    private final float roll;

    public OrientationResult(float yaw, float pitch, float roll) {
        this.yaw = yaw;
        this.pitch = pitch;
        this.roll = roll;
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

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof OrientationResult)) {
            return false;
        }
        OrientationResult that = (OrientationResult) other;
        return Float.compare(yaw, that.yaw) == 0
                && Float.compare(pitch, that.pitch) == 0
                && Float.compare(roll, that.roll) == 0;
    }

    @Override
    public int hashCode() {
        int result = Float.hashCode(yaw);
        result = 31 * result + Float.hashCode(pitch);
        result = 31 * result + Float.hashCode(roll);
        return result;
    }

    @Override
    public String toString() {
        return "OrientationResult[yaw=" + yaw + ", pitch=" + pitch + ", roll=" + roll + "]";
    }
}
