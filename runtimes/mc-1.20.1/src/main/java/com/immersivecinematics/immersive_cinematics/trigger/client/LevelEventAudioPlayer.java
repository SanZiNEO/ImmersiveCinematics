package com.immersivecinematics.immersive_cinematics.trigger.client;

import com.immersivecinematics.immersive_cinematics.util.AudioConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;

/**
 * 客户端世界事件单侧重放器（服务端 {@code S2CLevelEventAudioPacket} 的接收端）。
 *
 * <p>直接复用原版 {@code ClientLevel.levelEvent}，保证不同世界事件 ID 的声音 / 粒子调用路径
 * （{@code playLocalSound}、{@code playDelayed}、{@code SoundManager.play}、粒子入口）都由原版决定；
 * 只在本调用窗口内设置一个抑制标记，由客户端 mixin 拦住不需要的那一侧：
 * <ul>
 *   <li>仅声音 → 拦 {@code ParticleEngine.createParticle} / {@code destroy}；</li>
 *   <li>仅粒子 → 拦 {@code SoundManager.play} / {@code playDelayed} / {@code stop}，
 *       并在 {@code LevelRenderer.playStreamingMusic} 入口整体取消点唱机状态副作用
 *       （{@code playingRecords} / 邻近实体通知 / 界面），避免只挡声音留下错误记录。</li>
 * </ul>
 *
 * <p>标记只在调用期间有效；原版正常的世界事件、破坏粒子与其他声音路径不受影响。
 */
public final class LevelEventAudioPlayer {

    private static boolean suppressParticles;
    private static boolean suppressSound;

    private LevelEventAudioPlayer() {}

    public static void play(int type, BlockPos pos, int data, int mode) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            return;
        }
        if (mode != AudioConstants.LEVEL_EVENT_SOUND_ONLY
                && mode != AudioConstants.LEVEL_EVENT_PARTICLES_ONLY) {
            return;
        }

        boolean previousParticles = suppressParticles;
        boolean previousSound = suppressSound;
        if (mode == AudioConstants.LEVEL_EVENT_SOUND_ONLY) {
            suppressParticles = true;
        } else {
            suppressSound = true;
        }
        try {
            mc.level.levelEvent(mc.player, type, pos, data);
        } finally {
            suppressParticles = previousParticles;
            suppressSound = previousSound;
        }
    }

    public static boolean suppressParticles() {
        return suppressParticles;
    }

    public static boolean suppressSound() {
        return suppressSound;
    }
}
