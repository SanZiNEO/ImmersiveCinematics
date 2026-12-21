package com.immersivecinematics.immersive_cinematics.script;

import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.renderer.ActiveRenderInfo;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

/** EVENT 只控制玩家视角，不写原版身体/头部旋转或鼠标输入。 */
final class PlayerRotationController {
    // 等价于每 50 ms 走完 30% 的剩余角差，不随渲染帧率改变。
    private static final double DAMPING_PER_SECOND = -20.0 * Math.log1p(-0.3);
    private static final double DEGREES = 180.0 / Math.PI;

    private PlayerRotationController() {}

    static void aimAtPoint(EntityPlayerSP player, float x, float y, float z, boolean smooth, double dt) {
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) return;
        // 帧首位于相机更新之前：1.12.2 的 ActiveRenderInfo 保留最近一次渲染的完整相机位置（含第三人称碰撞）。
        Vec3d origin = ActiveRenderInfo.getCameraPosition();
        if (origin == null) return;
        double dx = x - origin.x;
        double dy = y - origin.y;
        double dz = z - origin.z;
        if (dx == 0.0 && dy == 0.0 && dz == 0.0) return;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float pitch = MathHelper.wrapDegrees((float) (-(MathHelper.atan2(dy, horizontal) * DEGREES)));
        float yaw = MathHelper.wrapDegrees((float) (MathHelper.atan2(dz, dx) * DEGREES) - 90.0F);
        aim(player, yaw, pitch, smooth, dt);
    }

    static void aim(EntityPlayerSP player, float yaw, float pitch, boolean smooth, double dt) {
        float weight = smooth ? (float) -Math.expm1(-DAMPING_PER_SECOND * dt) : 1.0F;
        if (weight == 0.0F) return;
        if (Float.isFinite(yaw)) {
            player.rotationYaw = smooth ? approach(player.rotationYaw, yaw, weight) : yaw;
        }
        if (Float.isFinite(pitch)) {
            float target = MathHelper.clamp(pitch, -90.0F, 90.0F);
            player.rotationPitch = smooth
                    ? MathHelper.clamp(approach(player.rotationPitch, target, weight), -90.0F, 90.0F)
                    : target;
        }
    }

    private static float approach(float current, float target, float weight) {
        double delta = (double) target - current;
        float shortest = MathHelper.wrapDegrees((float) delta);
        // -90° → +90° 时保留 180° 的正号，避免 pitch 被 clamp 卡在起点。
        return current + (shortest == -180.0F && delta > 0.0 ? 180.0F : shortest) * weight;
    }
}
