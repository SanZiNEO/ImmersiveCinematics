package com.immersivecinematics.immersive_cinematics.editor.webui;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.immersivecinematics.immersive_cinematics.api.editor.EditorEndpoint;
import com.immersivecinematics.immersive_cinematics.editor.shared.RegistryService;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * WebUI 独有的注册表快照与附近实体查询封包。
 *
 * <p>快照只在每个 {@link WebSocketSession} 的 {@code hello_ack} 之后主动发送一次；
 * 普通 {@link EditorEndpoint} 不接收该消息。实体查询由主线程在玩家当前维度读取客户端
 * 已加载实体，响应沿用 WebUI 的关键文本回执通道。</p>
 */
public final class WebRegistryPackets {

    /** 快照输出的类别顺序；数据源不可用的类别省略该键，空列表照常输出。 */
    private static final String[] SNAPSHOT_KINDS = {
            "item", "block", "entity_type", "sound",
            "biome", "dimension", "structure", "advancement"
    };

    private static final double DEFAULT_RADIUS = 32.0;
    private static final double MIN_RADIUS = 1.0;
    private static final double MAX_RADIUS = 128.0;
    private static final int DEFAULT_LIMIT = 20;
    private static final int MIN_LIMIT = 1;
    private static final int MAX_LIMIT = 100;

    private WebRegistryPackets() {
    }

    /**
     * 向已认证的 WebSocket 会话发送完整注册表快照；必须在 {@code hello_ack} 入队之后调用。
     */
    public static void sendSnapshot(EditorEndpoint endpoint) {
        if (!(endpoint instanceof WebSocketSession session) || session.isClosed()) return;

        JsonObject ids = new JsonObject();
        for (String kind : SNAPSHOT_KINDS) {
            List<String> values;
            try {
                values = RegistryService.allForSnapshot(kind);
            } catch (RuntimeException e) {
                values = null;
            }
            if (values == null) continue;

            JsonArray array = new JsonArray(values.size());
            for (String value : values) array.add(value);
            ids.add(kind, array);
        }

        JsonObject data = new JsonObject();
        data.add("ids", ids);
        session.sendCritical(wrap("registry.snapshot", data, ""));
    }

    /**
     * {@code world.nearbyEntities}：参数解析可在任意线程，世界读取与响应在主线程执行。
     */
    public static void handleNearbyEntities(EditorEndpoint endpoint, JsonObject data, String id) {
        NearbyRequest request;
        try {
            request = parseRequest(data);
        } catch (IllegalArgumentException e) {
            sendError(endpoint, id, e.getMessage());
            return;
        }

        Minecraft mc = Minecraft.getInstance();
        if (!mc.isSameThread()) {
            mc.execute(() -> runNearbyEntities(endpoint, request, id));
            return;
        }
        runNearbyEntities(endpoint, request, id);
    }

    private static NearbyRequest parseRequest(JsonObject data) {
        JsonObject source = data == null ? new JsonObject() : data;

        double radius = DEFAULT_RADIUS;
        if (source.has("radius")) {
            JsonElement element = source.get("radius");
            if (!isNumber(element)) throw new IllegalArgumentException("invalid radius");
            radius = element.getAsDouble();
            if (!Double.isFinite(radius) || radius < MIN_RADIUS || radius > MAX_RADIUS) {
                throw new IllegalArgumentException("radius out of range: 1..128");
            }
        }

        int limit = DEFAULT_LIMIT;
        if (source.has("limit")) {
            JsonElement element = source.get("limit");
            if (!isNumber(element)) throw new IllegalArgumentException("invalid limit");
            double rawLimit = element.getAsDouble();
            if (!Double.isFinite(rawLimit) || rawLimit < MIN_LIMIT || rawLimit > MAX_LIMIT
                    || rawLimit != Math.rint(rawLimit)) {
                throw new IllegalArgumentException("limit out of range: integer 1..100");
            }
            limit = (int) rawLimit;
        }

        String typeId = null;
        if (source.has("typeId")) {
            JsonElement element = source.get("typeId");
            if (!isString(element)) throw new IllegalArgumentException("invalid typeId");
            String value = element.getAsString().trim();
            if (!value.isEmpty()) {
                if (ResourceLocation.tryParse(value) == null) {
                    throw new IllegalArgumentException("invalid typeId: " + value);
                }
                typeId = value;
            }
        }

        String query = null;
        if (source.has("query")) {
            JsonElement element = source.get("query");
            if (!isString(element)) throw new IllegalArgumentException("invalid query");
            String value = element.getAsString().trim();
            if (!value.isEmpty()) query = value;
        }

        return new NearbyRequest(radius, limit, typeId,
                query == null ? null : query.toLowerCase(Locale.ROOT));
    }

    private static boolean isNumber(JsonElement element) {
        return element != null
                && element.isJsonPrimitive()
                && element.getAsJsonPrimitive().isNumber();
    }

    private static boolean isString(JsonElement element) {
        return element != null
                && element.isJsonPrimitive()
                && element.getAsJsonPrimitive().isString();
    }

    private static void runNearbyEntities(EditorEndpoint endpoint, NearbyRequest request, String id) {
        try {
            Minecraft mc = Minecraft.getInstance();
            Player player = mc.player;
            ClientLevel level = mc.level;
            if (player == null || level == null) {
                sendError(endpoint, id, "not in world");
                return;
            }

            Vec3 origin = player.position();
            double radiusSquared = request.radius() * request.radius();
            List<NearbyMatch> matches = new ArrayList<>();

            for (Entity entity : level.entitiesForRendering()) {
                if (entity == null || entity == player || entity.isRemoved()) continue;
                if (entity.getUUID().equals(player.getUUID())) continue;

                String typeId = EntityType.getKey(entity.getType()).toString();
                if (request.typeId() != null && !request.typeId().equals(typeId)) continue;

                String uuid = entity.getUUID().toString();
                String name = entity.getName().getString();
                if (request.query() != null
                        && !matchesQuery(request.query(), name, uuid, typeId)) {
                    continue;
                }

                double distanceSquared = entity.position().distanceToSqr(origin);
                if (!Double.isFinite(distanceSquared) || distanceSquared > radiusSquared) continue;

                matches.add(new NearbyMatch(
                        uuid,
                        typeId,
                        name,
                        entity.getX(),
                        entity.getY(),
                        entity.getZ(),
                        Math.sqrt(distanceSquared)));
            }

            matches.sort(Comparator.comparingDouble(NearbyMatch::distance)
                    .thenComparing(NearbyMatch::uuid));

            boolean truncated = matches.size() > request.limit();
            int count = Math.min(matches.size(), request.limit());
            JsonArray result = new JsonArray(count);
            for (int i = 0; i < count; i++) {
                NearbyMatch match = matches.get(i);
                JsonObject item = new JsonObject();
                item.addProperty("uuid", match.uuid());
                item.addProperty("typeId", match.typeId());
                item.addProperty("name", match.name());
                item.addProperty("x", match.x());
                item.addProperty("y", match.y());
                item.addProperty("z", match.z());
                item.addProperty("distance", match.distance());
                item.addProperty("selector", "uuid:" + match.uuid());
                result.add(item);
            }

            JsonObject originData = new JsonObject();
            originData.addProperty("x", origin.x);
            originData.addProperty("y", origin.y);
            originData.addProperty("z", origin.z);

            JsonObject out = new JsonObject();
            out.addProperty("dimension", level.dimension().location().toString());
            out.add("origin", originData);
            out.add("matches", result);
            out.addProperty("truncated", truncated);
            endpoint.sendCritical(wrap("world.nearbyEntities.result", out, id));
        } catch (RuntimeException e) {
            sendError(endpoint, id, "world.nearbyEntities failed: " + e.getMessage());
        }
    }

    private static boolean matchesQuery(String query, String name, String uuid, String typeId) {
        return name.toLowerCase(Locale.ROOT).contains(query)
                || uuid.toLowerCase(Locale.ROOT).contains(query)
                || typeId.toLowerCase(Locale.ROOT).contains(query);
    }

    private static void sendError(EditorEndpoint endpoint, String id, String message) {
        JsonObject data = new JsonObject();
        data.addProperty("error", message);
        endpoint.sendCritical(wrap("error", data, id));
    }

    private static String wrap(String type, JsonObject data, String id) {
        JsonObject out = new JsonObject();
        out.addProperty("type", type);
        out.add("data", data);
        if (id != null && !id.isEmpty()) {
            out.addProperty("id", id);
        }
        return out.toString();
    }

    private record NearbyRequest(double radius, int limit, String typeId, String query) {
    }

    private record NearbyMatch(String uuid, String typeId, String name,
                               double x, double y, double z, double distance) {
    }
}
