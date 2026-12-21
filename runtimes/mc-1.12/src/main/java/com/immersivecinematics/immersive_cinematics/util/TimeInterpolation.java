package com.immersivecinematics.immersive_cinematics.util;

import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

/**
 * 统一时间插值入口 — tick(20Hz) 与渲染帧之间的帧间采样。
 *
 * 逻辑 tick 固定 20Hz，渲染帧为 60/120/… Hz；实体位置、朝向等状态只在 tick 更新，直接读取当前
 * tick 值会出现台阶感。渲染侧按渲染 partialTick（{@code Minecraft#getRenderPartialTicks()}）
 * 在上一 tick 快照与当前 tick 值之间采样即可平滑；只做帧间采样，
 * 不是状态过渡 / 缓动，不改变状态语义。
 *
 * 1.12.2 适配：上一 tick 快照复用原版既有字段：{@code Entity.prevPosX/prevPosY/prevPosZ}、
 * {@code prevRotationYaw/prevRotationPitch}、{@code EntityLivingBase.prevRenderYawOffset}，
 * 本类不重复造这些字段。
 *
 * 与 {@link MathUtil} 的差异：{@code MathUtil.lerp(from, to, t)} 是通用插值辅助，
 * 本类形参顺序对齐原版 {@code MathHelper} 风格的帧间采样语义。
 */
public final class TimeInterpolation {

    private TimeInterpolation() {}

    // ========== 纯函数：按 partialTick 在 prev/current 间采样 ==========

    /** 标量帧间采样（位置 / 俯仰等数值域）：等价于 {@code prev + partialTick * (current - prev)}。 */
    public static float lerp(float partialTick, float prev, float current) {
        return prev + partialTick * (current - prev);
    }

    /** 双精度标量帧间采样：等价于 {@code prev + partialTick * (current - prev)}。 */
    public static double lerp(float partialTick, double prev, double current) {
        return prev + (double) partialTick * (current - prev);
    }

    /** 角度帧间采样（最短路径 / 环绕）：等价于原版 {@code rotLerp(partialTick, prev, current)}。 */
    public static float rotLerp(float partialTick, float prev, float current) {
        return prev + partialTick * MathHelper.wrapDegrees(current - prev);
    }

    /** 位置三轴帧间采样：逐轴按 partialTick 在 prev/current 间线性插值。 */
    public static Vec3d position(float partialTick,
                                 double prevX, double prevY, double prevZ,
                                 double currentX, double currentY, double currentZ) {
        return new Vec3d(
                lerp(partialTick, prevX, currentX),
                lerp(partialTick, prevY, currentY),
                lerp(partialTick, prevZ, currentZ)
        );
    }

    // ========== 实体采样：复用原版 prev/current 快照 ==========

    /** 当前渲染 partialTick（{@code Minecraft#getRenderPartialTicks()}）。 */
    public static float partialTick() {
        return Minecraft.getMinecraft().getRenderPartialTicks();
    }

    /** 实体渲染帧插值位置（{@code prevPosX/prevPosY/prevPosZ} → 当前坐标，按 partialTick 插值，消除 20Hz 步进卡顿）。 */
    public static Vec3d entityPosition(Entity e) {
        float pt = partialTick();
        return position(pt, e.prevPosX, e.prevPosY, e.prevPosZ, e.posX, e.posY, e.posZ);
    }

    /**
     * 实体身体 yaw 的渲染帧插值：{@code EntityLivingBase} 用
     * {@code rotLerp(partialTick, prevRenderYawOffset, renderYawOffset)}；
     * 非 EntityLivingBase 退化为 {@code Entity.prevRotationYaw → rotationYaw}。
     */
    public static float entityBodyYaw(Entity e) {
        float pt = partialTick();
        if (e instanceof EntityLivingBase) {
            EntityLivingBase le = (EntityLivingBase) e;
            return rotLerp(pt, le.prevRenderYawOffset, le.renderYawOffset);
        }
        return rotLerp(pt, e.prevRotationYaw, e.rotationYaw);
    }

    /** 实体 pitch 的渲染帧插值：{@code lerp(partialTick, prevRotationPitch, rotationPitch)}。 */
    public static float entityPitch(Entity e) {
        float pt = partialTick();
        return lerp(pt, e.prevRotationPitch, e.rotationPitch);
    }
}
