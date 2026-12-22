package com.immersivecinematics.immersive_cinematics.editor.shared;

import it.unimi.dsi.fastutil.ints.IntSortedSet;
import net.minecraft.advancements.Advancement;
import net.minecraft.client.Minecraft;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.DimensionType;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.fml.common.registry.ForgeRegistries;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * WebUI 注册表/自动补全数据源。
 *
 * 即时查询：前端请求时从 MC 注册表读取并过滤，不做缓存。
 * 1.12.2 适配：物品 / 方块 / 实体 / 音效 / 生物群系读 Forge 注册表（ForgeRegistries）；
 * 维度由 Forge {@code DimensionManager} 的已注册维度换算为字符串口径；
 * 进度读客户端连接的 {@code ClientAdvancementManager}；1.12.2 没有世界结构注册表，
 * 结构类别不提供数据源。
 */
public final class RegistryService {

    private static final int DEFAULT_LIMIT = 50;
    private static final int MAX_LIMIT = 500;

    private RegistryService() {
    }

    /** 按 kind 查询候选值；query 为空返回全量（受 limit 限制）。 */
    public static List<String> query(String kind, String query, int limit) {
        String k = kind == null ? "" : kind.toLowerCase(Locale.ROOT);
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        int max = limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);

        List<String> all;
        switch (k) {
            case "item":
                all = rlKeys(ForgeRegistries.ITEMS.getKeys());
                break;
            case "block":
                all = rlKeys(ForgeRegistries.BLOCKS.getKeys());
                break;
            case "entity":
            case "entity_type":
                all = rlKeys(ForgeRegistries.ENTITIES.getKeys());
                break;
            case "sound":
                all = rlKeys(ForgeRegistries.SOUND_EVENTS.getKeys());
                break;
            case "target":
                all = targetKeys();
                break;
            case "biome":
                all = biomeKeys();
                break;
            case "dimension":
            case "from_dimension":
                all = dynamicDimensionKeys();
                break;
            case "structure":
                all = structureIds();
                break;
            case "advancement":
                all = advancementIds();
                break;
            case "stage":
            case "gamestage":
                all = Collections.emptyList();
                break;
            default:
                all = Collections.emptyList();
                break;
        }

        if (all.isEmpty()) return all;

        List<String> matched = new ArrayList<>();
        for (String id : all) {
            if (q.isEmpty() || id.toLowerCase(Locale.ROOT).contains(q)) {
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
        switch (kind.toLowerCase(Locale.ROOT)) {
            case "item":
                return snapshotStatic(ForgeRegistries.ITEMS.getKeys());
            case "block":
                return snapshotStatic(ForgeRegistries.BLOCKS.getKeys());
            case "entity":
            case "entity_type":
                return snapshotStatic(ForgeRegistries.ENTITIES.getKeys());
            case "sound":
                return snapshotStatic(ForgeRegistries.SOUND_EVENTS.getKeys());
            case "biome":
                return snapshotBiomes();
            case "dimension":
                return snapshotDimensions();
            case "structure":
                return snapshotStructures();
            case "advancement":
                return snapshotAdvancements();
            default:
                return null;
        }
    }

    // ── 内部数据源 ──────────────────────────────────────────────

    private static List<String> targetKeys() {
        List<String> list = new ArrayList<>();
        list.addAll(rlKeys(ForgeRegistries.BLOCKS.getKeys()));
        list.addAll(rlKeys(ForgeRegistries.ENTITIES.getKeys()));
        Collections.sort(list);
        return list;
    }

    private static List<String> rlKeys(Set<ResourceLocation> keys) {
        return keys.stream()
                .map(ResourceLocation::toString)
                .sorted()
                .collect(Collectors.toList());
    }

    private static List<String> biomeKeys() {
        try {
            return rlKeys(ForgeRegistries.BIOMES.getKeys());
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    private static List<String> dynamicDimensionKeys() {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null || mc.world == null) return Collections.emptyList();
            return registeredDimensionKeys();
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    private static List<String> snapshotStatic(Set<ResourceLocation> keys) {
        return sortedDistinct(keys.stream().map(ResourceLocation::toString));
    }

    private static List<String> snapshotBiomes() {
        try {
            return sortedDistinct(ForgeRegistries.BIOMES.getKeys().stream()
                    .map(ResourceLocation::toString));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 当前已注册的维度（Forge {@code DimensionManager}）：原版三维换算为固定名
     * （{@code minecraft:overworld} / {@code minecraft:the_nether} / {@code minecraft:the_end}），
     * 其余维度按 {@code dim:<数字 id>}。
     */
    private static List<String> registeredDimensionKeys() {
        Map<DimensionType, IntSortedSet> registered = DimensionManager.getRegisteredDimensions();
        List<String> ids = new ArrayList<>();
        for (Map.Entry<DimensionType, IntSortedSet> entry : registered.entrySet()) {
            for (int dimensionId : entry.getValue()) {
                ids.add(dimensionKey(dimensionId));
            }
        }
        return sortedDistinct(ids.stream());
    }

    /** 1.12 数字维度 → 字符串口径（与 {@code DimensionViews} 一致）。 */
    private static String dimensionKey(int dimensionId) {
        if (dimensionId == 0) return "minecraft:overworld";
        if (dimensionId == -1) return "minecraft:the_nether";
        if (dimensionId == 1) return "minecraft:the_end";
        return "dim:" + dimensionId;
    }

    /**
     * 当前连接登记的维度；无连接 = 数据源不可用（返回 {@code null}）。
     */
    private static List<String> snapshotDimensions() {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null || mc.getConnection() == null) return null;
            return registeredDimensionKeys();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 1.12.2 没有世界结构注册表（结构在 {@code MapGenStructureIO} 中注册且不提供枚举 API），
     * 没有可用数据源：返回 {@code null}，让快照保留“缺数据源就省略结构键”的语义。
     * 不做任何内置结构猜测。
     */
    private static List<String> snapshotStructures() {
        return null;
    }

    private static List<String> structureIds() {
        List<String> ids = snapshotStructures();
        return ids == null ? Collections.<String>emptyList() : ids;
    }

    /** 当前连接的进度列表；无连接或读取失败 = 数据源不可用，不做跨世界缓存。 */
    private static List<String> snapshotAdvancements() {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null) return null;
            NetHandlerPlayClient connection = mc.getConnection();
            if (connection == null) return null;
            Iterable<Advancement> advancements = connection.getAdvancementManager()
                    .getAdvancementList()
                    .getAdvancements();
            List<String> ids = new ArrayList<>();
            for (Advancement advancement : advancements) {
                ids.add(advancement.getId().toString());
            }
            return sortedDistinct(ids.stream());
        } catch (Exception e) {
            return null;
        }
    }

    private static List<String> sortedDistinct(Stream<String> ids) {
        return ids.distinct().sorted().collect(Collectors.toList());
    }

    private static List<String> advancementIds() {
        List<String> ids = snapshotAdvancements();
        return ids == null ? Collections.<String>emptyList() : ids;
    }
}
