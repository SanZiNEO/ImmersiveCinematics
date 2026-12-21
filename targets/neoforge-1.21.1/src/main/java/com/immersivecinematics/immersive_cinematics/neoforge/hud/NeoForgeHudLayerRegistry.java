package com.immersivecinematics.immersive_cinematics.neoforge.hud;

import com.immersivecinematics.immersive_cinematics.api.HudLayerRegistry;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * NeoForge HUD 层注册表：内置原版 {@link VanillaGuiLayers} 的分类表、画面层名表与世界效果层豁免名单，
 * 供画面层隐藏判定（按层取消 {@code RenderGuiLayerEvent.Pre}）查询。
 *
 * <p>第三方注册请用 {@link HudLayerRegistry}（对外稳定面）：本类只保留「内置表 → 门面表 → 层 ID」
 * 的解析优先级与 {@link #isWorldOverlay}，不再作为注册入口。</p>
 */
public final class NeoForgeHudLayerRegistry {

    private static final Map<ResourceLocation, String> LAYER_CATEGORIES = new ConcurrentHashMap<>();
    private static final Map<ResourceLocation, String> OVERLAY_LAYERS = new ConcurrentHashMap<>();
    private static final Set<ResourceLocation> WORLD_OVERLAYS = new CopyOnWriteArraySet<>();

    static {
        // 原版世界效果/非 HUD 层：总控隐藏时不拦截
        // （1.21.1 将暗角/望远镜/头盔/细雪/传送门合入 CAMERA_OVERLAYS，药水图标为 EFFECTS，F3 文本为 DEBUG_OVERLAY）
        world(VanillaGuiLayers.CAMERA_OVERLAYS);
        world(VanillaGuiLayers.SLEEP_OVERLAY);
        world(VanillaGuiLayers.EFFECTS);
        world(VanillaGuiLayers.DEBUG_OVERLAY);

        // vanilla HUD 默认分类
        reg(VanillaGuiLayers.HOTBAR, "hotbar");
        reg(VanillaGuiLayers.CROSSHAIR, "crosshair");
        reg(VanillaGuiLayers.BOSS_OVERLAY, "bossbar");
        reg(VanillaGuiLayers.PLAYER_HEALTH, "health");
        reg(VanillaGuiLayers.ARMOR_LEVEL, "health");
        reg(VanillaGuiLayers.FOOD_LEVEL, "health");
        reg(VanillaGuiLayers.AIR_LEVEL, "health");
        reg(VanillaGuiLayers.VEHICLE_HEALTH, "health");
        reg(VanillaGuiLayers.JUMP_METER, "status");
        reg(VanillaGuiLayers.EXPERIENCE_BAR, "status");
        reg(VanillaGuiLayers.EXPERIENCE_LEVEL, "status");
        reg(VanillaGuiLayers.SELECTED_ITEM_NAME, "status");
        reg(VanillaGuiLayers.OVERLAY_MESSAGE, "action_bar");
        reg(VanillaGuiLayers.TITLE, "title");
        reg(VanillaGuiLayers.SUBTITLE_OVERLAY, "subtitles");
        reg(VanillaGuiLayers.SCOREBOARD_SIDEBAR, "scoreboard");
        reg(VanillaGuiLayers.CHAT, "chat");
        reg(VanillaGuiLayers.TAB_LIST, "scoreboard");

        // 原版层 → 15 个规范层名（screen_layers 的键）；未登记项由 layerOf 回落到分类
        layer(VanillaGuiLayers.HOTBAR, "hud.hotbar");
        layer(VanillaGuiLayers.CROSSHAIR, "hud.crosshair");
        layer(VanillaGuiLayers.BOSS_OVERLAY, "hud.bossbar");
        layer(VanillaGuiLayers.PLAYER_HEALTH, "hud.health");
        layer(VanillaGuiLayers.ARMOR_LEVEL, "hud.health");
        layer(VanillaGuiLayers.FOOD_LEVEL, "hud.health");
        layer(VanillaGuiLayers.AIR_LEVEL, "hud.health");
        layer(VanillaGuiLayers.VEHICLE_HEALTH, "hud.health");
        layer(VanillaGuiLayers.EXPERIENCE_BAR, "hud.experience");
        layer(VanillaGuiLayers.EXPERIENCE_LEVEL, "hud.experience");
        layer(VanillaGuiLayers.OVERLAY_MESSAGE, "hud.action_bar");
        layer(VanillaGuiLayers.TITLE, "hud.title");
        layer(VanillaGuiLayers.SUBTITLE_OVERLAY, "hud.subtitle");
        layer(VanillaGuiLayers.SCOREBOARD_SIDEBAR, "hud.scoreboard");
        layer(VanillaGuiLayers.CHAT, "hud.chat");
        layer(VanillaGuiLayers.TAB_LIST, "hud.scoreboard");
    }

    private NeoForgeHudLayerRegistry() {}

    /**
     * 内部实现；第三方请用 {@link HudLayerRegistry}。
     * 原版层的内置分类由静态块直接写本类表，不经这里——本方法只是门面的转调点。
     */
    public static void register(ResourceLocation overlayId, String category) {
        HudLayerRegistry.register(overlayId, category);
    }

    /**
     * 查询层的分类：本类内置表 → {@link HudLayerRegistry}（第三方）→ 层自身的资源 ID。
     * 最后一档是未注册层的动态层名，脚本可直接把它写进 {@code screen_layers}。
     */
    public static String categoryOf(ResourceLocation overlayId) {
        String category = LAYER_CATEGORIES.get(overlayId);
        if (category != null) return category;
        String external = HudLayerRegistry.categoryOf(overlayId);
        return external != null ? external : overlayId.toString();
    }

    /**
     * 查询层对应的画面层名（{@code screen_layers} 的键）：原版层走内置静态表，
     * 未登记项回落到 {@link #categoryOf}（{@code status} 或层自身的资源 ID）。
     *
     * <p>{@code JUMP_METER} / {@code SELECTED_ITEM_NAME} 不属于 15 个规范层，保持旧分类 {@code status}；
     * 世界效果层不参与判定（由 {@link #isWorldOverlay} 豁免），调用方不应依赖它们的返回值。</p>
     */
    public static String layerOf(ResourceLocation overlayId) {
        String layer = OVERLAY_LAYERS.get(overlayId);
        return layer != null ? layer : categoryOf(overlayId);
    }

    /** 是否为原版世界效果层（总控隐藏时不拦截） */
    public static boolean isWorldOverlay(ResourceLocation overlayId) {
        return WORLD_OVERLAYS.contains(overlayId);
    }

    private static void reg(ResourceLocation layerId, String category) {
        LAYER_CATEGORIES.put(layerId, category);
    }

    private static void layer(ResourceLocation layerId, String layer) {
        OVERLAY_LAYERS.put(layerId, layer);
    }

    private static void world(ResourceLocation layerId) {
        WORLD_OVERLAYS.add(layerId);
    }
}
