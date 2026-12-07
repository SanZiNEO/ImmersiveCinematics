package com.immersivecinematics.immersive_cinematics.mixin;

import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.client.sounds.SoundManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 原版 {@code SoundManager} 的内部引擎访问器（{@code soundEngine} 为私有终态）。
 * 仅用于按声音身份拿到 {@code SoundEngine}，再由 {@link SoundEngineAccessor} 查声道。
 */
@Mixin(SoundManager.class)
public interface SoundManagerAccessor {

    @Accessor("soundEngine")
    SoundEngine immersivecinematics$soundEngine();
}
