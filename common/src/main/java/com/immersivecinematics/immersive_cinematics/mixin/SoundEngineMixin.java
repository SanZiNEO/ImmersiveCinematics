package com.immersivecinematics.immersive_cinematics.mixin;

import com.immersivecinematics.immersive_cinematics.script.AudioListenerController;
import com.immersivecinematics.immersive_cinematics.script.CinematicAudioChannels;
import com.immersivecinematics.immersive_cinematics.script.CinematicAudioInstance;
import com.immersivecinematics.immersive_cinematics.script.CinematicSoundChannel;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import com.immersivecinematics.immersive_cinematics.util.FatalErrors;
import net.minecraft.client.Camera;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.ChannelAccess;
import net.minecraft.client.sounds.SoundEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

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

    /**
     * 声音交给声道时先登记身份（#16 单声道暂停 / 恢复的入口）。
     *
     * <p>必须早于 {@code SoundEngine.play} 里第一次 {@code ChannelHandle.execute}：声道任务按提交顺序
     * 执行，登记任务先入队，之后流 future 的「attachBufferStream + play」才能读到准确的控制状态。
     * 所有声音都要登记一次（声道来自对象池，必须复位上一个声音的暂停 / 停止控制位）；
     * 非本模组声音的 {@code owner} 仅用于复位，不参与任何暂停判定。</p>
     */
    @Inject(method = "play(Lnet/minecraft/client/resources/sounds/SoundInstance;)V",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/sounds/ChannelAccess$ChannelHandle;execute(Ljava/util/function/Consumer;)V",
                    ordinal = 0,
                    shift = At.Shift.BEFORE))
    private void immersivecinematics_attachChannelOwner(SoundInstance sound, CallbackInfo ci) {
        try {
            ChannelAccess.ChannelHandle handle = ((SoundEngineAccessor) this)
                    .immersivecinematics$instanceToChannel().get(sound);
            if (handle != null) {
                // 所有声音都要复位声道控制位；只有本模组的声音登记身份（避免对象池里的声道持有无关声音）
                boolean controlled = sound instanceof CinematicAudioInstance
                        || CinematicAudioChannels.isControlled(sound);
                handle.execute(channel -> {
                    if (channel instanceof CinematicSoundChannel cinematic) {
                        cinematic.immersivecinematics$attach(controlled ? sound : null);
                    }
                });
            }
        } catch (RuntimeException e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Audio", "channel:attach", 5000L,
                    "原版声道身份登记失败（本次暂停 / 恢复可能不生效）", e);
        }
    }

    /**
     * 精确停止：在 {@code SoundEngine.stop} 返回前（即异步 stop 任务入队之前）同步摘下控制记录
     * 并发布终止身份。流 future 的迟到回调若排在 stop 任务之前执行，{@code ChannelMixin.play}
     * 仍会按精确声音身份拦下起播，不会复活；暂停意图也不会留给下一轮。
     */
    @Inject(method = "stop(Lnet/minecraft/client/resources/sounds/SoundInstance;)V", at = @At("HEAD"))
    private void immersivecinematics_forgetStoppedSound(SoundInstance sound, CallbackInfo ci) {
        CinematicAudioChannels.forget(sound);
    }
}
