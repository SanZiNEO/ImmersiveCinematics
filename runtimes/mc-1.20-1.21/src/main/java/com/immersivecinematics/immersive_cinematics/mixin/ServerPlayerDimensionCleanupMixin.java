package com.immersivecinematics.immersive_cinematics.mixin;

import com.immersivecinematics.immersive_cinematics.trigger.server.AudioListenerServerState;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 玩家换维度时立即清除相机听者位置。
 *
 * <p>{@code AudioListenerServerState} 的记录带捕获维度；如果只依赖下一次声音广播时懒清理，
 * 玩家在新维度里的一段时间会继续带着旧维度的镜头坐标。
 *
 * <p>只注入 {@code ServerPlayer#setServerLevel}：Forge 把单参
 * {@code changeDimension(ServerLevel)} 合成为双参版本，因此单参方法并不由
 * {@code ServerPlayer} 声明；而 Fabric/原版的 {@code changeDimension} 与两个平台共有的
 * 跨维度 {@code teleportTo(ServerLevel, ...)} 在真正换 level 前都会经过
 * {@code setServerLevel}。同维度时目标维度与当前维度相同，比较不成立，因此不会误清
 * 相机听者。HEAD 处 {@code player.level()} 仍是旧维度，便于与目标维度比较。
 */
@Mixin(ServerPlayer.class)
public abstract class ServerPlayerDimensionCleanupMixin {

    @Inject(method = "setServerLevel(Lnet/minecraft/server/level/ServerLevel;)V", at = @At("HEAD"))
    private void immersivecinematics_clearAudioListenerOnServerLevelChange(ServerLevel target, CallbackInfo ci) {
        ServerPlayer player = (ServerPlayer) (Object) this;
        if (target != null && !player.level().dimension().equals(target.dimension())) {
            AudioListenerServerState.clear(player.getUUID());
        }
    }
}
