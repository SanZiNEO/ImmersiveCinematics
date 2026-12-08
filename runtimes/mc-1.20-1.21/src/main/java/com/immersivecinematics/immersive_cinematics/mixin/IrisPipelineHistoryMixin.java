package com.immersivecinematics.immersive_cinematics.mixin;

import com.immersivecinematics.immersive_cinematics.client.lane.ShaderCompat;
import com.immersivecinematics.immersive_cinematics.client.lane.ViewScope;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Use Iris's actual clear boundaries: beginLevelRendering itself already executes shader passes. */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.IrisRenderingPipeline", remap = false)
public class IrisPipelineHistoryMixin {

    @Inject(method = "beginLevelRendering", at = @At("HEAD"))
    private void ic$bindView(CallbackInfo ci) {
        ViewScope.onPipelineBegin(this);
    }

    @Inject(method = "beginLevelRendering", at = @At(value = "INVOKE",
            target = "Lnet/irisshaders/iris/uniforms/FrameUpdateNotifier;onNewFrame()V"))
    private void ic$restoreAfterShadowClear(CallbackInfo ci) {
        ViewScope.afterShadowClear();
    }

    @Inject(method = "beginLevelRendering", at = @At(value = "FIELD",
            target = "Lnet/irisshaders/iris/pipeline/IrisRenderingPipeline;isMainBound:Z"))
    private void ic$restoreAfterColorClear(CallbackInfo ci) {
        ViewScope.afterColorClear();
    }

    @Inject(method = "finalizeLevelRendering", at = @At("RETURN"))
    private void ic$completeView(CallbackInfo ci) {
        ViewScope.onPipelineFinalized(this);
    }

    @Inject(method = "destroy", at = @At("HEAD"))
    private void ic$releaseViewHistory(CallbackInfo ci) {
        ShaderCompat.destroyPipeline(this);
    }
}
