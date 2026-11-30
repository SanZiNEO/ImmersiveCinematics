package com.immersivecinematics.immersive_cinematics.mixin;

import com.immersivecinematics.immersive_cinematics.camera.CameraManager;
import com.immersivecinematics.immersive_cinematics.camera.PlaybackInstance;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import com.immersivecinematics.immersive_cinematics.util.FatalErrors;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** 在原版碰撞、脚步、自动跳跃和行走动画链路之前替换本地玩家的 SELF 位移。 */
@Mixin(LocalPlayer.class)
public class LocalPlayerMixin {

    @ModifyVariable(method = "move", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private Vec3 cinematicPlayerMove(Vec3 vanilla, MoverType type) {
        if (type != MoverType.SELF) return vanilla;
        PlaybackInstance instance = CameraManager.INSTANCE.activeInstance();
        if (instance == null || !instance.allowsPlayerControl()) return vanilla;
        try {
            return instance.player().getPlayerMovement().constrainMovement((LocalPlayer) (Object) this, vanilla);
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Input", "player-move:" + instance.scriptId(), 5000L,
                    "玩家位移控制失败（scriptId=" + instance.scriptId()
                            + ", instanceId=" + instance.instanceId() + "）：保留原版位移", e);
            return vanilla;
        }
    }
}
