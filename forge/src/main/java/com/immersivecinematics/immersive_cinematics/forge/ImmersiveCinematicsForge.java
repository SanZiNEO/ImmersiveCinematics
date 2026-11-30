package com.immersivecinematics.immersive_cinematics.forge;

import com.immersivecinematics.immersive_cinematics.ImmersiveCinematics;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.lifecycle.FMLLoadCompleteEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

@Mod(ImmersiveCinematics.MOD_ID)
public final class ImmersiveCinematicsForge {
    public ImmersiveCinematicsForge() {
        // 注册 Forge 配置系统
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, ForgeConfig.SPEC);

        // 网络桥接
        ForgeNetwork.init();

        // 服务端事件（假人引导器延迟到服务端启动时再设置，避免 Mohist 早期加载 Connection 失败）
        ForgeEvents.registerServer(FMLJavaModLoadingContext.get().getModEventBus(), MinecraftForge.EVENT_BUS);

        // 所有模组构造 / 客户端 setup 完成后关闭注册窗口；enqueueWork 保证在本事件全部回调之后、
        // 主线程上执行（首个脚本解析仍是兜底）。
        FMLJavaModLoadingContext.get().getModEventBus().addListener(EventPriority.LOWEST,
                (FMLLoadCompleteEvent event) ->
                        event.enqueueWork(ImmersiveCinematics::closeRegistration));

        // 运行通用初始化
        ImmersiveCinematics.init(ForgeConfig.INSTANCE);
    }
}
