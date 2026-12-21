package com.immersivecinematics.immersive_cinematics.overlay;

import com.immersivecinematics.immersive_cinematics.camera.CameraManager;
import net.minecraft.client.gui.ScaledResolution;

/**
 * 电影覆盖层 —— 客户端 HUD 渲染入口。
 *
 * 作为分层覆盖系统（{@link OverlayManager}）的渲染入口，在 Forge HUD 渲染事件中注册。
 * 渲染链路：HUD 渲染事件 → {@link #render} → {@link OverlayManager#render} →
 * 各实例的层按 zIndex 升序绘制（黑边 0 → 脚本层 10+）。
 */
public class CinematicOverlay {

    /** overlay 唯一标识符，用于白名单放行 */
    public static final String OVERLAY_ID = "cinematic_overlay";

    /**
     * HUD 渲染回调：相机激活或有层正在动画时渲染覆盖层，否则跳过。
     *
     * @param resolution   当前帧 GUI 缩放分辨率（1.12.2 没有 GuiGraphics，以它作画布上下文）
     * @param screenWidth  GUI 缩放空间宽度（像素）
     * @param screenHeight GUI 缩放空间高度（像素）
     */
    public static void render(ScaledResolution resolution, int screenWidth, int screenHeight) {
        boolean cameraActive = CameraManager.INSTANCE.isActive();
        boolean overlayAnimating = OverlayManager.INSTANCE.isAnyAnimating();

        if (!cameraActive && !overlayAnimating) {
            return;
        }

        // 只负责渲染，动画驱动由 CameraManager.onRenderFrame() 负责
        OverlayManager.INSTANCE.render(resolution, screenWidth, screenHeight);
    }
}
