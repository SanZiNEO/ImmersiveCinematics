package com.immersivecinematics.immersive_cinematics.mixin;

import com.immersivecinematics.immersive_cinematics.client.lane.ViewScope;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Redirect;

/** A single display frame can have multiple cameras; PER_FRAME uniform uploads still need to run per pass. */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.gl.program.ProgramUniforms", remap = false)
public class IrisUniformPassMixin {

    @Redirect(method = "update", at = @At(value = "INVOKE", target =
            "Lnet/irisshaders/iris/uniforms/SystemTimeUniforms$FrameCounter;getAsInt()I"))
    private int ic$uniformRefreshKey(@Coerce Object counter) {
        return ViewScope.uniformPass();
    }
}
