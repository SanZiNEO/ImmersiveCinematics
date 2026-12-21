package com.immersivecinematics.immersive_cinematics.mixin;

import com.immersivecinematics.immersive_cinematics.trigger.client.LevelEventAudioPlayer;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * 世界事件「仅声音」模式的粒子入口屏蔽。
 *
 * <p>原版混合世界事件的粒子最终落在两处：普通粒子走 {@code createParticle}，方块破坏粒子走
 * {@code destroy}。仅声音模式下拦这两处即可复用原版声音处理而不产生额外粒子。
 * 只在 {@link LevelEventAudioPlayer} 的调用窗口内生效，其他粒子路径（含仅粒子模式）原样放行。
 */
@Mixin(ParticleEngine.class)
public abstract class ParticleEngineAudioGateMixin {

    @Inject(method = "createParticle(Lnet/minecraft/core/particles/ParticleOptions;DDDDDD)Lnet/minecraft/client/particle/Particle;",
            at = @At("HEAD"), cancellable = true)
    private void immersivecinematics_gateLevelEventParticle(ParticleOptions options,
                                                            double x, double y, double z,
                                                            double xSpeed, double ySpeed, double zSpeed,
                                                            CallbackInfoReturnable<Particle> cir) {
        if (LevelEventAudioPlayer.suppressParticles()) {
            cir.setReturnValue(null);
        }
    }

    @Inject(method = "destroy(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;)V",
            at = @At("HEAD"), cancellable = true)
    private void immersivecinematics_gateLevelEventDestroyParticle(BlockPos pos, BlockState state, CallbackInfo ci) {
        if (LevelEventAudioPlayer.suppressParticles()) {
            ci.cancel();
        }
    }
}
