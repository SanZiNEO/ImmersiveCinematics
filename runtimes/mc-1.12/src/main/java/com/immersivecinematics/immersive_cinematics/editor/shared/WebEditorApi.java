package com.immersivecinematics.immersive_cinematics.editor.shared;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.immersivecinematics.immersive_cinematics.api.editor.EditorCommandAck;
import com.immersivecinematics.immersive_cinematics.api.editor.EditorEndpoint;
import com.immersivecinematics.immersive_cinematics.api.editor.EditorHostApi;
import com.immersivecinematics.immersive_cinematics.api.editor.EditorPlaybackControl;
import com.immersivecinematics.immersive_cinematics.api.editor.EditorPushResult;
import com.immersivecinematics.immersive_cinematics.editor.webui.WebRegistryPackets;
import com.immersivecinematics.immersive_cinematics.script.ScriptValidator;
import com.immersivecinematics.immersive_cinematics.script.schema.SchemaExporter;
import com.immersivecinematics.immersive_cinematics.trigger.network.C2SScriptSavedPacket;
import com.immersivecinematics.immersive_cinematics.trigger.network.NetworkHandler;
import net.minecraft.client.Minecraft;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;

/**
 * Editor 客户端消息路由：与传输层解耦，只依赖 {@link EditorEndpoint} 与 {@link EditorHostApi}。
 *
 * <p>协议：{ "type": "...", "data": {...}, "id": "..." }。响应分两条通道：
 * 关键文本（{@code hello_ack} / 命令回执 / {@code error} / {@code script.saved} …）走
 * {@link EditorEndpoint#sendCritical}；{@code playback.state} 由 {@link EditorHostApi#push()} 广播。</p>
 *
 * <p>线程契约：只在 Minecraft 主线程调用（线程切换由 {@code EditorSessionRegistry.handle} 负责）。
 * 宿主未装配或编辑器总开关关闭时，所有消息静默丢弃。</p>
 */
public final class WebEditorApi {

    public static final String SYNC_TIME = "editor.syncTime";

    /** JavaScript 安全整数上限：修订号跨 WebSocket 传输时不得丢失精度。 */
    private static final BigDecimal MAX_SAFE_REVISION = BigDecimal.valueOf(9007199254740991L);

    private WebEditorApi() {
    }

    /**
     * 处理一条 Editor 文本消息：按 {@code type} 分发，异常只记日志不回抛。
     */
    public static void handle(String message, EditorEndpoint endpoint) {
        EditorHostApi host = EditorRuntime.host();
        if (host == null || !host.isEnabled()) return;
        try {
            JsonObject root = new JsonParser().parse(message).getAsJsonObject();
            String type = root.has("type") ? root.get("type").getAsString() : "";
            JsonObject data = root.has("data") && root.get("data").isJsonObject()
                    ? root.getAsJsonObject("data") : new JsonObject();
            String id = root.has("id") ? root.get("id").getAsString() : "";
            if (!SYNC_TIME.equals(type)) {
                System.out.println("[IC-WebUI-Backend] <= " + type + " id=" + id);
            }

            switch (type) {
                case "hello":
                    handleHello(host, endpoint, data);
                    break;
                case "script.list":
                    handleScriptList(endpoint, id);
                    break;
                case "script.load":
                    handleScriptLoad(endpoint, data, id);
                    break;
                case "script.save":
                    handleScriptSave(endpoint, data, id);
                    break;
                case "script.delete":
                    handleScriptDelete(endpoint, data, id);
                    break;
                case "script.new":
                    handleScriptNew(endpoint, id);
                    break;
                case "script.validate":
                    handleScriptValidate(endpoint, data, id);
                    break;
                case "registry.query":
                    handleRegistryQuery(endpoint, data, id);
                    break;
                case "registry.get":
                    handleRegistryGet(endpoint, data, id);
                    break;
                case "world.nearbyEntities":
                    WebRegistryPackets.handleNearbyEntities(endpoint, data, id);
                    break;
                case "schema.get":
                    handleSchemaGet(endpoint, id);
                    break;
                case "script.graph":
                    handleScriptGraph(endpoint, id);
                    break;
                case "resource.list":
                    handleResourceList(endpoint, data, id);
                    break;
                case "editor.seek":
                    if (isV2Clock(data)) {
                        handleV2Seek(host, endpoint, data, id);
                    } else {
                        System.out.println("[IC-WebUI-Backend] seek " + data);
                        applySeek(host, endpoint, data, id);
                    }
                    break;
                case "editor.play":
                    if (isV2Clock(data)) {
                        handleV2Play(host, endpoint, data, id);
                    } else {
                        System.out.println("[IC-WebUI-Backend] play");
                        handlePlay(host, endpoint, data, id);
                    }
                    break;
                case SYNC_TIME:
                    if (isV2Clock(data)) {
                        handleV2SyncTime(host, endpoint, data);
                    } else {
                        handleSyncTime(host, endpoint, data);
                    }
                    break;
                case "editor.pause":
                    if (isV2Clock(data)) {
                        handleV2Pause(host, endpoint, data, id);
                    } else {
                        System.out.println("[IC-WebUI-Backend] pause");
                        handlePause(host, endpoint, data, id);
                    }
                    break;
                case "editor.stop":
                    if (isV2Clock(data)) {
                        handleV2Stop(host, endpoint, data, id);
                    } else {
                        System.out.println("[IC-WebUI-Backend] stop");
                        handleStop(host, endpoint, data, id);
                    }
                    break;
                case "editor.setCamera":
                    handleSetCamera(host, endpoint, data, id);
                    break;
                case "editor.previewConfig":
                    handlePreviewConfig(endpoint, id);
                    break;
                case "editor.pushScript":
                    handlePushScript(host, endpoint, data, id);
                    break;
                case "editor.enter_flight_mode":
                    applyEnterFlightMode(host, endpoint, data, id);
                    break;
                case "editor.exit_flight_mode":
                    handleFlightExit(host, endpoint, id, true);
                    break;
                case "editor.cancel_flight_mode":
                    handleFlightExit(host, endpoint, id, false);
                    break;
                default:
                    sendError(endpoint, id, "unknown type: " + type);
                    break;
            }
        } catch (Exception e) {
            System.err.println("[IC-WebUI] api error: " + e.getMessage());
        }
    }

    private static void handleHello(EditorHostApi host, EditorEndpoint endpoint, JsonObject request) {
        JsonObject data = new JsonObject();
        data.addProperty("version", "0.3.6");
        data.addProperty("name", "ImmersiveCinematics");
        JsonArray caps = new JsonArray();
        TreeSet<String> available = new TreeSet<>(host.capabilities());
        available.add("push.validate");
        EditorPlaybackAdapter adapter = asAdapter(host);
        if (adapter != null) {
            // 两代时钟并列宣告；只有 WebUI（本 WebSocket 路由）参与 v2 协商。
            available.add("editor.clock");
            available.add("editor.clock.v2");
            adapter.noteHello(endpoint.endpointId(), helloV2Preference(request));
        }
        for (String c : available) caps.add(c);
        data.add("capabilities", caps);
        data.addProperty("schemaHash", host.schemaHash());
        data.addProperty("scriptRoot", ScriptFileService.scriptRootDisplay());
        endpoint.sendCritical(wrap("hello_ack", data, ""));
        WebRegistryPackets.sendSnapshot(endpoint);
    }

    /**
     * hello 的 v2 意愿：{@code null} = 未带请求能力字段（之后由 v2 marker 选择）；
     * 否则以 {@code clock:"editor-v2"} 或请求能力列表中的 {@code editor.clock.v2} 为准。
     */
    private static Boolean helloV2Preference(JsonObject data) {
        boolean hasRequest = false;
        boolean v2 = false;
        JsonElement clock = data.get("clock");
        if (clock != null) {
            hasRequest = true;
            if (isString(clock, "editor-v2")) v2 = true;
        }
        JsonElement capabilities = data.get("capabilities");
        if (capabilities != null) {
            hasRequest = true;
            if (capabilities.isJsonArray()) {
                for (JsonElement cap : capabilities.getAsJsonArray()) {
                    if (isString(cap, "editor.clock.v2")) {
                        v2 = true;
                        break;
                    }
                }
            } else if (capabilities.isJsonObject() && capabilities.getAsJsonObject().has("editor.clock.v2")) {
                v2 = true;
            }
        }
        return hasRequest ? v2 : null;
    }

    private static boolean isString(JsonElement value, String expected) {
        return value != null && value.isJsonPrimitive()
                && value.getAsJsonPrimitive().isString()
                && expected.equals(value.getAsString());
    }

    private static void handleScriptList(EditorEndpoint endpoint, String id) {
        List<String> files = ScriptFileService.listScripts();
        JsonArray arr = new JsonArray();
        for (String f : files) arr.add(f);
        JsonObject data = new JsonObject();
        data.add("files", arr);
        endpoint.sendCritical(wrap("script.list.result", data, id));
    }

    private static void handleScriptLoad(EditorEndpoint endpoint, JsonObject data, String id) {
        try {
            String path = data.get("path").getAsString();
            String json = ScriptFileService.loadScript(path);
            JsonObject doc = new JsonParser().parse(json).getAsJsonObject();
            JsonObject out = new JsonObject();
            out.addProperty("path", path);
            out.add("doc", doc);
            endpoint.sendCritical(wrap("script.loaded", out, id));
        } catch (Exception e) {
            sendError(endpoint, id, "load failed: " + e.getMessage());
        }
    }

    private static void handleScriptSave(EditorEndpoint endpoint, JsonObject data, String id) {
        try {
            String path = data.get("path").getAsString();
            String json = data.get("doc").toString();
            ScriptFileService.saveScript(path, json);
            boolean serverNotified = notifyScriptSaved(path);
            JsonObject out = new JsonObject();
            out.addProperty("path", path);
            out.addProperty("serverNotified", serverNotified);
            endpoint.sendCritical(wrap("script.saved", out, id));
        } catch (Exception e) {
            sendError(endpoint, id, "save failed: " + e.getMessage());
        }
    }

    /**
     * 保存成功后通知服务端登记文件指纹并广播；通知失败不影响已落盘的保存结果。
     *
     * @return {@code true} = 客户端已向服务端发出登记包（连接存在、发送调用未抛异常）；
     *         {@code false} = 无连接或发送异常
     */
    private static boolean notifyScriptSaved(String path) {
        try {
            if (Minecraft.getMinecraft().getConnection() == null) return false;
            String fileName = path.contains("/") ? path.substring(path.lastIndexOf('/') + 1) : path;
            NetworkHandler.sendToServer(new C2SScriptSavedPacket(fileName));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static void handleScriptValidate(EditorEndpoint endpoint, JsonObject data, String id) {
        try {
            JsonElement doc = data.get("doc");
            String json = doc == null ? "{}" : doc.toString();
            List<String> issues = ScriptValidator.validate(json);
            JsonObject out = new JsonObject();
            out.addProperty("ok", ScriptValidator.errorsOf(issues).isEmpty());
            JsonArray arr = new JsonArray();
            for (String issue : issues) arr.add(issue);
            out.add("issues", arr);
            endpoint.sendCritical(wrap("script.validate.result", out, id));
        } catch (Exception e) {
            sendError(endpoint, id, "validate failed: " + e.getMessage());
        }
    }

    private static void handleRegistryQuery(EditorEndpoint endpoint, JsonObject data, String id) {
        try {
            String kind = data.has("kind") ? data.get("kind").getAsString() : "";
            String query = data.has("query") ? data.get("query").getAsString() : "";
            int limit = data.has("limit") && data.get("limit").isJsonPrimitive()
                    ? data.get("limit").getAsInt() : 50;
            List<String> matches = RegistryService.query(kind, query, limit);
            JsonObject out = new JsonObject();
            out.addProperty("kind", kind);
            JsonArray arr = new JsonArray();
            for (String m : matches) arr.add(m);
            out.add("matches", arr);
            endpoint.sendCritical(wrap("registry.query.result", out, id));
        } catch (Exception e) {
            sendError(endpoint, id, "registry query failed: " + e.getMessage());
        }
    }

    private static void handleRegistryGet(EditorEndpoint endpoint, JsonObject data, String id) {
        try {
            String kind = data.has("kind") ? data.get("kind").getAsString() : "";
            List<String> values = RegistryService.getAll(kind);
            JsonObject out = new JsonObject();
            out.addProperty("kind", kind);
            JsonArray arr = new JsonArray();
            for (String v : values) arr.add(v);
            out.add("values", arr);
            endpoint.sendCritical(wrap("registry.get.result", out, id));
        } catch (Exception e) {
            sendError(endpoint, id, "registry get failed: " + e.getMessage());
        }
    }

    private static void handleScriptDelete(EditorEndpoint endpoint, JsonObject data, String id) {
        try {
            String path = data.get("path").getAsString();
            ScriptFileService.deleteScript(path);
            JsonObject out = new JsonObject();
            out.addProperty("path", path);
            endpoint.sendCritical(wrap("script.deleted", out, id));
        } catch (Exception e) {
            sendError(endpoint, id, "delete failed: " + e.getMessage());
        }
    }

    private static void handleScriptNew(EditorEndpoint endpoint, String id) {
        JsonObject data = new JsonObject();
        data.addProperty("path", ScriptFileService.nextUntitledPath());
        data.add("doc", new JsonParser().parse(ScriptFileService.newScriptJson()).getAsJsonObject());
        endpoint.sendCritical(wrap("script.new.result", data, id));
    }

    private static void handleSchemaGet(EditorEndpoint endpoint, String id) {
        JsonObject schema = SchemaExporter.exportAll();
        JsonObject data = new JsonObject();
        data.add("schema", schema);
        endpoint.sendCritical(wrap("schema.data", data, id));
    }

    /**
     * 脚本架构图数据：扫描 scripts 目录返回 节点 / 边 / 分区 / 提示。
     * 全量重扫（无增量），前端每次打开视图或手动刷新时请求一次。
     */
    private static void handleScriptGraph(EditorEndpoint endpoint, String id) {
        JsonObject data = ScriptGraphService.buildGraph();
        System.out.println("[IC-WebUI-Backend] script.graph nodes=" + data.getAsJsonArray("nodes").size()
                + " edges=" + data.getAsJsonArray("edges").size());
        endpoint.sendCritical(wrap("script.graph.result", data, id));
    }

    /**
     * 资源列举：返回 {@code resource/} 下的文本 key 清单 / 图片 / 音频 / 视频文件，
     * 供编辑器 {@code @lang:<key>} 与 {@code path} 字段的浏览控件使用。
     * 只读；路径经 {@link ResourceFileService#resolveSafe} 校验（拒绝 {@code ../} 越界）。
     */
    private static void handleResourceList(EditorEndpoint endpoint, JsonObject data, String id) {
        try {
            String kind = data.has("kind") ? data.get("kind").getAsString() : "";
            String dir = data.has("dir") ? data.get("dir").getAsString() : "";
            JsonObject out = ResourceFileService.list(kind, dir);
            endpoint.sendCritical(wrap("resource.list.result", out, id));
        } catch (Exception e) {
            sendError(endpoint, id, "resource.list failed: " + e.getMessage());
        }
    }

    private static void applySeek(EditorHostApi host, EditorEndpoint endpoint, JsonObject data, String id) {
        if (v2RoundActive(host)) {
            sendAck(endpoint, id, "seek", false, "editor clock v2 active");
            return;
        }
        String identityReason = actionIdentityRejectReason(host, data);
        if (identityReason != null) {
            sendAck(endpoint, id, "seek", false, identityReason);
            return;
        }
        JsonElement time = data.get("time");
        if (time == null || !time.isJsonPrimitive() || !time.getAsJsonPrimitive().isNumber()) {
            sendAck(endpoint, id, "seek", false, "missing time");
            return;
        }
        double seconds = time.getAsDouble();
        if (!Double.isFinite(seconds) || seconds < 0) {
            sendAck(endpoint, id, "seek", false, "invalid time");
            return;
        }
        host.playback().seek(seconds);
        pushPlaybackState();
        sendAck(endpoint, id, "seek", true, null);
    }

    private static void handlePlay(EditorHostApi host, EditorEndpoint endpoint, JsonObject data, String id) {
        if (v2RoundActive(host)) {
            sendAck(endpoint, id, "play", false, "editor clock v2 active");
            return;
        }
        String identityReason = actionIdentityRejectReason(host, data);
        if (identityReason != null) {
            sendAck(endpoint, id, "play", false, identityReason);
            return;
        }
        if ("editor".equals(stringField(data, "clock"))) {
            Double start = readTime(data, "start");
            EditorPlaybackAdapter adapter = editorClockOwner(host, endpoint, data);
            if (start == null || adapter == null) {
                sendAck(endpoint, id, "play", false, start == null ? "invalid start" : "document not owned");
                return;
            }
            boolean ok = adapter.playFromEditorClock(start);
            pushPlaybackState();
            sendAck(endpoint, id, "play", ok, ok ? null : "playback not started");
            return;
        }
        host.playback().play();
        pushPlaybackState();
        boolean ok = host.playback().isPlaying();
        sendAck(endpoint, id, "play", ok, ok ? null : "playback not started");
    }

    private static void handleSyncTime(EditorHostApi host, EditorEndpoint endpoint, JsonObject data) {
        if (v2RoundActive(host)) return;
        EditorPlaybackAdapter adapter = editorClockOwner(host, endpoint, data);
        Double seconds = readTime(data, "time");
        if (adapter != null && seconds != null) adapter.syncEditorTime(seconds);
    }

    private static void handlePause(EditorHostApi host, EditorEndpoint endpoint, JsonObject data, String id) {
        if (v2RoundActive(host)) {
            sendAck(endpoint, id, "pause", false, "editor clock v2 active");
            return;
        }
        if (data.has("time")) {
            EditorPlaybackAdapter adapter = editorClockOwner(host, endpoint, data);
            Double seconds = readTime(data, "time");
            if (adapter == null || seconds == null) {
                sendAck(endpoint, id, "pause", false, seconds == null ? "invalid time" : "document not owned");
                return;
            }
            boolean ok = adapter.pauseAtEditorTime(seconds);
            pushPlaybackState();
            sendAck(endpoint, id, "pause", ok, ok ? null : "preview frame unavailable");
            return;
        }
        String identityReason = actionIdentityRejectReason(host, data);
        if (identityReason != null) {
            sendAck(endpoint, id, "pause", false, identityReason);
            return;
        }
        host.playback().pause();
        pushPlaybackState();
        sendAck(endpoint, id, "pause", true, null);
    }

    /** 时钟控制跟随该端点的当前文档，同一文档热更新不改变控制权。 */
    private static EditorPlaybackAdapter editorClockOwner(EditorHostApi host, EditorEndpoint endpoint, JsonObject data) {
        EditorPlaybackAdapter adapter = asAdapter(host);
        if (adapter == null) return null;
        String documentId = stringField(data, "documentId");
        return documentId != null && adapter.ownsActiveDocument(documentId, endpoint.endpointId()) ? adapter : null;
    }

    private static Double readTime(JsonObject data, String field) {
        JsonElement value = data.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return null;
        double seconds = value.getAsDouble();
        return Double.isFinite(seconds) && seconds >= 0 ? seconds : null;
    }

    private static void handleStop(EditorHostApi host, EditorEndpoint endpoint, JsonObject data, String id) {
        if (v2RoundActive(host)) {
            sendAck(endpoint, id, "stop", false, "editor clock v2 active");
            return;
        }
        String identityReason = actionIdentityRejectReason(host, data);
        if (identityReason != null) {
            sendAck(endpoint, id, "stop", false, identityReason);
            return;
        }
        host.playback().stop();
        pushPlaybackState();
        sendAck(endpoint, id, "stop", true, null);
    }

    private static void handleSetCamera(EditorHostApi host, EditorEndpoint endpoint, JsonObject data, String id) {
        if (v2RoundActive(host)) {
            sendAck(endpoint, id, "setCamera", false, "editor clock v2 active");
            return;
        }
        float yaw;
        float pitch;
        float roll;
        float fov;
        float zoom;
        try {
            yaw = data.has("yaw") ? data.get("yaw").getAsFloat() : 0f;
            pitch = data.has("pitch") ? data.get("pitch").getAsFloat() : 0f;
            roll = data.has("roll") ? data.get("roll").getAsFloat() : 0f;
            fov = data.has("fov") ? data.get("fov").getAsFloat() : 70f;
            zoom = data.has("zoom") ? data.get("zoom").getAsFloat() : 1f;
        } catch (RuntimeException e) {
            sendAck(endpoint, id, "setCamera", false, "invalid camera");
            return;
        }
        host.playback().setCamera(yaw, pitch, roll, fov, zoom);
        sendAck(endpoint, id, "setCamera", true, null);
    }

    /** 预览固定 1920×1080@60：请求字段忽略，回执固定值。 */
    private static void handlePreviewConfig(EditorEndpoint endpoint, String id) {
        PreviewConfig config = PreviewConfig.fixed();
        JsonObject out = new JsonObject();
        out.addProperty("mode", config.wireName());
        out.addProperty("width", config.width());
        out.addProperty("height", config.height());
        out.addProperty("fps", config.fps());
        out.addProperty("keyframeIntervalSeconds", config.keyframeIntervalSeconds());
        out.addProperty("encoder", config.encoderEnabled());
        endpoint.sendCritical(wrap("editor.previewConfig.result", out, id));
        EditorRuntime.requestPreviewFrame();
    }

    private static void handlePushScript(EditorHostApi host, EditorEndpoint endpoint, JsonObject data, String id) {
        if (hasPushDocumentContract(data)) {
            handleDocumentPushScript(host, endpoint, data, id);
            return;
        }
        if (v2RoundActive(host)) {
            sendAck(endpoint, id, "pushScript", false, "editor clock v2 active");
            return;
        }
        JsonElement script = data.get("script");
        if (script == null || !script.isJsonPrimitive() || !script.getAsJsonPrimitive().isString()) {
            sendAck(endpoint, id, "pushScript", false, "missing script");
            return;
        }
        String json = script.getAsString();
        System.out.println("[IC-WebUI-Backend] pushScript len=" + json.length());
        EditorPushResult result = host.playback().pushScript(json);
        // 编辑即预览：不要每次编辑都跳回 0，保留当前播放头位置。
        // 首次加载/新建由前端显式发送 editor.seek(0) 完成定位。
        pushPlaybackState();
        sendAck(endpoint, id, "pushScript", result.ok(), result.reason(), result.issues());
    }

    /**
     * 带文档身份的推送：只有 WebSocket WebUI 客户端会发送这三个字段。
     * 旧协议与 AUI 的 {@link com.immersivecinematics.immersive_cinematics.api.editor.EditorPlaybackControl#pushScript(String)}
     * 仍走原路径。
     */
    private static void handleDocumentPushScript(EditorHostApi host, EditorEndpoint endpoint,
                                                 JsonObject data, String id) {
        String documentId = stringField(data, "documentId");
        Long revision = readRevision(data);
        String mode = stringField(data, "mode");
        String script = stringField(data, "script");

        if (documentId == null || isBlank(documentId)) {
            sendPushAck(endpoint, id, EditorPushResult.failure(Collections.<String>emptyList(), "invalid documentId"),
                    documentId, revision);
            return;
        }
        if (revision == null) {
            sendPushAck(endpoint, id, EditorPushResult.failure(Collections.<String>emptyList(), "invalid revision"),
                    documentId, null);
            return;
        }
        if (!"replace".equals(mode) && !"update".equals(mode)) {
            sendPushAck(endpoint, id, EditorPushResult.failure(Collections.<String>emptyList(), "invalid mode"),
                    documentId, revision);
            return;
        }

        if (script != null) {
            System.out.println("[IC-WebUI-Backend] pushScript doc=" + documentId
                    + " rev=" + revision + " mode=" + mode + " len=" + script.length());
        }
        EditorPlaybackAdapter adapter = asAdapter(host);
        if (adapter == null) {
            sendPushAck(endpoint, id,
                    EditorPushResult.failure(Collections.<String>emptyList(), "document contract unsupported"),
                    documentId, revision);
            return;
        }
        EditorPushResult result = adapter.pushDocument(
                documentId, revision, mode, script, endpoint.endpointId());
        if (result.ok()) {
            // 失败保留旧画面 / 旧 v2 轮次，不触发共享状态覆盖所属端点。
            pushPlaybackState();
        }
        sendPushAck(endpoint, id, result, documentId, revision);
    }

    // ========== editor.clock.v2：严格身份 / 安全整数 / 轮次命令 ==========

    private static void handleV2Play(EditorHostApi host, EditorEndpoint endpoint, JsonObject data, String id) {
        EditorPlaybackAdapter adapter = asAdapter(host);
        if (adapter == null || !adapter.acceptV2Marker(endpoint.endpointId())) {
            sendV2Failure(endpoint, id, "play", data, "clock v2 not negotiated");
            return;
        }
        String mode = stringField(data, "mode");
        String documentId = stringField(data, "documentId");
        Long revision = readRevision(data);
        String playbackId = stringField(data, "playbackId");
        if (documentId == null || isBlank(documentId)) {
            sendV2Failure(endpoint, id, "play", data, "invalid documentId");
            return;
        }
        if (revision == null) {
            sendV2Failure(endpoint, id, "play", data, "invalid revision");
            return;
        }
        if (playbackId == null || isBlank(playbackId)) {
            sendV2Failure(endpoint, id, "play", data, "invalid playbackId");
            return;
        }
        if ("start".equals(mode)) {
            Double start = numberField(data, "start");
            if (start == null) {
                sendV2Failure(endpoint, id, "play", data, "invalid start");
                return;
            }
            // 契约要求显式 end：字段缺省拒绝；明确 JSON null 才表示无上界。
            if (!data.has("end")) {
                sendV2Failure(endpoint, id, "play", data, "missing end");
                return;
            }
            Double end = null;
            if (!data.get("end").isJsonNull()) {
                end = numberField(data, "end");
                if (end == null) {
                    sendV2Failure(endpoint, id, "play", data, "invalid end");
                    return;
                }
            }
            EditorPlaybackAdapter.V2Result result = adapter.startV2Round(
                    endpoint.endpointId(), documentId, revision, playbackId, start, end,
                    WebEditorApi::sendV2NaturalEnd);
            if (!result.ok()) {
                sendV2Failure(endpoint, id, "play", data, result.reason());
                return;
            }
            pushPlaybackState();
            sendV2Success(endpoint, id, "play", result.snapshot());
            return;
        }
        if ("resume".equals(mode)) {
            Long epoch = readSafeInteger(data, "epoch");
            if (epoch == null) {
                sendV2Failure(endpoint, id, "play", data, "invalid epoch");
                return;
            }
            EditorPlaybackAdapter.V2Result result = adapter.resumeV2Round(
                    endpoint.endpointId(), documentId, revision, playbackId, epoch);
            if (!result.ok()) {
                sendV2Failure(endpoint, id, "play", data, result.reason());
                return;
            }
            pushPlaybackState();
            sendV2Success(endpoint, id, "play", result.snapshot());
            return;
        }
        sendV2Failure(endpoint, id, "play", data, "invalid mode");
    }

    private static void handleV2Pause(EditorHostApi host, EditorEndpoint endpoint, JsonObject data, String id) {
        EditorPlaybackAdapter adapter = asAdapter(host);
        if (adapter == null || !adapter.acceptV2Marker(endpoint.endpointId())) {
            sendV2Failure(endpoint, id, "pause", data, "clock v2 not negotiated");
            return;
        }
        String documentId = stringField(data, "documentId");
        Long revision = readRevision(data);
        String playbackId = stringField(data, "playbackId");
        Long epoch = readSafeInteger(data, "epoch");
        if (documentId == null || isBlank(documentId)) {
            sendV2Failure(endpoint, id, "pause", data, "invalid documentId");
            return;
        }
        if (revision == null) {
            sendV2Failure(endpoint, id, "pause", data, "invalid revision");
            return;
        }
        if (playbackId == null || isBlank(playbackId)) {
            sendV2Failure(endpoint, id, "pause", data, "invalid playbackId");
            return;
        }
        if (epoch == null) {
            sendV2Failure(endpoint, id, "pause", data, "invalid epoch");
            return;
        }
        EditorPlaybackAdapter.V2Result result = adapter.pauseV2Round(
                endpoint.endpointId(), documentId, revision, playbackId, epoch);
        if (!result.ok()) {
            sendV2Failure(endpoint, id, "pause", data, result.reason());
            return;
        }
        pushPlaybackState();
        sendV2Success(endpoint, id, "pause", result.snapshot());
    }

    private static void handleV2Seek(EditorHostApi host, EditorEndpoint endpoint, JsonObject data, String id) {
        EditorPlaybackAdapter adapter = asAdapter(host);
        if (adapter == null || !adapter.acceptV2Marker(endpoint.endpointId())) {
            sendV2Failure(endpoint, id, "seek", data, "clock v2 not negotiated");
            return;
        }
        String documentId = stringField(data, "documentId");
        Long revision = readRevision(data);
        Double time = numberField(data, "time");
        if (documentId == null || isBlank(documentId)) {
            sendV2Failure(endpoint, id, "seek", data, "invalid documentId");
            return;
        }
        if (revision == null) {
            sendV2Failure(endpoint, id, "seek", data, "invalid revision");
            return;
        }
        if (time == null) {
            sendV2Failure(endpoint, id, "seek", data, "invalid time");
            return;
        }

        EditorPlaybackAdapter.V2Result result;
        if (isExplicitNull(data, "playbackId") && isExplicitNull(data, "epoch")) {
            // 初始静态定位明确不带轮次身份；不会复活 ended 轮次。
            result = adapter.seekV2Static(endpoint.endpointId(), documentId, revision, time);
        } else {
            String playbackId = stringField(data, "playbackId");
            Long epoch = readSafeInteger(data, "epoch");
            if (playbackId == null || isBlank(playbackId)) {
                sendV2Failure(endpoint, id, "seek", data, "invalid playbackId");
                return;
            }
            if (epoch == null) {
                sendV2Failure(endpoint, id, "seek", data, "invalid epoch");
                return;
            }
            result = adapter.seekV2Round(
                    endpoint.endpointId(), documentId, revision, playbackId, epoch, time);
        }
        if (!result.ok()) {
            sendV2Failure(endpoint, id, "seek", data, result.reason());
            return;
        }
        pushPlaybackState();
        sendV2Success(endpoint, id, "seek", result.snapshot());
    }

    private static void handleV2Stop(EditorHostApi host, EditorEndpoint endpoint, JsonObject data, String id) {
        EditorPlaybackAdapter adapter = asAdapter(host);
        if (adapter == null || !adapter.acceptV2Marker(endpoint.endpointId())) {
            sendV2Failure(endpoint, id, "stop", data, "clock v2 not negotiated");
            return;
        }
        String documentId = stringField(data, "documentId");
        Long revision = readRevision(data);
        String playbackId = stringField(data, "playbackId");
        Long epoch = readSafeInteger(data, "epoch");
        if (documentId == null || isBlank(documentId)) {
            sendV2Failure(endpoint, id, "stop", data, "invalid documentId");
            return;
        }
        if (revision == null) {
            sendV2Failure(endpoint, id, "stop", data, "invalid revision");
            return;
        }
        if (playbackId == null || isBlank(playbackId)) {
            sendV2Failure(endpoint, id, "stop", data, "invalid playbackId");
            return;
        }
        if (epoch == null) {
            sendV2Failure(endpoint, id, "stop", data, "invalid epoch");
            return;
        }
        EditorPlaybackAdapter.V2Result result = adapter.stopV2Round(
                endpoint.endpointId(), documentId, revision, playbackId, epoch);
        if (!result.ok()) {
            sendV2Failure(endpoint, id, "stop", data, result.reason());
            return;
        }
        // 回执使用被停止轮次的 playbackId / epoch 与 idle / 0；随后共享状态按无轮次广播。
        sendV2Success(endpoint, id, "stop", result.snapshot());
        pushPlaybackState();
    }

    private static void handleV2SyncTime(EditorHostApi host, EditorEndpoint endpoint, JsonObject data) {
        EditorPlaybackAdapter adapter = asAdapter(host);
        if (adapter == null || !adapter.acceptV2Marker(endpoint.endpointId())) {
            return;
        }
        String documentId = stringField(data, "documentId");
        Long revision = readRevision(data);
        String playbackId = stringField(data, "playbackId");
        Long epoch = readSafeInteger(data, "epoch");
        Double time = numberField(data, "time");
        if (documentId == null || isBlank(documentId) || revision == null
                || playbackId == null || isBlank(playbackId) || epoch == null
                || time == null || time < 0) {
            return;
        }
        adapter.syncV2Time(endpoint.endpointId(), documentId, revision, playbackId, epoch, time);
    }

    private static void sendV2NaturalEnd(EditorPlaybackAdapter.V2Ended ended) {
        EditorHostApi host = EditorRuntime.host();
        if (host == null || !host.isEnabled()) return;
        if (!host.push().endpoints().contains(ended.endpointId())) return;
        JsonObject data = new JsonObject();
        data.addProperty("time", ended.time());
        data.addProperty("playing", false);
        data.addProperty("clock", "editor-v2");
        data.addProperty("documentId", ended.documentId());
        data.addProperty("revision", ended.revision());
        data.addProperty("playbackId", ended.playbackId());
        data.addProperty("epoch", ended.epoch());
        data.addProperty("state", EditorPlaybackAdapter.V2State.ENDED.wire());
        // 自然结束是必达的单次转移：走关键队列，不能被拥塞按旧状态丢弃。
        host.push().send(ended.endpointId(), wrap("playback.state", data, ""));
    }

    private static void sendV2Success(EditorEndpoint endpoint, String id, String op,
                                      EditorPlaybackAdapter.V2Snapshot snapshot) {
        sendV2Ack(endpoint, id, op, true, null, snapshot.documentId(), snapshot.revision(),
                snapshot.playbackId(), snapshot.epoch(), snapshot.time(), snapshot.state().wire());
    }

    /** 失败回执只回显本次请求解析出的身份，不带服务端活动轮次 / 其他端点的状态。 */
    private static void sendV2Failure(EditorEndpoint endpoint, String id, String op,
                                      JsonObject data, String reason) {
        String documentId = stringField(data, "documentId");
        Long revision = readRevision(data);
        String playbackId = stringField(data, "playbackId");
        Long epoch = readSafeInteger(data, "epoch");
        sendV2Ack(endpoint, id, op, false, reason, documentId, revision, playbackId, epoch,
                null, null);
    }

    private static void sendV2Ack(EditorEndpoint endpoint, String id, String op, boolean ok,
                                  String reason, String documentId, Long revision,
                                  String playbackId, Long epoch, Double time, String state) {
        JsonObject data = new JsonObject();
        data.addProperty("op", op);
        data.addProperty("ok", ok);
        if (ok) {
            // 成功回执字段完整；静态定位的 playbackId / epoch 显式为 null。
            data.addProperty("documentId", documentId == null ? "" : documentId);
            data.addProperty("revision", revision == null ? 0L : revision);
            data.addProperty("playbackId", (String) playbackId);
            data.addProperty("epoch", (Number) epoch);
            data.addProperty("time", time == null ? 0.0 : time);
            data.addProperty("state", state);
        } else {
            // 失败只回显本次请求可解析的身份，不带服务端活动时间 / state / 其他端点头部。
            if (documentId != null) data.addProperty("documentId", documentId);
            if (revision != null) data.addProperty("revision", revision);
            if (playbackId != null) data.addProperty("playbackId", playbackId);
            if (epoch != null) data.addProperty("epoch", epoch);
        }
        if (reason != null) data.addProperty("reason", reason);
        endpoint.sendCritical(wrap("editor.ack", data, id));
    }

    private static boolean v2RoundActive(EditorHostApi host) {
        EditorPlaybackAdapter adapter = asAdapter(host);
        return adapter != null && adapter.hasEditorClockV2Round();
    }

    private static boolean isV2Clock(JsonObject data) {
        return isString(data.get("clock"), "editor-v2");
    }

    /** 带身份的 seek/play/pause/stop 必须先与当前活跃文档及其修订完全一致。 */
    private static String actionIdentityRejectReason(EditorHostApi host, JsonObject data) {
        if (!hasActionIdentity(data)) return null;
        String documentId = stringField(data, "documentId");
        Long revision = readRevision(data);
        if (documentId == null || isBlank(documentId)) {
            return "invalid documentId";
        }
        if (revision == null) {
            return "invalid revision";
        }
        EditorPlaybackAdapter adapter = asAdapter(host);
        if (adapter == null) {
            return "document contract unsupported";
        }
        return adapter.actionRejectReason(documentId, revision);
    }

    private static boolean hasPushDocumentContract(JsonObject data) {
        return data.has("documentId") || data.has("revision") || data.has("mode");
    }

    private static boolean hasActionIdentity(JsonObject data) {
        return data.has("documentId") || data.has("revision");
    }

    private static String stringField(JsonObject data, String name) {
        JsonElement value = data.get(name);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            return null;
        }
        return value.getAsString();
    }

    private static Long readRevision(JsonObject data) {
        return readSafeInteger(data, "revision");
    }

    /**
     * 修订 / epoch 必须是 JavaScript 安全整数范围内的非负整数；小数、字符串、负数与超限值
     * 一律拒绝，不做任何舍入。
     */
    private static Long readSafeInteger(JsonObject data, String field) {
        JsonElement value = data.get(field);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            return null;
        }
        try {
            BigDecimal number = value.getAsBigDecimal();
            if (number.signum() < 0) return null;
            BigDecimal normalized = number.stripTrailingZeros();
            if (normalized.scale() > 0) return null;
            if (normalized.compareTo(MAX_SAFE_REVISION) > 0) return null;
            return normalized.longValueExact();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 严格的 JSON 数字字段：字符串 / 布尔 / null / 非有限值都返回 {@code null}。 */
    private static Double numberField(JsonObject data, String field) {
        JsonElement value = data.get(field);
        if (value == null || value.isJsonNull() || !value.isJsonPrimitive()
                || !value.getAsJsonPrimitive().isNumber()) {
            return null;
        }
        double number = value.getAsDouble();
        return Double.isFinite(number) ? number : null;
    }

    /** 静态定位要求 {@code playbackId} / {@code epoch} 显式为 JSON null。 */
    private static boolean isExplicitNull(JsonObject data, String field) {
        JsonElement value = data.get(field);
        return value != null && value.isJsonNull();
    }

    private static void applyEnterFlightMode(EditorHostApi host, EditorEndpoint endpoint,
                                              JsonObject data, String id) {
        if (v2RoundActive(host)) {
            sendAck(endpoint, id, "enter_flight_mode", false, "editor clock v2 active");
            return;
        }
        // null = 前端未提供该字段；由飞控适配器回落到当前相机状态
        Double x;
        Double y;
        Double z;
        Float yaw;
        Float pitch;
        Float roll;
        Float fov;
        Float zoom;
        boolean absolute;
        try {
            x = data.has("x") ? data.get("x").getAsDouble() : null;
            y = data.has("y") ? data.get("y").getAsDouble() : null;
            z = data.has("z") ? data.get("z").getAsDouble() : null;
            yaw = data.has("yaw") ? data.get("yaw").getAsFloat() : null;
            pitch = data.has("pitch") ? data.get("pitch").getAsFloat() : null;
            roll = data.has("roll") ? data.get("roll").getAsFloat() : null;
            fov = data.has("fov") ? data.get("fov").getAsFloat() : null;
            zoom = data.has("zoom") ? data.get("zoom").getAsFloat() : null;
            absolute = data.has("absolute") && data.get("absolute").getAsBoolean();
        } catch (RuntimeException e) {
            sendAck(endpoint, id, "enter_flight_mode", false, "invalid flight params");
            return;
        }
        boolean ok = host.flight().enter(endpoint.endpointId(), x, y, z, yaw, pitch, roll, fov, zoom, absolute);
        sendAck(endpoint, id, "enter_flight_mode", ok, ok ? null : "flight session already active");
    }

    private static void handleFlightExit(EditorHostApi host, EditorEndpoint endpoint, String id, boolean record) {
        boolean ok = host.flight().exit(endpoint.endpointId(), record);
        String op = record ? "exit_flight_mode" : "cancel_flight_mode";
        sendAck(endpoint, id, op, ok,
                ok ? null : (host.flight().isActive() ? "not flight owner" : "flight not active"));
    }

    /**
     * 推送当前播放器状态（供预览屏按 50ms 节流调用，形成实时双向通信）。
     *
     * <p>有 v2 轮次时，所属端点只收带身份 / epoch / 精确 state 的定向状态；无轮次但当前文档
     * 所属端点已选择 v2 时，它收 {@code idle} 且 playbackId / epoch 显式为 null 的状态。
     * 其余端点继续收旧 {@code time/playing} 格式，旧共享广播不会覆盖 v2 所有者的身份状态。</p>
     */
    public static void pushPlaybackState() {
        EditorHostApi host = EditorRuntime.host();
        if (host == null || !host.isEnabled()) return;
        EditorPlaybackAdapter adapter = asAdapter(host);
        EditorPlaybackAdapter.V2Snapshot v2 = adapter == null ? null : adapter.v2RoundSnapshot();
        if (v2 == null && adapter != null) {
            // 无轮次的 v2 所有者（静态定位 / 停止后）也只收带身份与真实时间的 idle 状态。
            v2 = adapter.v2IdleSnapshot();
        }
        JsonObject legacyData = new JsonObject();
        // 编辑器播放头（编辑器播放实例的时钟；编辑器播放未激活时回落全局虚拟时钟）——游戏实例与编辑器播放实例各自计时，
        // 全局虚拟时钟不再代表编辑器播放头
        legacyData.addProperty("time", host.playback().timeSeconds());
        // playing = 用户正在播放（未暂停），不是“脚本已加载”
        legacyData.addProperty("playing", host.playback().isPlaying());
        String legacy = wrap("playback.state", legacyData, "");
        if (v2 == null) {
            host.push().broadcast(legacy);
            return;
        }

        double ownerTime = v2.state() == EditorPlaybackAdapter.V2State.ENDED
                ? v2.time() : host.playback().timeSeconds();
        JsonObject ownerData = new JsonObject();
        ownerData.addProperty("time", ownerTime);
        ownerData.addProperty("playing", v2.state() == EditorPlaybackAdapter.V2State.PLAYING);
        ownerData.addProperty("clock", "editor-v2");
        ownerData.addProperty("documentId", v2.documentId());
        ownerData.addProperty("revision", v2.revision());
        ownerData.addProperty("playbackId", v2.playbackId());
        ownerData.addProperty("epoch", v2.epoch());
        ownerData.addProperty("state", v2.state().wire());
        host.push().state(v2.endpointId(), wrap("playback.state", ownerData, ""));
        for (String endpointId : host.push().endpoints()) {
            if (!endpointId.equals(v2.endpointId())) {
                host.push().state(endpointId, legacy);
            }
        }
    }

    private static void sendAck(EditorEndpoint endpoint, String id, String op, boolean ok, String reason) {
        sendAck(endpoint, id, op, ok, reason, null);
    }

    private static void sendAck(EditorEndpoint endpoint, String id, String op, boolean ok, String reason,
                                List<String> issues) {
        EditorCommandAck ack = new EditorCommandAck(op, ok, reason);
        JsonObject data = new JsonObject();
        data.addProperty("op", ack.op());
        data.addProperty("ok", ack.ok());
        if (ack.reason() != null) data.addProperty("reason", ack.reason());
        if (issues != null && !issues.isEmpty()) {
            JsonArray arr = new JsonArray();
            for (String issue : issues) arr.add(issue);
            data.add("issues", arr);
        }
        endpoint.sendCritical(wrap("editor.ack", data, id));
    }

    /**
     * 带文档身份的 pushScript 回执：始终回显可解析的文档 id 与修订，失败仍带同一次请求的身份。
     */
    private static void sendPushAck(EditorEndpoint endpoint, String id, EditorPushResult result,
                                    String documentId, Long revision) {
        JsonObject data = new JsonObject();
        data.addProperty("op", "pushScript");
        data.addProperty("ok", result.ok());
        data.addProperty("documentId", documentId == null ? "" : documentId);
        if (revision != null) data.addProperty("revision", revision);
        if (result.reason() != null) data.addProperty("reason", result.reason());
        if (!result.issues().isEmpty()) {
            JsonArray arr = new JsonArray();
            for (String issue : result.issues()) arr.add(issue);
            data.add("issues", arr);
        }
        endpoint.sendCritical(wrap("editor.ack", data, id));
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

    /** 把宿主播放控制器收窄为 v2 适配器；不是本适配器时返回 {@code null}。 */
    private static EditorPlaybackAdapter asAdapter(EditorHostApi host) {
        EditorPlaybackControl playback = host.playback();
        return playback instanceof EditorPlaybackAdapter ? (EditorPlaybackAdapter) playback : null;
    }

    /** Java 8 没有 String#isBlank：对 null / 空白串统一判定为空。 */
    private static boolean isBlank(String text) {
        if (text == null) return true;
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isWhitespace(text.charAt(i))) return false;
        }
        return true;
    }
}
