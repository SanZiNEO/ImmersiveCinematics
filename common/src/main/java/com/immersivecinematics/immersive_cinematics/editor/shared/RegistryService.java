package com.immersivecinematics.immersive_cinematics.editor.shared;

import net.minecraft.client.Minecraft;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * WebUI 注册表/自动补全数据源。
 *
 * 即时查询：前端请求时从 MC 注册表读取并过滤，不做缓存。
 * 走 Mojang official mapping 的公共 API，Forge / Fabric 通用。
 */
public final class RegistryService {

    private static final int DEFAULT_LIMIT = 50;
    private static final int MAX_LIMIT = 500;

    private RegistryService() {
    }

    /** 按 kind 查询候选值；query 为空返回全量（受 limit 限制）。 */
    public static List<String> query(String kind, String query, int limit) {
        String k = kind == null ? "" : kind.toLowerCase();
        String q = query == null ? "" : query.trim().toLowerCase();
        int max = limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);

        List<String> all = switch (k) {
            case "item" -> rlKeys(BuiltInRegistries.ITEM.keySet());
            case "block" -> rlKeys(BuiltInRegistries.BLOCK.keySet());
            case "entity", "entity_type" -> rlKeys(BuiltInRegistries.ENTITY_TYPE.keySet());
            case "sound" -> rlKeys(BuiltInRegistries.SOUND_EVENT.keySet());
            case "target" -> targetKeys();
            case "biome" -> dynamicRegistryKeys(Registries.BIOME);
            case "dimension", "from_dimension" -> dynamicRegistryKeys(Registries.DIMENSION);
            case "structure" -> structureIds();
            case "advancement" -> advancementIds();
            case "stage", "gamestage" -> List.of();
            default -> List.of();
        };

        if (all.isEmpty()) return all;

        List<String> matched = new ArrayList<>();
        for (String id : all) {
            if (q.isEmpty() || id.toLowerCase().contains(q)) {
                matched.add(id);
                if (matched.size() >= max) break;
            }
        }
        return matched;
    }

    /** 小表全量获取（biome/dimension/structure/advancement 等），由前端决定是否缓存。 */
    public static List<String> getAll(String kind) {
        return query(kind, "", 500);
    }

    /**
     * WebUI 注册表快照全量读取：返回完整、排序、去重的 id 列表，不应用查询上限。
     *
     * <p>返回 {@code null} 表示该类别当前没有可用数据源（快照省略该键）；返回空列表表示
     * 数据源可用但当前没有条目（快照保留空数组）。动态注册表/进度只读当前连接与世界，
     * 不缓存失败结果。</p>
     */
    public static List<String> allForSnapshot(String kind) {
        if (kind == null) return null;
        return switch (kind.toLowerCase(Locale.ROOT)) {
            case "item" -> snapshotStatic(BuiltInRegistries.ITEM.keySet());
            case "block" -> snapshotStatic(BuiltInRegistries.BLOCK.keySet());
            case "entity", "entity_type" -> snapshotStatic(BuiltInRegistries.ENTITY_TYPE.keySet());
            case "sound" -> snapshotStatic(BuiltInRegistries.SOUND_EVENT.keySet());
            case "biome" -> snapshotDynamic(Registries.BIOME);
            case "dimension" -> snapshotDimensions();
            case "structure" -> snapshotStructures();
            case "advancement" -> snapshotAdvancements();
            default -> null;
        };
    }

    // ── 内部数据源 ──────────────────────────────────────────────

    private static List<String> targetKeys() {
        List<String> list = new ArrayList<>();
        list.addAll(rlKeys(BuiltInRegistries.BLOCK.keySet()));
        list.addAll(rlKeys(BuiltInRegistries.ENTITY_TYPE.keySet()));
        Collections.sort(list);
        return list;
    }

    private static List<String> rlKeys(Set<ResourceLocation> keys) {
        return keys.stream()
                .map(ResourceLocation::toString)
                .sorted()
                .collect(Collectors.toList());
    }

    private static List<String> dynamicRegistryKeys(ResourceKey<? extends Registry<?>> registryKey) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.level == null) return List.of();
            var reg = mc.level.registryAccess().registry(registryKey).orElse(null);
            if (reg == null) return List.of();
            return reg.keySet().stream()
                    .map(ResourceLocation::toString)
                    .sorted()
                    .collect(Collectors.toList());
        } catch (Exception e) {
            return List.of();
        }
    }

    private static List<String> snapshotStatic(Set<ResourceLocation> keys) {
        return sortedDistinct(keys.stream().map(ResourceLocation::toString));
    }

    private static List<String> snapshotDynamic(ResourceKey<? extends Registry<?>> registryKey) {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null || mc.level == null) return null;
            var reg = mc.level.registryAccess().registry(registryKey).orElse(null);
            if (reg == null) return null;
            return sortedDistinct(reg.keySet().stream().map(ResourceLocation::toString));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 当前集成服务器的世界结构注册表；专服客户端没有真实结构数据源，返回空（查询路径）。
     *
     * <p>只在客户端主线程读取；集成服务器的 {@code registryAccess()} 是不可变快照，
     * 不触碰可变的服务端世界状态。</p>
     */
    private static List<String> structureIds() {
        List<String> ids = snapshotStructures();
        return ids == null ? List.of() : ids;
    }

    /**
     * 当前集成服务器的世界结构注册表；无集成服务器 / 注册表不可用时返回 {@code null}，
     * 让快照保留“缺数据源就省略结构键”的语义。不做任何内置结构猜测。
     */
    private static List<String> snapshotStructures() {
        try {
            MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
            if (server == null) return null;
            var registry = server.registryAccess().registry(Registries.STRUCTURE).orElse(null);
            if (registry == null) return null;
            return sortedDistinct(registry.keySet().stream().map(ResourceLocation::toString));
        } catch (Exception e) {
            return null;
        }
    }

    /** 当前连接登录包登记的已知维度；无连接 = 数据源不可用。 */
    private static List<String> snapshotDimensions() {
        try {
            var connection = Minecraft.getInstance().getConnection();
            if (connection == null) return null;
            return sortedDistinct(connection.levels().stream()
                    .map(key -> key.location().toString()));
        } catch (Exception e) {
            return null;
        }
    }

    /** 当前连接的进度列表；无连接或读取失败 = 数据源不可用，不做跨世界缓存。 */
    private static List<String> snapshotAdvancements() {
        try {
            var connection = Minecraft.getInstance().getConnection();
            if (connection == null) return null;
            var advancements = connection.getAdvancements()
                    .getAdvancements()
                    .getAllAdvancements();
            return sortedDistinct(advancements.stream().map(advancement ->
                    advancement.getId().toString()));
        } catch (Exception e) {
            return null;
        }
    }

    private static List<String> sortedDistinct(Stream<String> ids) {
        return ids.distinct().sorted().collect(Collectors.toList());
    }

    private static List<String> advancementIds() {
        List<String> ids = snapshotAdvancements();
        return ids == null ? List.of() : ids;
    }
}
