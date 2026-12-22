package com.immersivecinematics.immersive_cinematics.editor.webui;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.immersivecinematics.immersive_cinematics.api.editor.EditorEndpoint;
import com.immersivecinematics.immersive_cinematics.editor.shared.RegistryService;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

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
        if (!(endpoint instanceof WebSocketSession)) return;
        WebSocketSession session = (WebSocketSession) endpoint;
        if (session.isClosed()) return;

        JsonObject ids = new JsonObject();
        for (String kind : SNAPSHOT_KINDS) {
            List<String> values;
            try {
                values = RegistryService.allForSnapshot(kind);
            } catch (RuntimeException e) {
                values = null;
            }
            if (values == null) continue;

            JsonArray array = new JsonArray();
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

        Minecraft mc = Minecraft.getMinecraft();
        if (!mc.isCallingFromMinecraftThread()) {
            mc.addScheduledTask(() -> runNearbyEntities(endpoint, request, id));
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
                if (!isValidResourceLocation(value)) {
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

    /**
     * 1.12.2 的 {@link ResourceLocation} 构造器不校验字符集；按 1.21 的 {@code tryParse} 规则
     * 校验命名空间与路径（小写字母/数字/_.-，路径另允许 /）。
     */
    private static boolean isValidResourceLocation(String value) {
        if (value.isEmpty()) return false;
        int colon = value.indexOf(':');
        if (colon < 0) {
            return isValidResourcePath(value);
        }
        if (colon != value.lastIndexOf(':')) return false;
        return isValidResourceNamespace(value.substring(0, colon))
                && isValidResourcePath(value.substring(colon + 1));
    }

    private static boolean isValidResourceNamespace(String namespace) {
        if (namespace.isEmpty()) return false;
        for (int i = 0; i < namespace.length(); i++) {
            char c = namespace.charAt(i);
            if (c >= 'a' && c <= 'z') continue;
            if (c >= '0' && c <= '9') continue;
            if (c == '_' || c == '-' || c == '.') continue;
            return false;
        }
        return true;
    }

    private static boolean isValidResourcePath(String path) {
        if (path.isEmpty()) return false;
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c >= 'a' && c <= 'z') continue;
            if (c >= '0' && c <= '9') continue;
            if (c == '_' || c == '-' || c == '.' || c == '/') continue;
            return false;
        }
        return true;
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
            Minecraft mc = Minecraft.getMinecraft();
            EntityPlayer player = mc.player;
            WorldClient level = mc.world;
            if (player == null || level == null) {
                sendError(endpoint, id, "not in world");
                return;
            }

            Vec3d origin = player.getPositionVector();
            double radiusSquared = request.radius() * request.radius();
            List<NearbyMatch> matches = new ArrayList<>();
            UUID playerUuid = player.getUniqueID();

            for (Entity entity : level.loadedEntityList) {
                if (entity == null || entity == player || entity.isDead) continue;
                if (entity.getUniqueID().equals(playerUuid)) continue;

                ResourceLocation entityKey = EntityList.getKey(entity);
                if (entityKey == null && entity instanceof EntityPlayer) {
                    entityKey = new ResourceLocation("player");
                }
                String typeId = entityKey != null ? entityKey.toString() : "unknown";
                if (request.typeId() != null && !request.typeId().equals(typeId)) continue;

                String uuid = entity.getUniqueID().toString();
                String name = entity.getName();
                if (request.query() != null
                        && !matchesQuery(request.query(), name, uuid, typeId)) {
                    continue;
                }

                double dx = entity.posX - origin.x;
                double dy = entity.posY - origin.y;
                double dz = entity.posZ - origin.z;
                double distanceSquared = dx * dx + dy * dy + dz * dz;
                if (!Double.isFinite(distanceSquared) || distanceSquared > radiusSquared) continue;

                matches.add(new NearbyMatch(
                        uuid,
                        typeId,
                        name,
                        entity.posX,
                        entity.posY,
                        entity.posZ,
                        Math.sqrt(distanceSquared)));
            }

            matches.sort(Comparator.comparingDouble(NearbyMatch::distance)
                    .thenComparing(NearbyMatch::uuid));

            boolean truncated = matches.size() > request.limit();
            int count = Math.min(matches.size(), request.limit());
            JsonArray result = new JsonArray();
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
            out.addProperty("dimension", dimensionName(level));
            out.add("origin", originData);
            out.add("matches", result);
            out.addProperty("truncated", truncated);
            endpoint.sendCritical(wrap("world.nearbyEntities.result", out, id));
        } catch (RuntimeException e) {
            sendError(endpoint, id, "world.nearbyEntities failed: " + e.getMessage());
        }
    }

    /** 1.12.2 维度数字 id → 与 {@code S2CDimensionInfoPacket} 一致的字符串维度 id。 */
    private static String dimensionName(WorldClient level) {
        int id = level.provider.getDimension();
        if (id == 0) return "minecraft:overworld";
        if (id == -1) return "minecraft:the_nether";
        if (id == 1) return "minecraft:the_end";
        return "dim:" + id;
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

    private static final class NearbyRequest {
        private final double radius;
        private final int limit;
        private final String typeId;
        private final String query;

        NearbyRequest(double radius, int limit, String typeId, String query) {
            this.radius = radius;
            this.limit = limit;
            this.typeId = typeId;
            this.query = query;
        }

        double radius() {
            return radius;
        }

        int limit() {
            return limit;
        }

        String typeId() {
            return typeId;
        }

        String query() {
            return query;
        }
    }

    private static final class NearbyMatch {
        private final String uuid;
        private final String typeId;
        private final String name;
        private final double x;
        private final double y;
        private final double z;
        private final double distance;

        NearbyMatch(String uuid, String typeId, String name,
                    double x, double y, double z, double distance) {
            this.uuid = uuid;
            this.typeId = typeId;
            this.name = name;
            this.x = x;
            this.y = y;
            this.z = z;
            this.distance = distance;
        }

        String uuid() {
            return uuid;
        }

        String typeId() {
            return typeId;
        }

        String name() {
            return name;
        }

        double x() {
            return x;
        }

        double y() {
            return y;
        }

        double z() {
            return z;
        }

        double distance() {
            return distance;
        }
    }
}
