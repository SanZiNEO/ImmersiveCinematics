package com.immersivecinematics.immersive_cinematics.camera.handoff;

import com.immersivecinematics.immersive_cinematics.camera.transition.TransitionFrame;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;

/** 主相机 setup 尾部的最新位姿；交接开始时复制一次。仅客户端主线程访问。 */
public final class ExternalCameraPose {
    private static final TransitionFrame LATEST = new TransitionFrame();
    private static Camera camera;
    private static ClientLevel level;

    private ExternalCameraPose() {}

    /** 只由 CameraMixin 的主相机、非 lane setup 分支调用。 */
    public static void capture(Camera mainCamera, ClientLevel mainLevel) {
        Vec3 pos = mainCamera.getPosition();
        LATEST.setPose(pos.x, pos.y, pos.z, mainCamera.getYRot(), mainCamera.getXRot());
        camera = mainCamera;
        level = mainLevel;
    }

    public static void invalidate(Camera resetCamera) {
        if (camera == resetCamera) {
            camera = null;
            level = null;
        }
    }

    /** 未完成当前世界的 setup 或已 reset 时无快照，不回读残留的相机字段。 */
    public static TransitionFrame snapshot() {
        Minecraft mc = Minecraft.getInstance();
        if (camera == null || !camera.isInitialized() || level != mc.level || mc.player == null) return null;
        TransitionFrame snapshot = new TransitionFrame();
        snapshot.setPose(LATEST.px, LATEST.py, LATEST.pz, LATEST.yaw, LATEST.pitch);
        return snapshot;
    }
}
