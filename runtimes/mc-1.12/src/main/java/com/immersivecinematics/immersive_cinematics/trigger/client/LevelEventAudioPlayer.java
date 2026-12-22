package com.immersivecinematics.immersive_cinematics.trigger.client;

import com.immersivecinematics.immersive_cinematics.util.AudioConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.util.math.BlockPos;

/**
 * 客户端世界事件单侧重放器（服务端 {@code S2CLevelEventAudioPacket} 的接收端）。
 *
 * <p>直接复用原版 {@code WorldClient.playEvent}，保证不同世界事件 ID 的声音 / 粒子调用路径
 * （{@code RenderGlobal.playEvent} 里按事件类型分派的声音与粒子入口）都由原版决定；
 * 只在本调用窗口内设置一个抑制标记，由 1.12 客户端事件 / 声音入口读取并拦住不需要的那一侧：
 * <ul>
 *   <li>仅声音 → 拦粒子产生路径；</li>
 *   <li>仅粒子 → 拦声音播放 / 延迟播放 / 停止。</li>
 * </ul>
 *
 * <p>标记只在调用期间有效；原版正常的世界事件、破坏粒子与其他声音路径不受影响。
 */
public final class LevelEventAudioPlayer {

    private static boolean suppressParticles;
    private static boolean suppressSound;

    private LevelEventAudioPlayer() {}

    public static void play(int type, BlockPos pos, int data, int mode) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.world == null || mc.player == null) {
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
            mc.world.playEvent(mc.player, type, pos, data);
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
