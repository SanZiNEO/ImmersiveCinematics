package com.immersivecinematics.immersive_cinematics.trigger.client;

import com.immersivecinematics.immersive_cinematics.script.AudioListenerController;
import com.immersivecinematics.immersive_cinematics.trigger.network.C2SAudioListenerPacket;
import com.immersivecinematics.immersive_cinematics.trigger.network.NetworkGuard;
import com.immersivecinematics.immersive_cinematics.trigger.network.NetworkHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 相机听者位置上报器：把脚本镜头位置同步给服务端音频听者。
 *
 * 仅在 {@link AudioListenerController#isCameraListener()} 为真（meta.listener=camera 且顶层实例
 * 有活跃 CAMERA clip）时上报；位置不变不重复发包，但玩家真实维度、玩家世界实例或连接换代时
 * 即使坐标完全一致也重新上报——服务端换维度时会清掉该玩家的听者记录，不重报就会一直缺失。
 * 退出该状态时发一次 active=false 释放服务端状态。
 *
 * <p>维度取 {@code mc.player.world} 而不是 {@code mc.world}：跨维度视图渲染期间
 * {@code mc.world} 会被临时切到目标维度，听者记录应始终跟随玩家真实维度。
 */
public final class AudioListenerReporter {

    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/AudioListener");

    /** 由客户端 tick 驱动的唯一实例。 */
    public static final AudioListenerReporter INSTANCE = new AudioListenerReporter();

    private boolean active = false;
    /** 上次上报的世界坐标（方块）。 */
    private double x;
    private double y;
    private double z;
    /** 上次 active 上报时客户端捕获的玩家真实维度（1.12.2 为数字维度 id）。 */
    private int dimension;
    /** 上次 active 上报时的玩家世界实例与连接实例，用于识别换维度 / 世界更换 / 重连。 */
    private World level;
    private NetHandlerPlayClient connection;

    private AudioListenerReporter() {}

    /**
     * 每客户端 tick 调用：首次进入相机听者、位置变化或维度/世界/连接换代时上报，退出时释放。
     *
     * @param mc 客户端实例；{@code null} 或未进入世界按「不上报」处理
     */
    public void tick(Minecraft mc) {
        boolean shouldReport = mc != null
                && mc.world != null
                && mc.player != null
                && AudioListenerController.isCameraListener();

        if (!shouldReport) {
            if (active) {
                active = false;
                Integer releaseDimension = mc != null && mc.player != null
                        ? Integer.valueOf(dimensionOf(mc.player.world)) : null;
                dimension = 0;
                level = null;
                connection = null;
                LOGGER.info("[audio-listener] release");
                send(false, 0.0, 0.0, 0.0, releaseDimension);
            }
            return;
        }

        Vec3d pos = AudioListenerController.getListenerPosition();
        World playerLevel = mc.player.world;
        NetHandlerPlayClient currentConnection = mc.getConnection();
        int currentDimension = dimensionOf(playerLevel);

        // 真实维度 / 玩家世界实例 / 连接任一换代都重报：服务端换维度时已清记录，坐标不变也必须重建。
        boolean generationChanged = active && (currentDimension != dimension
                || playerLevel != level
                || currentConnection != connection);
        boolean moved = active && (pos.x != x || pos.y != y || pos.z != z);
        if (active && !generationChanged && !moved) {
            return;
        }

        boolean entering = !active;
        active = true;
        x = pos.x;
        y = pos.y;
        z = pos.z;
        dimension = currentDimension;
        level = playerLevel;
        connection = currentConnection;
        if (entering) {
            LOGGER.info("[audio-listener] camera pos=({},{},{})",
                    String.format("%.1f", x), String.format("%.1f", y), String.format("%.1f", z));
        } else if (generationChanged) {
            LOGGER.info("[audio-listener] resend dimension={} pos=({},{},{})",
                    currentDimension, String.format("%.1f", x), String.format("%.1f", y), String.format("%.1f", z));
        }
        send(true, x, y, z, Integer.valueOf(currentDimension));
    }

    /** 玩家真实维度（1.12.2 数字维度 id；服务端按 {@code WorldProvider#getDimension} 核对）。 */
    private static int dimensionOf(World world) {
        return world.provider.getDimension();
    }

    private static void send(boolean active, double x, double y, double z, Integer dimension) {
        NetworkGuard.sendToServer("C2SAudioListener",
                () -> NetworkHandler.sendToServer(new C2SAudioListenerPacket(active, x, y, z, dimension)));
    }
}
