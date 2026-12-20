package com.immersivecinematics.immersive_cinematics.mixin;

import com.immersivecinematics.immersive_cinematics.client.lane.LaneRenderer;
import net.minecraft.client.particle.ParticleEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * lane 内容开关：粒子。原版 {@code LevelRenderer.renderLevel} 在 translucent 段前后各调一次
 * {@code particleEngine.render(...)}——两处都在这里统一拦掉，避免逐调用点 {@code @Redirect}。
 * 非 lane pass 恒放行（主画面不受内容开关影响）。
 *
 * 平台差异：1.21.1 原版只有 3 参 {@code render(LightTexture, Camera, float)}；NeoForge 打补丁后
 * {@code LevelRenderer} 直接调用 5 参
 * {@code render(LightTexture, Camera, float, @Nullable Frustum, Predicate<ParticleRenderType>)}，
 * 3 参重载仅作为兼容委托。省略描述符按方法名匹配全部重载，两个加载器上的 lane 粒子开关都生效。
 */
@Mixin(ParticleEngine.class)
public abstract class ParticleEngineMixin {

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void ic$laneContentSwitch(CallbackInfo ci) {
        if (!LaneRenderer.shouldRenderParticles()) {
            ci.cancel();
        }
    }
}
