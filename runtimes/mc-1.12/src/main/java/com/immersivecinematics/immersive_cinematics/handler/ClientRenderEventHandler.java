package com.immersivecinematics.immersive_cinematics.handler;

import com.immersivecinematics.immersive_cinematics.ModMetadata;
import com.immersivecinematics.immersive_cinematics.camera.CameraManager;
import com.immersivecinematics.immersive_cinematics.camera.handoff.ExternalCameraPose;
import com.immersivecinematics.immersive_cinematics.client.dimension.DimensionViews;
import com.immersivecinematics.immersive_cinematics.client.lane.LaneRenderer;
import com.immersivecinematics.immersive_cinematics.client.lane.ScriptLaneDriver;
import com.immersivecinematics.immersive_cinematics.client.post.ColorAdjustPass;
import com.immersivecinematics.immersive_cinematics.client.post.MasterColorAdjust;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import com.immersivecinematics.immersive_cinematics.util.FatalErrors;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.relauncher.Side;

/**
 * 1.12.2 客户端渲染帧驱动：用 Forge 1.12 事件等价 1.20.1 的
 * {@code GameRendererMixin.onRenderFrameStart} / {@code LaneRendererMixin}。
 *
 * <p>帧首（{@link TickEvent.RenderTickEvent} START，早于 {@code Minecraft.runGameLoop} 的
 * {@code GameRenderer.updateCameraAndRender}）：资源重载后的跨维度视图重建、窗口尺寸变化、master 调色帧复位、
 * 相机帧驱动（推进时钟 / 轨道 / lane 快照）与 lane 注册。世界渲染之后（{@link RenderWorldLastEvent}）：
 * 主相机姿态捕获、逐 lane 渲染合成、master 调色。HUD 渲染仍由 {@link ClientEventHandler} 负责。</p>
 */
@Mod.EventBusSubscriber(modid = ModMetadata.MOD_ID, value = Side.CLIENT)
public final class ClientRenderEventHandler {
    /** 上次帧首看到的物理帧缓冲尺寸；首帧视为变化以对齐初始尺寸。 */
    private static int lastDisplayWidth = -1;
    private static int lastDisplayHeight = -1;

    private ClientRenderEventHandler() {
    }

    /**
     * 帧首驱动：只在本帧确实会渲染世界（有世界与玩家）时执行。
     * 1.12.2 在 {@code Minecraft.runGameLoop} 里先发本事件再调用
     * {@code entityRenderer.updateCameraAndRender}，因此 lane 注册必然早于世界渲染。
     */
    @SubscribeEvent
    public static void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event.phase != TickEvent.Phase.START) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.world == null || mc.player == null) return;

        try {
            DimensionViews.processPending(mc);
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Render", "frame-head:dimension-reload", 5000L,
                    "帧首跨维度视图资源重建异常（本帧跳过，下一帧重试）", e);
        }

        int width = mc.displayWidth;
        int height = mc.displayHeight;
        if (width > 0 && height > 0 && (width != lastDisplayWidth || height != lastDisplayHeight)) {
            lastDisplayWidth = width;
            lastDisplayHeight = height;
            try {
                DimensionViews.resize(mc, width, height);
            } catch (Exception e) {
                FatalErrors.rethrowIfFatal(e);
                ErrorLog.logRateLimited("Render", "frame-head:dimension-resize", 5000L,
                        "帧首跨维度视图 resize 异常（尺寸 " + width + "x" + height + "）", e);
            }
        }

        boolean active = CameraManager.INSTANCE.isActive();
        if (active) {
            try {
                // master 调色帧复位必须在实例帧循环之前（预执行首帧等帧间发布不能决定本帧顺序）。
                MasterColorAdjust.INSTANCE.beginFrame();
                CameraManager.INSTANCE.onRenderFrame();
            } catch (Exception e) {
                FatalErrors.rethrowIfFatal(e);
                ErrorLog.logRateLimited("Render", "frame-head:frame-driver", 5000L,
                        "帧首相机驱动异常（本帧跳过，下一帧重试）", e);
            }
        }

        try {
            ScriptLaneDriver.tick(mc);
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Render", "frame-head:lane-register", 5000L,
                    "帧首 lane 注册异常（本帧跳过，下一帧重试）", e);
        }
    }

    /**
     * 世界渲染之后、HUD 之前：主相机姿态捕获 → lane 逐条渲染合成 → master 调色。
     *
     * <p>主相机姿态不挂在 {@code EntityViewRenderEvent.CameraSetup}：1.12.2 的该事件在
     * {@code setupCameraTransform} 内部的 {@code orientCamera} 里触发，早于
     * {@code ActiveRenderInfo.updateRenderInfo}（见 {@code EntityRenderer.renderWorldPass}），
     * 且上一帧的 {@link LaneRenderer} 会用 lane 相机覆写 {@code ActiveRenderInfo} 而不归还，
     * 此时读取到的是陈旧 / lane 相机位置。{@link RenderWorldLastEvent} 触发时主相机
     * {@code updateRenderInfo} 已完成、世界已画完且尚未进入 lane 渲染，满足
     * {@link ExternalCameraPose#capture} 的主相机、非 lane 接管前提。</p>
     */
    @SubscribeEvent
    public static void onRenderWorldLast(RenderWorldLastEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null) return;

        try {
            if (mc.world != null && mc.player != null && !LaneRenderer.isRenderingLane()) {
                ExternalCameraPose.capture(mc.world);
            }
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Render", "render-last:external-pose", 5000L,
                    "主相机姿态捕获异常（本帧跳过）", e);
        }

        try {
            LaneRenderer.INSTANCE.render(mc, event.getPartialTicks(), System.nanoTime());
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Render", "render-last:lanes", 5000L,
                    "lane 渲染合成异常（本帧跳过）", e);
        }

        try {
            // 无人发布调色时 consume() 返回空列表并首行返回（零 GL 开销）。
            ColorAdjustPass.render(mc);
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Render", "render-last:color-adjust", 5000L,
                    "master 调色异常（本帧跳过）", e);
        }
    }
}
