package com.immersivecinematics.immersive_cinematics.editor.webui;

import com.immersivecinematics.immersive_cinematics.api.editor.EditorPush;

/**
 * 基于 WebSocket 会话表的 {@link EditorPush} 实现。
 *
 * <p>语义：{@link #broadcast(String)} 只用于 {@code playback.state}；
 * {@link #send(String, String)} 只用于关键文本（{@code flight.exit}）；
 * {@link #state(String, String)} 用于定向可合并状态（{@code flight.state}）。
 */
public final class WebSocketEditorPush implements EditorPush {

    @Override
    public void broadcast(String json) {
        for (WebSocketSession s : WebEditorServer.INSTANCE.sessions()) s.sendState(json);
    }

    @Override
    public boolean send(String endpointId, String json) {
        WebSocketSession s = WebEditorServer.INSTANCE.sessionById(endpointId);
        return s != null && s.sendCritical(json);
    }

    @Override
    public void state(String endpointId, String json) {
        WebSocketSession s = WebEditorServer.INSTANCE.sessionById(endpointId);
        if (s != null) s.sendState(json);
    }

    @Override
    public java.util.List<String> endpoints() {
        java.util.List<String> ids = new java.util.ArrayList<>();
        for (WebSocketSession s : WebEditorServer.INSTANCE.sessions()) ids.add(s.endpointId());
        return ids;
    }
}
