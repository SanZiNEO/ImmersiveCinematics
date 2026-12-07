package com.immersivecinematics.immersive_cinematics.mixin;

import com.immersivecinematics.immersive_cinematics.script.AudioListenerController;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import com.immersivecinematics.immersive_cinematics.util.FatalErrors;
import net.minecraft.client.Camera;
import net.minecraft.client.sounds.SoundManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * 音频听者（玩家侧）：把 {@code SoundEngine.updateSource} 的听者相机换成玩家代理。
 *
 * 原版 {@code Minecraft.tick} 传的是玩家相机（{@code getMainCamera()}）；过场激活且有效听者不是相机时，
 * 渲染相机可能被相机轨接管，必须显式换成 {@link AudioListenerController#playerCamera()}，
 * 保证切回玩家听者后收音仍在玩家位置/视线。{@code meta.listener=camera} 的镜头快照替换由
 * {@code SoundEngineMixin} 在 {@code SoundEngine.updateSource} 入口完成。
 * 无活跃过场时原样放行（零差异）。
 */
@Mixin(SoundManager.class)
public class SoundManagerMixin {

    @ModifyArg(method = "updateSource", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/sounds/SoundEngine;updateSource(Lnet/minecraft/client/Camera;)V"), index = 0)
    private Camera immersivecinematics_listenerCamera(Camera camera) {
        try {
            if (AudioListenerController.shouldOverride()) {
                return AudioListenerController.playerCamera();
            }
            return camera;
        } catch (Exception e) {
            // Mixin 边界：听者代理构建失败 → 本次回落原版相机，限频留全栈供定位
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Audio", "listener:player", 5000L,
                    "玩家听者相机代理构建失败：本次回落原版相机", e);
            return camera;
        }
    }
}
