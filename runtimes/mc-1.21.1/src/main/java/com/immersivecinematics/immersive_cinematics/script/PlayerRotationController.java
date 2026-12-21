package com.immersivecinematics.immersive_cinematics.script;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/** EVENT 只控制玩家视角，不写原版身体/头部旋转或鼠标输入。 */
final class PlayerRotationController {
    // 等价于每 50 ms 走完 30% 的剩余角差，不随渲染帧率改变。
    private static final double DAMPING_PER_SECOND = -20.0 * Math.log1p(-0.3);
    private static final double DEGREES = 180.0 / Math.PI;

    private PlayerRotationController() {}

    static void aimAtPoint(LocalPlayer player, float x, float y, float z, boolean smooth, double dt) {
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) return;
        Camera camera = Minecraft.getInstance().gameRenderer.getMainCamera();
        if (!camera.isInitialized()) return;
        // 帧首位于 Camera.setup 之前：使用最近一次完整相机位置（含第三人称碰撞）。
        Vec3 origin = camera.getPosition();
        double dx = x - origin.x;
        double dy = y - origin.y;
        double dz = z - origin.z;
        if (dx == 0.0 && dy == 0.0 && dz == 0.0) return;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float pitch = Mth.wrapDegrees((float) (-(Mth.atan2(dy, horizontal) * DEGREES)));
        float yaw = Mth.wrapDegrees((float) (Mth.atan2(dz, dx) * DEGREES) - 90.0F);
        aim(player, yaw, pitch, smooth, dt);
    }

    static void aim(LocalPlayer player, float yaw, float pitch, boolean smooth, double dt) {
        float weight = smooth ? (float) -Math.expm1(-DAMPING_PER_SECOND * dt) : 1.0F;
        if (weight == 0.0F) return;
        if (Float.isFinite(yaw)) {
            player.setYRot(smooth ? approach(player.getYRot(), yaw, weight) : yaw);
        }
        if (Float.isFinite(pitch)) {
            float target = Mth.clamp(pitch, -90.0F, 90.0F);
            player.setXRot(smooth ? Mth.clamp(approach(player.getXRot(), target, weight), -90.0F, 90.0F) : target);
        }
    }

    private static float approach(float current, float target, float weight) {
        double delta = (double) target - current;
        float shortest = (float) Mth.wrapDegrees(delta);
        // -90° → +90° 时保留 180° 的正号，避免 pitch 被 clamp 卡在起点。
        return current + (shortest == -180.0F && delta > 0.0 ? 180.0F : shortest) * weight;
    }
}
