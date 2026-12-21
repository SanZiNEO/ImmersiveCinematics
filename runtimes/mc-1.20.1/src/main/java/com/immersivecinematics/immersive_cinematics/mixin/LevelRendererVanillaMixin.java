package com.immersivecinematics.immersive_cinematics.mixin;

import com.immersivecinematics.immersive_cinematics.api.CameraState;
import com.immersivecinematics.immersive_cinematics.client.dimension.DimensionViews;
import com.immersivecinematics.immersive_cinematics.client.lane.LaneRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * 原版 {@code setupRender} 专属挂点：调整区块网格的视图中心。
 *
 * Sodium / Rubidium / Embeddium 会 {@code @Overwrite} 原版 {@code setupRender}，直接注入必然撞车；
 * 检测到它们时由 MixinPlugin 跳过本类，改走它们基于 {@code Camera} / {@code Frustum} 的优化路径——
 * {@code CameraMixin} 已把虚拟相机写进 {@code Camera}，它们的 {@code Viewport} / {@code setupTerrain}
 * 会跟着该相机走。
 *
 * lane 相机在实心方块内的地形遮挡判定由 {@link LevelRendererMixin} 处理，原版与优化模组均生效。
 */
@Mixin(LevelRenderer.class)
public class LevelRendererVanillaMixin {

    // ===== 视图中心（lane pass 用本 lane 相机；非 lane pass 用共享网格中心）=====

    @ModifyVariable(method = "setupRender", require = 0, at = @At(value = "INVOKE_ASSIGN",
            target = "Lnet/minecraft/client/player/LocalPlayer;getX()D"), ordinal = 0)
    private double immersivecinematics_cameraSectionX(double coord) {
        Vec3 v = cinematicViewCenter();
        return v != null ? v.x : coord;
    }

    @ModifyVariable(method = "setupRender", require = 0, at = @At(value = "INVOKE_ASSIGN",
            target = "Lnet/minecraft/client/player/LocalPlayer;getY()D"), ordinal = 1)
    private double immersivecinematics_cameraSectionY(double coord) {
        Vec3 v = cinematicViewCenter();
        return v != null ? v.y : coord;
    }

    @ModifyVariable(method = "setupRender", require = 0, at = @At(value = "INVOKE_ASSIGN",
            target = "Lnet/minecraft/client/player/LocalPlayer;getZ()D"), ordinal = 2)
    private double immersivecinematics_cameraSectionZ(double coord) {
        Vec3 v = cinematicViewCenter();
        return v != null ? v.z : coord;
    }

    /**
     * 本帧视图中心；{@code null} = 用原版玩家坐标。
     *
     * lane pass 内：该 lane 的渲染器必须跟随它自己那条 lane 的相机（{@code activeLaneState}），
     * 否则该 lane 的区块网格会按玩家位置搬动。每条 lane 都是独立相机，不存在一个中心服务所有相机。
     *
     * 非 lane pass（玩家主视角）：共享的 {@code ViewArea} 网格整帧只有一份，不能逐 pass 换中心；这里取
     * 本帧合成顺序末位 lane 的相机位置作为共享网格中心，且只在该 lane 不跨维度时生效——跨维度 lane 的画面
     * 由目标渲染器自己的区块网格提供，不能把主世界网格拖到另一个维度（否则主世界区块全部置脏 / 缺块）。
     * 这个共享网格中心不是「主相机」，也不参与服务端 {@code CameraCenterManager} 的当前维度中心上报
     * （后者由 {@code CameraCenterReporter} 按当前维度第一条 lane 选择）。
     *
     * lane 表在本帧世界渲染之前就已注册（帧驱动 + lane 注册挂在 {@code GameRenderer.render} 的 HEAD），
     * 所以这里读到的是本帧的相机位置，不会滞后一帧。
     */
    private static Vec3 cinematicViewCenter() {
        if (LaneRenderer.isRenderingLane()) {
            CameraState laneState = LaneRenderer.activeLaneState();
            return laneState != null ? laneState.position() : null;
        }
        LaneRenderer.Lane lane = LaneRenderer.INSTANCE.topLane();
        if (lane == null) {
            return null;
        }
        String dimension = lane.dimension();
        if (dimension != null && !dimension.isEmpty()) {
            Minecraft mc = Minecraft.getInstance();
            if (!dimension.equals(DimensionViews.currentDimensionId(mc.level))) {
                // 跨维度 lane：主 pass 用玩家自己的中心
                return null;
            }
        }
        return lane.state().position();
    }
}
