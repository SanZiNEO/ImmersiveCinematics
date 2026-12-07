package com.immersivecinematics.immersive_cinematics.mixin;

import com.immersivecinematics.immersive_cinematics.trigger.client.LevelEventAudioPlayer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.sounds.SoundEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 世界事件「仅粒子」模式的点唱机状态入口门控。
 *
 * <p>{@code LevelRenderer.playStreamingMusic} 不只播放 / 停止声音，还会维护 {@code playingRecords}
 * 并通知附近实体 / 更新界面。只拦 {@code SoundManager.play/stop} 会留下错误的记录与状态；
 * 因此仅粒子模式下在入口整体取消，声音副作用一律不执行。仅声音模式不设此门控。
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererStreamingMusicGateMixin {

    @Inject(method = "playStreamingMusic(Lnet/minecraft/sounds/SoundEvent;Lnet/minecraft/core/BlockPos;)V",
            at = @At("HEAD"), cancellable = true)
    private void immersivecinematics_gateLevelEventStreamingMusic(SoundEvent sound, BlockPos pos, CallbackInfo ci) {
        if (LevelEventAudioPlayer.suppressSound()) {
            ci.cancel();
        }
    }
}
