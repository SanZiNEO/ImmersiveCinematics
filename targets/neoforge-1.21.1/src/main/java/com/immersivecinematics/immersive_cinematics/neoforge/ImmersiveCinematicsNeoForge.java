package com.immersivecinematics.immersive_cinematics.neoforge;

import com.immersivecinematics.immersive_cinematics.ImmersiveCinematics;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.lifecycle.FMLLoadCompleteEvent;
import net.neoforged.neoforge.common.NeoForge;

@Mod(ImmersiveCinematics.MOD_ID)
public final class ImmersiveCinematicsNeoForge {
    public ImmersiveCinematicsNeoForge(IEventBus modBus, ModContainer container) {
        // 注册 NeoForge 配置系统
        container.registerConfig(ModConfig.Type.COMMON, NeoForgeConfig.SPEC);

        // 网络桥接（mod 总线监听 RegisterPayloadHandlersEvent 注册包）
        NeoForgeNetwork.init(modBus);

        // 服务端事件（假人引导器延迟到服务端启动时再设置，避免启动早期加载 Connection 失败）
        NeoForgeEvents.registerServer(modBus, NeoForge.EVENT_BUS);

        // 所有模组构造 / 客户端 setup 完成后关闭注册窗口；enqueueWork 保证在本事件全部回调之后、
        // 主线程上执行（首个脚本解析仍是兜底）。
        modBus.addListener(EventPriority.LOWEST,
                (FMLLoadCompleteEvent event) ->
                        event.enqueueWork(ImmersiveCinematics::closeRegistration));

        // 运行通用初始化
        ImmersiveCinematics.init(NeoForgeConfig.INSTANCE);
    }
}
