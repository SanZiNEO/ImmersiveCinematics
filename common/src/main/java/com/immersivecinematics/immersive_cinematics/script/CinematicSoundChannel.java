package com.immersivecinematics.immersive_cinematics.script;

import net.minecraft.client.resources.sounds.SoundInstance;

/**
 * 原版 {@code com.mojang.blaze3d.audio.Channel} 的单声道控制面（由 {@code ChannelMixin} 实现）。
 *
 * <p>只由 {@link CinematicAudioChannels} 在声音引擎执行线程上调用：声道对象来自对象池，
 * 每次交给新声音前必须复位控制位，避免把上一个声音的暂停状态带给下一个声音。</p>
 */
public interface CinematicSoundChannel {

    /** 声音交给该声道时登记身份并复位控制位（每次 {@code SoundEngine.play} 都会先于取流执行）。 */
    void immersivecinematics$attach(SoundInstance owner);

    /** 冻结该声道；稍后到达的流起播请求会被扣住，直到恢复。 */
    void immersivecinematics$pause();

    /** 解冻：已扣住的起播请求在此补发，已暂停的声道原地继续（不重播）。 */
    void immersivecinematics$resume();
}
