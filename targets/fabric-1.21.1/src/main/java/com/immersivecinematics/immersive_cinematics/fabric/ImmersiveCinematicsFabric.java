package com.immersivecinematics.immersive_cinematics.fabric;

import com.immersivecinematics.immersive_cinematics.ImmersiveCinematics;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;

public final class ImmersiveCinematicsFabric implements ModInitializer {
    @Override
    public void onInitialize() {
        ImmersiveCinematics.init(FabricConfig.INSTANCE);
        FabricNetwork.init();
        // 假人引导器延迟到服务端启动时再设置，与 Forge 保持一致。
        FabricEvents.registerServer();
        // 注册窗口在所有模组初始化完成后关闭（服务端启动前 / 客户端启动完成时）；首个脚本解析仍是兜底。
        ServerLifecycleEvents.SERVER_STARTING.register(server -> ImmersiveCinematics.closeRegistration());
        if (FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT) {
            ClientSetup.register();
        }
    }

    /** 客户端专用钩子：类只在客户端环境加载，专用服务器不解析客户端事件类型。 */
    private static final class ClientSetup {
        private ClientSetup() {}

        private static void register() {
            net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents.CLIENT_STARTED
                    .register(client -> ImmersiveCinematics.closeRegistration());
        }
    }
}
