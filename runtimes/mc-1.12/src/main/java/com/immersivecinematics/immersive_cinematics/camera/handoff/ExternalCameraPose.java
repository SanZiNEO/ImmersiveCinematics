package com.immersivecinematics.immersive_cinematics.camera.handoff;

import com.immersivecinematics.immersive_cinematics.camera.transition.TransitionFrame;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.renderer.ActiveRenderInfo;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.Vec3d;

/**
 * 主相机 setup 尾部的最新位姿；交接开始时复制一次。仅客户端主线程访问。
 *
 * <p>1.12.2 适配：没有独立 {@code Camera} 对象。位置取 {@link ActiveRenderInfo#getCameraPosition()}
 * （主相机 setup 后由 {@code updateRenderInfo} 写入的世界坐标），朝向取渲染视图实体的帧间插值旋转
 * （{@code EntityRenderer#orientCamera} 同一口径）。</p>
 */
public final class ExternalCameraPose {
    private static final TransitionFrame LATEST = new TransitionFrame();
    private static WorldClient level;

    private ExternalCameraPose() {}

    /** 只由主相机 setup 尾部（世界渲染完成、{@link ActiveRenderInfo} 已更新后）的主相机、非 lane 接管分支调用。 */
    public static void capture(WorldClient mainLevel) {
        Minecraft mc = Minecraft.getMinecraft();
        Entity view = mc.getRenderViewEntity();
        if (mainLevel == null || view == null) return;
        Vec3d pos = ActiveRenderInfo.getCameraPosition();
        float partialTick = mc.getRenderPartialTicks();
        float yaw = view.prevRotationYaw + (view.rotationYaw - view.prevRotationYaw) * partialTick;
        float pitch = view.prevRotationPitch + (view.rotationPitch - view.prevRotationPitch) * partialTick;
        LATEST.setPose(pos.x, pos.y, pos.z, yaw, pitch);
        level = mainLevel;
    }

    /** 主相机重置（世界切换 / 渲染器重建）时清除当前快照；未捕获或已清除时 snapshot 返回 null。 */
    public static void invalidate() {
        level = null;
    }

    /** 未完成当前世界的 setup 或已 reset 时无快照，不回读残留的相机字段。 */
    public static TransitionFrame snapshot() {
        Minecraft mc = Minecraft.getMinecraft();
        if (level == null || level != mc.world || mc.player == null) return null;
        TransitionFrame snapshot = new TransitionFrame();
        snapshot.setPose(LATEST.px, LATEST.py, LATEST.pz, LATEST.yaw, LATEST.pitch);
        return snapshot;
    }
}
