package com.immersivecinematics.immersive_cinematics.script;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.immersivecinematics.immersive_cinematics.api.CameraApi;
import com.immersivecinematics.immersive_cinematics.api.CameraState;
import com.immersivecinematics.immersive_cinematics.camera.CameraManager;
import com.immersivecinematics.immersive_cinematics.camera.PlaybackInstance;
import net.minecraft.client.Minecraft;
import net.minecraft.util.math.Vec3d;

/**
 * 音频听者控制：脚本 {@code meta.listener == "camera"} → 听者=镜头（{@link #getListenerPosition()} 取自统一相机
 * 状态快照）；{@code == "player"}（默认）→ 听者=玩家（{@link #getListenerPosition()} 取玩家位置）。
 *
 * <p>1.12.2 的 {@code SoundHandler.setListener(Entity, float)} / Paulscode {@code SoundSystem} 没有 1.20 的
 * {@code Camera} 代理对象；听者坐标覆盖由 1.12 音频 Mixin 以 {@link #getListenerPosition()} 交给
 * {@code SoundSystem.setListenerPosition}，不再构造 {@code Camera} 代理。</p>
 */
public final class AudioListenerController {

    /** 相机只读查询面（{@link CameraApi}）；非查询面方法仍走门面。 */
    private static final CameraApi CAMERA = CameraManager.INSTANCE;

    private static CinematicScript cachedScript;
    private static String cachedListener = "player";

    private AudioListenerController() {}

    /** 是否需要在听者更新时把听者覆盖为玩家（仅过场激活且有效听者不是相机） */
    public static boolean shouldOverride() {
        // 与 isCameraListener() 同一口径（顶层实例），二者恒互补：
        // 有效听者不是相机 → 覆盖为玩家；是相机 → 覆盖为镜头代理（cameraListener）。
        return CAMERA.isActive() && !isCameraListener();
    }

    /**
     * 是否听者=相机（用于环境音采样点重定向）。
     * 口径（后来者居上）：听者由顶层实例（启动最晚的活跃实例）决定——既读它的 {@code meta.listener}，也只看它自身
     * 本帧是否有活跃 CAMERA clip（{@link CameraManager#topInstanceHasActiveCameraClip()}），而不是全实例并集：
     * 并集会让下层实例的 CAMERA clip 把顶层自身没有 CAMERA clip 时的听者误判为 camera。
     * 必须同时有活跃 CAMERA clip：顶层实例没有 CAMERA clip 时其 {@code meta.listener=camera} 也回落 player——
     * 与画面没有 lane 覆盖（= 原版玩家视角）时听者落在玩家一致。
     */
    public static boolean isCameraListener() {
        return CAMERA.isActive()
                && CameraManager.INSTANCE.topInstanceHasActiveCameraClip()
                && "camera".equals(listenerMode());
    }

    /** 当前听者世界坐标：camera → 镜头位置；player → 玩家位置 */
    public static Vec3d getListenerPosition() {
        CameraState state = CAMERA.getCameraState();
        if (isCameraListener() && state != null) {
            return state.position();
        }
        Minecraft mc = Minecraft.getMinecraft();
        return mc.player != null ? mc.player.getPositionVector() : Vec3d.ZERO;
    }

    private static String listenerMode() {
        PlaybackInstance instance = CameraManager.INSTANCE.activeInstance();
        CinematicScript script = instance != null ? instance.script() : null;
        if (script == null) return "player";
        // 按脚本对象刷新：同一 id 的脚本被编辑器增量替换后，listener 变化也能生效
        if (script != cachedScript) {
            cachedScript = script;
            cachedListener = "player";
            String raw = script.getRawJson();
            if (raw != null && !raw.isEmpty()) {
                try {
                    JsonObject root = new JsonParser().parse(raw).getAsJsonObject();
                    if (root.has("meta") && root.get("meta").isJsonObject()) {
                        JsonObject meta = root.getAsJsonObject("meta");
                        if (meta.has("listener")) {
                            cachedListener = meta.get("listener").getAsString();
                        }
                    }
                } catch (RuntimeException ignored) {
                    // rawJson 异常时按默认 player 处理，不影响正常播放
                }
            }
        }
        return cachedListener;
    }
}
