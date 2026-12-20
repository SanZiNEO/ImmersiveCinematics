package com.immersivecinematics.immersive_cinematics.neoforge;

import com.immersivecinematics.immersive_cinematics.ImmersiveCinematics;
import com.immersivecinematics.immersive_cinematics.client.ConfigScreen;
import com.immersivecinematics.immersive_cinematics.client.dimension.DimensionViews;
import com.immersivecinematics.immersive_cinematics.control.CinematicController;
import com.immersivecinematics.immersive_cinematics.handler.ClientEventHandler;
import com.immersivecinematics.immersive_cinematics.neoforge.hud.NeoForgeHudLayerRegistry;
import com.immersivecinematics.immersive_cinematics.overlay.ColorMaskRenderer;
import com.immersivecinematics.immersive_cinematics.script.CubeLutLoader;
import com.immersivecinematics.immersive_cinematics.script.schema.SchemaFileExporter;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModLoadingContext;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

/**
 * NeoForge 客户端事件：注册期回调（{@code IModBusEvent}）与每帧 HUD / tick 由
 * {@link EventBusSubscriber} 按事件类型自动路由到 mod / game 总线。
 */
@EventBusSubscriber(modid = ImmersiveCinematics.MOD_ID, value = Dist.CLIENT)
public final class NeoForgeClientEvents {

    private NeoForgeClientEvents() {}

    @SubscribeEvent
    public static void onClientSetup(FMLClientSetupEvent event) {
        ClientEventHandler.onClientInit();
        ModLoadingContext.get().registerExtensionPoint(
                IConfigScreenFactory.class,
                () -> (container, parent) -> new ConfigScreen(parent));
    }

    @SubscribeEvent
    public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
        ClientEventHandler.registerKeyMappings(event::register);
    }

    /**
     * F3+T 资源重载：清空 LUT 解析缓存（解析缓存 + 负缓存 + clip 引用表），下次取用按新文件重新解析。
     * 用 {@link RegisterClientReloadListenersEvent}（MOD 总线，Minecraft 构造期触发）而不是
     * {@code FMLClientSetupEvent}——前者注册进客户端资源管理器、此后每次资源重载都会回调。
     */
    @SubscribeEvent
    public static void onRegisterClientReloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((ResourceManagerReloadListener) resourceManager -> {
            CubeLutLoader.clearCache();
            // 颜色遮罩的 core shader / scratch / 各层 LUT 由渲染侧按代次重建；
            // 本回调可能不在渲染线程，invalidate 内部会排队到渲染线程，绝不直接碰 GL。
            ColorMaskRenderer.invalidate();
            // 跨维度视图的渲染器描边链在渲染线程重建（本回调可能不在渲染线程，只置位）
            DimensionViews.requestResourceReload();
        });
    }

    @EventBusSubscriber(modid = ImmersiveCinematics.MOD_ID, value = Dist.CLIENT)
    public static final class Game {
        private Game() {}

        @SubscribeEvent
        public static void onRegisterClientCommands(RegisterClientCommandsEvent event) {
            event.getDispatcher().register(Commands.literal("icinematics_export_schema").executes(context -> {
                SchemaFileExporter.ExportResult result = SchemaFileExporter.export(
                        Minecraft.getInstance().gameDirectory.toPath());
                if (result.success()) {
                    context.getSource().sendSuccess(() -> Component.literal("已导出脚本 schema: " + result.outputPath()), false);
                    return 1;
                }
                context.getSource().sendFailure(Component.literal("导出脚本 schema 失败: " + result.errorMessage()));
                return 0;
            }));
        }

        @SubscribeEvent
        public static void onClientTick(ClientTickEvent.Post event) {
            ClientEventHandler.onClientTick(Minecraft.getInstance());
        }

        /**
         * 画面层隐藏判定点：NeoForge 1.21.1 的 HUD 由 {@code GuiLayerManager} 逐层渲染，每层触发可取消的
         * {@link RenderGuiLayerEvent.Pre}。任一隐藏层在此按层取消，其余层（含世界效果层与未登记第三方层）
         * 照常渲染——与 Forge 侧“整帧清除 + 白名单重画”对外可见结果等价。
         */
        @SubscribeEvent
        public static void onRenderGuiLayerPre(RenderGuiLayerEvent.Pre event) {
            ResourceLocation overlayId = event.getName();
            if (NeoForgeHudLayerRegistry.isWorldOverlay(overlayId)) {
                return;
            }
            String layer = NeoForgeHudLayerRegistry.layerOf(overlayId);
            String category = NeoForgeHudLayerRegistry.categoryOf(overlayId);
            if (CinematicController.INSTANCE.isLayerHidden(layer, category)) {
                event.setCanceled(true);
            }
        }

        /** 本模组覆盖层绘制点（黑边 / 字幕 / GIF / 跳过提示）。 */
        @SubscribeEvent
        public static void onRenderGui(RenderGuiEvent.Post event) {
            ClientEventHandler.onRenderHud(event.getGuiGraphics());
        }
    }
}
