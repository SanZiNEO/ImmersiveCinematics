package com.immersivecinematics.immersive_cinematics.mixin;

import com.immersivecinematics.immersive_cinematics.client.lane.ViewStateCapture;
import net.irisshaders.iris.uniforms.CameraUniforms;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 只在 pipeline 工厂作用域内登记 CameraPositionTracker，不覆盖其他 pipeline 的 tracker。
 */
@Mixin(value = CameraUniforms.CameraPositionTracker.class, remap = false)
public class IrisCameraTrackerCaptureMixin {

    @Inject(method = "<init>", at = @At("RETURN"), remap = false)
    private void ic$register(CallbackInfo ci) {
        ViewStateCapture.registerTracker(this);
    }
}
