package com.immersivecinematics.immersive_cinematics.mixin;

import com.immersivecinematics.immersive_cinematics.client.lane.ViewScope;
import com.immersivecinematics.immersive_cinematics.client.lane.ViewStateCapture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.function.Function;

/** PipelineManager is the common Iris/Oculus boundary for new and already cached dimension pipelines. */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.PipelineManager", remap = false)
public class IrisPipelineManagerMixin {

    @Redirect(method = "preparePipeline", at = @At(value = "INVOKE",
            target = "Ljava/util/function/Function;apply(Ljava/lang/Object;)Ljava/lang/Object;"))
    private Object ic$capturePipelineUniforms(Function<Object, Object> factory, Object dimension) {
        return ViewStateCapture.createPipeline(factory, dimension);
    }

    @Inject(method = "preparePipeline", at = @At("RETURN"))
    private void ic$bindLanePipeline(CallbackInfoReturnable<Object> cir) {
        ViewScope.onPipelinePrepared(cir.getReturnValue());
    }
}
