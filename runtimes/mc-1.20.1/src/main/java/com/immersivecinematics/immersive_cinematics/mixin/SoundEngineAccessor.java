package com.immersivecinematics.immersive_cinematics.mixin;

import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.ChannelAccess;
import net.minecraft.client.sounds.SoundEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

/**
 * 原版 {@code SoundEngine} 的声道表访问器：{@code instanceToChannel} 把「已交给声音引擎的声音」
 * 映射到它自己的 {@code ChannelHandle}。{@code CinematicAudioChannels} 用精确的声音身份查表，
 * 只对该声音的声道下发暂停 / 恢复，不触碰全局暂停。
 */
@Mixin(SoundEngine.class)
public interface SoundEngineAccessor {

    @Accessor("instanceToChannel")
    Map<SoundInstance, ChannelAccess.ChannelHandle> immersivecinematics$instanceToChannel();
}
