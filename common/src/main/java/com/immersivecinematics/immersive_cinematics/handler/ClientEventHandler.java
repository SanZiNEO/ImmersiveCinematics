package com.immersivecinematics.immersive_cinematics.handler;

import com.immersivecinematics.immersive_cinematics.camera.CameraManager;
import com.immersivecinematics.immersive_cinematics.api.PlaybackApi;
import com.immersivecinematics.immersive_cinematics.client.dimension.DimensionViews;
import com.immersivecinematics.immersive_cinematics.client.lane.CameraLeasePool;
import com.immersivecinematics.immersive_cinematics.client.lane.ScriptLaneDriver;
import com.immersivecinematics.immersive_cinematics.control.CinematicKeyBindings;
import com.immersivecinematics.immersive_cinematics.control.SkipHudRenderer;
import com.immersivecinematics.immersive_cinematics.editor.EditorManager;
import com.immersivecinematics.immersive_cinematics.overlay.CinematicOverlay;
import com.immersivecinematics.immersive_cinematics.trigger.client.AudioListenerReporter;
import com.immersivecinematics.immersive_cinematics.trigger.client.CameraCenterReporter;
import com.immersivecinematics.immersive_cinematics.trigger.client.CameraViewReporter;
import com.immersivecinematics.immersive_cinematics.trigger.client.ClientEntitySelectorCache;
import com.immersivecinematics.immersive_cinematics.trigger.client.ClientScriptReceiver;
import com.immersivecinematics.immersive_cinematics.trigger.client.ServerPlaybackReceiptObserver;
import com.immersivecinematics.immersive_cinematics.trigger.network.AckTracker;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import com.immersivecinematics.immersive_cinematics.util.FatalErrors;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;

/**
 * 客户端事件处理：把平台事件翻译成相机 / 按键 / 覆盖层的调用。
 *
 * 只保留纯逻辑；平台（Fabric/Forge）负责把原生事件转发到这里。
 */
public final class ClientEventHandler {

    /** 日志通道名固定为 {@code ImmersiveCinematics/Client}。 */
    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/Client");

    /** 平台注册按键绑定的回调（各加载器注册表 API 不同，由平台实现）。 */
    @FunctionalInterface
    public interface KeyMappingRegistrar {
        /** 把单个按键绑定交给平台注册表。 */
        void register(KeyMapping keyMapping);
    }

    /** 上一 tick 是否在世界内；只在「进入 → 退出」这一次跳变做清理，避免无世界时每 tick 重试。 */
    private static boolean inWorld = false;

    private ClientEventHandler() {}

    /** 客户端初始化：确保资源目录与 scripts 目录存在（编辑器首次保存时无需再建），并安装联机播放回执观察者。 */
    public static void onClientInit() {
        com.immersivecinematics.immersive_cinematics.util.ResourcePath.ensureDir();
        Path scriptsDir = Minecraft.getInstance().gameDirectory.toPath()
                .resolve("immersive_cinematics").resolve("scripts");
        try {
            java.nio.file.Files.createDirectories(scriptsDir);
        } catch (Exception e) {
            // 目录建不出来时编辑器保存必然失败，先留 WARN（含路径）便于定位
            LOGGER.warn("创建脚本目录失败: {}（编辑器保存将不可用）", scriptsDir, e);
        }
        // 联机播放回执观察者：两个平台既有初始化路径都会走到这里，保证起播前已安装（重复初始化按身份去重）。
        PlaybackApi.get().registerObserver(ServerPlaybackReceiptObserver.INSTANCE);
    }

    /** 注册本 mod 的全部按键：跳过键始终注册；编辑器相关按键按总开关门控（关闭时不注册）。 */
    public static void registerKeyMappings(KeyMappingRegistrar registrar) {
        registrar.register(CinematicKeyBindings.SKIP_KEY);
        if (!EditorManager.INSTANCE.isEnabled()) return;
        // 编辑器相关按键（预览屏打开 + 飞控；游戏内 Java 编辑器退役后仅剩这些）
        registrar.register(CinematicKeyBindings.EDITOR_FLIGHT);
        registrar.register(CinematicKeyBindings.EDITOR_OPEN);
        registrar.register(CinematicKeyBindings.EDITOR_FLIGHT_FOV_IN);
        registrar.register(CinematicKeyBindings.EDITOR_FLIGHT_FOV_OUT);
        registrar.register(CinematicKeyBindings.EDITOR_FLIGHT_ZOOM_IN);
        registrar.register(CinematicKeyBindings.EDITOR_FLIGHT_ZOOM_OUT);
        registrar.register(CinematicKeyBindings.EDITOR_FLIGHT_ROLL_LEFT);
        registrar.register(CinematicKeyBindings.EDITOR_FLIGHT_ROLL_RIGHT);
        registrar.register(CinematicKeyBindings.EDITOR_FLIGHT_MODE);
        registrar.register(CinematicKeyBindings.EDITOR_FLIGHT_RESET_OPTICS);
    }

    /**
     * 每 tick 驱动相机、按键、触发相关客户端组件。
     *
     * 无世界而相机仍活跃（如退出世界时平台漏发停播）→ emergencyStop，否则相机状态会跨世界残留，
     * 进入下一个存档时直接接管视角。退出世界的那一次跳变同时清 ACK / 选择器缓存 / 相机中心 / 跳过投票，
     * 避免旧世界状态跨存档残留。
     */
    public static void onClientTick(Minecraft mc) {
        try {
            CameraManager.INSTANCE.tick();
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Client", "client-tick:camera", 5000L,
                    "客户端 tick 相机驱动异常（本 tick 跳过，后续子系统继续）", e);
        }
        try {
            CinematicKeyBindings.onClientTick();
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Client", "client-tick:keybindings", 5000L,
                    "客户端 tick 按键处理异常（本 tick 跳过，后续子系统继续）", e);
        }
        try {
            CameraCenterReporter.INSTANCE.tick(mc);
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Client", "client-tick:camera-center", 5000L,
                    "客户端 tick 相机中心上报异常（本 tick 跳过，后续子系统继续）", e);
        }
        try {
            CameraViewReporter.INSTANCE.tick(mc);
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Client", "client-tick:camera-view", 5000L,
                    "客户端 tick 跨维度视图上报异常（本 tick 跳过，后续子系统继续）", e);
        }
        try {
            // 跨维度目标视图的实体插值 / 动画 / 末影龙部件：只 tick 实体，不推进时间 / 天气 / 区块
            DimensionViews.tick(mc);
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Client", "client-tick:dimension-entities", 5000L,
                    "客户端 tick 跨维度视图实体推进异常（本 tick 跳过，后续子系统继续）", e);
        }
        try {
            AudioListenerReporter.INSTANCE.tick(mc);
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Client", "client-tick:audio-listener", 5000L,
                    "客户端 tick 音频监听上报异常（本 tick 跳过，后续子系统继续）", e);
        }
        try {
            AckTracker.tick();
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Client", "client-tick:ack", 5000L,
                    "客户端 tick ACK 重发异常（本 tick 跳过，后续子系统继续）", e);
        }

        if (mc.level != null) {
            inWorld = true;
            return;
        }
        // 正常路径只在「进入世界 → 退出世界」跳变时清理；相机仍活跃时保留原兜底
        // （平台漏发停播 / 进入无世界状态），避免相机状态跨存档残留。
        if (!inWorld && !CameraManager.INSTANCE.isActive()) return;
        try {
            EditorManager.INSTANCE.onWorldExit();
            if (CameraManager.INSTANCE.isActive()) {
                CameraManager.INSTANCE.emergencyStop();
            }
            // 相机租约兜底：实例停止已逐个归还，这里再收一次口（平台漏发停播 / 异常路径）
            CameraLeasePool.releaseAll();
            // 链输出回退 lane 无租约：世界退出没有下一帧，这里直接释放它的视角快照
            ScriptLaneDriver.releaseFallbackViewState();
            // 跨维度视图持有独立 ClientLevel / LevelRenderer / 区块网格：不释放会跨存档泄漏
            DimensionViews.closeAll();
            AckTracker.clear();
            ClientEntitySelectorCache.clear();
            CameraCenterReporter.INSTANCE.reset();
            CameraViewReporter.INSTANCE.reset();
            ClientScriptReceiver.resetSkipVote();
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Client", "client-tick:world-exit", 5000L,
                    "退出世界清理异常（相机/跨维度视图/ACK/选择器缓存/相机中心/跳过投票）：已尽力清理，游戏继续运行", e);
        } finally {
            inWorld = false;
        }
    }

    /** HUD 渲染：电影覆盖层 + 跳过提示，均在 GUI 缩放坐标系下绘制。 */
    public static void onRenderHud(GuiGraphics graphics) {
        Minecraft mc = Minecraft.getInstance();
        CinematicOverlay.render(graphics,
                mc.getWindow().getGuiScaledWidth(),
                mc.getWindow().getGuiScaledHeight());
        SkipHudRenderer.render(graphics);
    }
}
