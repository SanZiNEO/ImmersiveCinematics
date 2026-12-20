package com.immersivecinematics.immersive_cinematics.mixin;

import com.immersivecinematics.immersive_cinematics.script.CinematicAudioChannels;
import com.immersivecinematics.immersive_cinematics.script.CinematicSoundChannel;
import com.mojang.blaze3d.audio.Channel;
import net.minecraft.client.resources.sounds.SoundInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 单声道控制位（#16）：原版 {@code Channel} 没有「暂停意图」的持久状态，
 * {@code pause()} 在声道尚未播放时是空操作。流 future 稍后才调 {@code play()}，
 * 因此在 {@code play()} 入口按声音身份与声道控制位拦住，保证暂停期间不会自行发声；
 * 恢复时补发被扣住的起播或原地 {@code unpause}。
 *
 * <p>声道对象来自对象池：{@code attach(owner)} 在每次 {@code SoundEngine.play} 的首个声道任务里
 * 复位所有控制位，避免把上一个声音的状态带给下一个声音。{@code stop()} 置停止位，
 * 停止后迟到的流回调也不能再起播。被暂停扣住、尚未 play 的声道保持 {@code AL_INITIAL}；
 * 原版 {@code ChannelAccess} 只回收 {@code AL_STOPPED} 的声道，因此同一句柄可在恢复时补发起播。</p>
 */
@Mixin(Channel.class)
public abstract class ChannelMixin implements CinematicSoundChannel {

    @Unique
    private SoundInstance immersivecinematics$owner;

    @Unique
    private boolean immersivecinematics$paused;

    /** 暂停期间被扣住的起播请求（流已到达但没能起播）。 */
    @Unique
    private boolean immersivecinematics$suppressed;

    @Unique
    private boolean immersivecinematics$stopped;

    @Override
    public void immersivecinematics$attach(SoundInstance owner) {
        this.immersivecinematics$owner = owner;
        this.immersivecinematics$paused = false;
        this.immersivecinematics$suppressed = false;
        this.immersivecinematics$stopped = owner != null && CinematicAudioChannels.isStopped(owner);
        if (owner != null && CinematicAudioChannels.isPaused(owner)) {
            this.immersivecinematics$paused = true;
        }
    }
    @Override
    public void immersivecinematics$pause() {
        if (this.immersivecinematics$stopped) {
            return;
        }
        this.immersivecinematics$paused = true;
        ((Channel) (Object) this).pause();
    }

    @Override
    public void immersivecinematics$resume() {
        SoundInstance owner = this.immersivecinematics$owner;
        if (this.immersivecinematics$stopped
                || (owner != null && CinematicAudioChannels.isStopped(owner))) {
            return;
        }
        this.immersivecinematics$paused = false;
        if (this.immersivecinematics$suppressed) {
            this.immersivecinematics$suppressed = false;
            ((Channel) (Object) this).play();
        } else {
            ((Channel) (Object) this).unpause();
        }
    }

    @Inject(method = "play", at = @At("HEAD"), cancellable = true)
    private void immersivecinematics_gatePlay(CallbackInfo ci) {
        SoundInstance owner = this.immersivecinematics$owner;
        if (this.immersivecinematics$stopped
                || this.immersivecinematics$paused
                || (owner != null && (CinematicAudioChannels.isPaused(owner)
                        || CinematicAudioChannels.isStopped(owner)))) {
            // 流已到达但当前控制状态不允许发声：扣住，恢复时再补发；终止身份则永不补发
            this.immersivecinematics$suppressed = true;
            ci.cancel();
        }
    }

    /**
     * 我们的暂停意图优先于全局恢复：声音仍处于本实例暂停态时，原版全局 {@code unpause}
     * （例如窗口失焦后恢复）不能把这一条声道解开。
     */
    @Inject(method = "unpause", at = @At("HEAD"), cancellable = true)
    private void immersivecinematics_gateUnpause(CallbackInfo ci) {
        SoundInstance owner = this.immersivecinematics$owner;
        if (this.immersivecinematics$stopped
                || this.immersivecinematics$paused
                || (owner != null && (CinematicAudioChannels.isPaused(owner)
                        || CinematicAudioChannels.isStopped(owner)))) {
            ci.cancel();
        }
    }

    @Inject(method = "stop", at = @At("HEAD"))
    private void immersivecinematics_markStopped(CallbackInfo ci) {
        this.immersivecinematics$stopped = true;
        this.immersivecinematics$suppressed = false;
        // 不再持有声音身份：停止后迟到的流回调由 stopped 位拦截，声道可安全回到对象池
        this.immersivecinematics$owner = null;
    }
}
