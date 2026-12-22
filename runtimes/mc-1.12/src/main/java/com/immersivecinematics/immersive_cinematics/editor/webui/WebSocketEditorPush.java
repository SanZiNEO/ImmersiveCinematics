package com.immersivecinematics.immersive_cinematics.editor.webui;

import com.immersivecinematics.immersive_cinematics.api.editor.EditorEndpoint;
import com.immersivecinematics.immersive_cinematics.api.editor.EditorPush;
import com.immersivecinematics.immersive_cinematics.editor.EditorSessionRegistry;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * 基于 {@link EditorSessionRegistry} 的统一推送实现：WebSocket 会话与其它编辑器端点共用同一张端点表。
 *
 * <p>语义：{@link #broadcast(String)} 只用于 {@code playback.state}，{@link #state(String, String)}
 * 只用于定向可合并状态（{@code flight.state}）；两者对 WebSocket 会话调用
 * {@link WebSocketSession#sendState(String)}，对其它端点改走可靠的
 * {@link EditorEndpoint#sendText(String)}。{@link #send(String, String)} 只用于关键文本
 * （{@code flight.exit}），WebSocket 会话沿用 {@link WebSocketSession#sendCritical(String)}，
 * 其它端点走 {@link EditorEndpoint#sendText(String)}，返回值为真实入队结果。端点不存在时
 * {@code send} 返回 {@code false}，其余为空操作。
 */
public final class WebSocketEditorPush implements EditorPush {

    private final EditorSessionRegistry registry;

    public WebSocketEditorPush(EditorSessionRegistry registry) {
        this.registry = registry;
    }

    /** 端点是否为本模组的 WebSocket 会话（预览流只服务这类端点）。 */
    public static boolean isWebSocketEndpoint(EditorEndpoint endpoint) {
        return endpoint instanceof WebSocketSession;
    }

    @Override
    public void broadcast(String json) {
        for (EditorEndpoint endpoint : registry.endpoints()) {
            if (endpoint instanceof WebSocketSession) {
                ((WebSocketSession) endpoint).sendState(json);
            } else {
                endpoint.sendText(json);
            }
        }
    }

    @Override
    public boolean send(String endpointId, String json) {
        EditorEndpoint endpoint = registry.endpointById(endpointId);
        if (endpoint == null) return false;
        if (endpoint instanceof WebSocketSession) {
            return ((WebSocketSession) endpoint).sendCritical(json);
        }
        return endpoint.sendText(json);
    }

    @Override
    public void state(String endpointId, String json) {
        EditorEndpoint endpoint = registry.endpointById(endpointId);
        if (endpoint == null) return;
        if (endpoint instanceof WebSocketSession) {
            ((WebSocketSession) endpoint).sendState(json);
        } else {
            endpoint.sendText(json);
        }
    }

    @Override
    public List<String> endpoints() {
        Collection<EditorEndpoint> snapshot = registry.endpoints();
        List<String> ids = new ArrayList<>(snapshot.size());
        for (EditorEndpoint endpoint : snapshot) ids.add(endpoint.endpointId());
        return ids;
    }
}
