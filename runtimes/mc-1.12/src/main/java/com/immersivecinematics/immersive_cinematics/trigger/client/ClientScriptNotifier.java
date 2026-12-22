package com.immersivecinematics.immersive_cinematics.trigger.client;

import com.immersivecinematics.immersive_cinematics.control.CompletionReason;
import com.immersivecinematics.immersive_cinematics.trigger.network.C2SScriptFinishedPacket;
import com.immersivecinematics.immersive_cinematics.trigger.network.NetworkGuard;
import com.immersivecinematics.immersive_cinematics.trigger.network.NetworkHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.network.NetworkManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 脚本结束通知（客户端 → 服务端）。
 *
 * 只对游戏实例发送：编辑器播放实例的退出由调用方 {@code PlaybackLedger} 过滤，不进服务端账本。
 * 未连接服务器时（断线 / 退出世界）跳过发送，避免网络层抛异常打断渲染线程。
 */
public class ClientScriptNotifier {

    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/ClientScriptNotifier");

    /**
     * 上报某实例已结束及完成原因；未连接服务器时静默跳过（仅 debug 日志）。
     *
     * @param instanceId 实例标识；空串 = 未携带
     */
    public static void notifyScriptFinished(String scriptId, String instanceId, CompletionReason reason) {
        Minecraft mc = Minecraft.getMinecraft();
        // 断线 / 退出世界时（如 emergencyStop 路径）连接已断，发 C2S 会抛异常，故先查连接；
        // NetworkGuard 再兜底检查与发送之间的竞态窗口
        NetHandlerPlayClient conn = mc.getConnection();
        NetworkManager manager = conn != null ? conn.getNetworkManager() : null;
        if (manager == null || !manager.isChannelOpen()) {
            LOGGER.debug("跳过脚本结束通知(未连接服务器): {} reason={}", scriptId, reason);
            return;
        }
        NetworkGuard.sendToServer("C2SScriptFinished", () -> NetworkHandler.sendToServer(
                new C2SScriptFinishedPacket(scriptId, instanceId, reason, "")));
        LOGGER.debug("Sent script finished notification: {} instance={} reason={}", scriptId, instanceId, reason);
    }
}
