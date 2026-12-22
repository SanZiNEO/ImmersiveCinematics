package com.immersivecinematics.immersive_cinematics;

import com.immersivecinematics.immersive_cinematics.handler.ServerEventHandler;
import com.immersivecinematics.immersive_cinematics.script.track.TrackRegistry;
import com.immersivecinematics.immersive_cinematics.spi.ListenStrategy;
import com.immersivecinematics.immersive_cinematics.spi.TriggerType;
import com.immersivecinematics.immersive_cinematics.trigger.network.NetworkHandler;
import com.immersivecinematics.immersive_cinematics.trigger.server.TriggerRegistry;
import com.immersivecinematics.immersive_cinematics.trigger.server.evaluator.Evaluators;
import com.immersivecinematics.immersive_cinematics.trigger.server.prereq.BuiltinPrerequisites;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLLoadCompleteEvent;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.common.event.FMLServerStartedEvent;
import net.minecraftforge.fml.common.event.FMLServerStartingEvent;
import net.minecraftforge.fml.common.event.FMLServerStoppingEvent;
import org.apache.logging.log4j.Logger;

@Mod(
        modid = ModMetadata.MOD_ID,
        name = ModMetadata.MOD_NAME,
        version = ModMetadata.VERSION,
        acceptedMinecraftVersions = "[1.12,1.13)"
)
public class ImmersiveCinematics {

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        init(ForgeConfig.INSTANCE);
        Logger log = event.getModLog();
        log.info("{} {} initialized on Minecraft 1.12.2", ModMetadata.MOD_NAME, ModMetadata.VERSION);
    }

    public static void init(Config.ConfigProvider configProvider) {
        Config.init(configProvider);
        NetworkHandler.init();
        registerTriggerTypes();
        BuiltinPrerequisites.registerAll();
        TrackRegistry.ensureBuiltins();
        // 平台入口负责：设置 NetworkBridge、注册服务端/客户端事件、注册键位
    }

    /**
     * 显式关闭第三方注册窗口（幂等）。平台入口在“所有模组初始化完成、脚本加载之前”调用：
     * Forge = {@code FMLLoadCompleteEvent}（最低优先级）。
     *
     * <p>若平台事件不可用，仍由 {@link com.immersivecinematics.immersive_cinematics.script.ScriptParser#parse}
     * 的首行按既有契约冻结。绝不能在模组构造器 / {@code preInit} 内调用——那会早于其它模组注册。</p>
     */
    public static void closeRegistration() {
        TrackRegistry.freeze();
    }

    @Mod.EventHandler
    public void serverStarting(FMLServerStartingEvent event) {
        ServerEventHandler.onServerStarting(event);
    }

    @Mod.EventHandler
    public void serverStarted(FMLServerStartedEvent event) {
        ServerEventHandler.onServerStarted(event);
    }

    @Mod.EventHandler
    public void serverStopping(FMLServerStoppingEvent event) {
        ServerEventHandler.onServerStopping(event);
    }

    @Mod.EventHandler
    public void loadComplete(FMLLoadCompleteEvent event) {
        closeRegistration();
    }

    private static void registerTriggerTypes() {
        TriggerRegistry.register(new TriggerType("location", ListenStrategy.POLLING, Config.triggerPollIntervalLocation,
                (p, c, ctx) -> Evaluators.evaluateLocation(p, c, ctx)));
        TriggerRegistry.register(new TriggerType("advancement", ListenStrategy.EVENT_DRIVEN, 0, Evaluators::evaluateAdvancement));
        TriggerRegistry.register(new TriggerType("biome", ListenStrategy.POLLING, Config.triggerPollIntervalBiome, Evaluators::evaluateBiome));
        TriggerRegistry.register(new TriggerType("entity_kill", ListenStrategy.EVENT_DRIVEN, 0, Evaluators::evaluateEntityKill));
        TriggerRegistry.register(new TriggerType("entity_interact", ListenStrategy.EVENT_DRIVEN, 0, Evaluators::evaluateInteract));
        TriggerRegistry.register(new TriggerType("dimension_change", ListenStrategy.EVENT_DRIVEN, 0, Evaluators::evaluateDimensionChange));
        TriggerRegistry.register(new TriggerType("login", ListenStrategy.EVENT_DRIVEN, 0, Evaluators::evaluateLogin));
        TriggerRegistry.register(new TriggerType("inventory", ListenStrategy.POLLING, Config.triggerPollIntervalInventory, Evaluators::evaluateInventory));
        TriggerRegistry.register(new TriggerType("item_craft", ListenStrategy.EVENT_DRIVEN, 0, Evaluators::evaluateItemCraft));
        TriggerRegistry.register(new TriggerType("structure", ListenStrategy.POLLING, Config.triggerPollIntervalStructure,
                (p, c, ctx) -> Evaluators.evaluateStructure(p, c, ctx)));
        TriggerRegistry.register(new TriggerType("gamestage", ListenStrategy.POLLING, Config.triggerPollIntervalGamestage, Evaluators::evaluateGamestage));
        TriggerRegistry.register(new TriggerType("item_use", ListenStrategy.EVENT_DRIVEN, 0, Evaluators::evaluateItemUse));
        TriggerRegistry.register(new TriggerType("item_consume", ListenStrategy.EVENT_DRIVEN, 0, Evaluators::evaluateItemConsume));
        TriggerRegistry.register(new TriggerType("item_release", ListenStrategy.EVENT_DRIVEN, 0, Evaluators::evaluateItemRelease));
        TriggerRegistry.register(new TriggerType("item_instant_use", ListenStrategy.EVENT_DRIVEN, 0, Evaluators::evaluateItemInstantUse));
        TriggerRegistry.register(new TriggerType("item_use_interrupt", ListenStrategy.EVENT_DRIVEN, 0, Evaluators::evaluateItemUseInterrupt));
        TriggerRegistry.register(new TriggerType("block_interact", ListenStrategy.EVENT_DRIVEN, 0, Evaluators::evaluateBlockInteract));
        TriggerRegistry.register(new TriggerType("item_on_interact", ListenStrategy.EVENT_DRIVEN, 0, Evaluators::evaluateItemOnInteract));
        TriggerRegistry.register(new TriggerType("xp", ListenStrategy.POLLING, Config.triggerPollIntervalLocation, Evaluators::evaluateXp));
        // dimension 驻留型：与 dimension_change 共用求值器（"当前维度 matchesId 条件"语义一致）
        TriggerRegistry.register(new TriggerType("dimension", ListenStrategy.POLLING, Config.triggerPollIntervalLocation, Evaluators::evaluateDimensionChange));
        TriggerRegistry.register(new TriggerType("item_pickup", ListenStrategy.EVENT_DRIVEN, 0, Evaluators::evaluateItemPickup));
        TriggerRegistry.register(new TriggerType("item_drop", ListenStrategy.EVENT_DRIVEN, 0, Evaluators::evaluateItemDrop));
        // 5 tick ≈ 0.25s 轮询，保证注视响应及时；3 参重载带段扫掠（弧带子步重放）
        TriggerRegistry.register(new TriggerType("observation", ListenStrategy.POLLING, 5,
                (p, c, ctx) -> Evaluators.evaluateObservation(p, c, ctx)));
        // 朝向范围条件（yaw/pitch 区间）与条件组合器（all_of 全真 / any 任一），同样 5 tick 轮询
        TriggerRegistry.register(new TriggerType("facing", ListenStrategy.POLLING, 5,
                (p, c, ctx) -> Evaluators.evaluateFacing(p, c, ctx)));
        TriggerRegistry.register(new TriggerType("all_of", ListenStrategy.POLLING, 5,
                (p, c, ctx) -> Evaluators.evaluateAllOf(p, c, ctx)));
        TriggerRegistry.register(new TriggerType("any", ListenStrategy.POLLING, 5,
                (p, c, ctx) -> Evaluators.evaluateAny(p, c, ctx)));
        // 玩家死亡（事件驱动，场景条件按死亡时刻记录判定）
        TriggerRegistry.register(new TriggerType("death", ListenStrategy.EVENT_DRIVEN, 0, Evaluators::evaluateDeath));
    }
}
