package com.immersivecinematics.immersive_cinematics.mixin;

import com.immersivecinematics.immersive_cinematics.script.AudioListenerController;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import com.immersivecinematics.immersive_cinematics.util.FatalErrors;
import net.minecraft.client.Camera;
import net.minecraft.client.sounds.SoundEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * 音频听者（镜头侧）：在 {@code SoundEngine.updateSource} 入口换入相机快照。
 *
 * 相机听者（{@code meta.listener=camera} 且顶层实例有活跃 CAMERA clip）时，把传入相机替换为
 * {@link AudioListenerController#cameraListener()}——位置/朝向取自统一相机状态快照；其余情况原样放行。
 * 这里只替换听者相机，不改每个声音的衰减与混音：原版 {@code SoundEngine.play} 继续使用
 * {@code Sound.getAttenuationDistance()} 与分类音量，没有相机模式的 128 格下限。
 */
@Mixin(SoundEngine.class)
public abstract class SoundEngineMixin {

    @ModifyVariable(method = "updateSource", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private Camera immersivecinematics_listenerCamera(Camera camera) {
        try {
            if (AudioListenerController.isCameraListener()) {
                return AudioListenerController.cameraListener();
            }
            return camera;
        } catch (Exception e) {
            // Mixin 边界：听者代理构建失败 → 本次回落原版相机，限频留全栈供定位
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Audio", "listener:camera", 5000L,
                    "听者相机代理构建失败：本次回落原版相机", e);
            return camera;
        }
    }
}
