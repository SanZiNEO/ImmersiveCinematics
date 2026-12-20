package com.immersivecinematics.immersive_cinematics.mixin;

import com.immersivecinematics.immersive_cinematics.trigger.client.LevelEventAudioPlayer;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 世界事件「仅粒子」模式的声音入口屏蔽。
 *
 * <p>原版混合世界事件的声音有两条入口：{@code ClientLevel.playLocalSound} 既可能走
 * {@code SoundManager.play}，也可能因距离延迟走 {@code playDelayed}；部分事件还直接调用
 * {@code SoundManager.play}。两处都在本 mixin 拦，保证仅粒子模式不发出事件声音。
 * 只在 {@link LevelEventAudioPlayer} 的调用窗口内生效，其他声音路径原样放行。
 */
@Mixin(SoundManager.class)
public abstract class SoundManagerAudioGateMixin {

    @Inject(method = "play(Lnet/minecraft/client/resources/sounds/SoundInstance;)V",
            at = @At("HEAD"), cancellable = true)
    private void immersivecinematics_gateLevelEventSound(SoundInstance sound, CallbackInfo ci) {
        if (LevelEventAudioPlayer.suppressSound()) {
            ci.cancel();
        }
    }

    @Inject(method = "playDelayed(Lnet/minecraft/client/resources/sounds/SoundInstance;I)V",
            at = @At("HEAD"), cancellable = true)
    private void immersivecinematics_gateDelayedLevelEventSound(SoundInstance sound, int delay, CallbackInfo ci) {
        if (LevelEventAudioPlayer.suppressSound()) {
            ci.cancel();
        }
    }

    @Inject(method = "stop(Lnet/minecraft/client/resources/sounds/SoundInstance;)V",
            at = @At("HEAD"), cancellable = true)
    private void immersivecinematics_gateLevelEventSoundStop(SoundInstance sound, CallbackInfo ci) {
        if (LevelEventAudioPlayer.suppressSound()) {
            ci.cancel();
        }
    }
}
