package com.immersivecinematics.immersive_cinematics.mixin;

import com.immersivecinematics.immersive_cinematics.client.lane.LaneCullBridge;
import com.immersivecinematics.immersive_cinematics.client.lane.LaneCullSlot;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;

/**
 * 1.21.1 原版路径的 lane 剔除状态桥（no-op）。
 *
 * <p>1.20.1 时代该 mixin 在 lane pass 前后换入 / 换出 {@code LevelRenderer} 上单份的剔除状态，
 * 供装了光影模组时保留 per-lane 剔除结果。1.21.1 原版多 lane 渲染直接使用共享剔除字段即可正常出画，
 * 且 1.21.1 的 {@code LevelRenderer} 剔除实现已重构（{@code ChunkRenderDispatcher} 改为
 * {@code SectionRenderDispatcher}、字段与全量 BFS 流程均变化），因此按 owner 决定不迁移换入换出逻辑：
 * 本 mixin 仅保留 {@link LaneCullBridge} 接口以满足 {@code LaneRenderer} 的调用判定，三个方法均为空实现。
 * 光影兼容留待后续单独处理。</p>
 */
@Mixin(LevelRenderer.class)
public class LaneCullStateMixin implements LaneCullBridge {

    @Override
    public void ic$pushLaneCullState(LaneCullSlot slot) {
        // no-op：1.21.1 原版路径不换入 per-lane 剔除状态
    }

    @Override
    public void ic$popLaneCullState() {
        // no-op
    }

    @Override
    public void ic$popAllLaneCullStates() {
        // no-op
    }
}
