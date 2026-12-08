package com.immersivecinematics.immersive_cinematics.api.editor;

import java.util.List;

/**
 * 推送通道：按端点定向，或向全部端点广播。属于编辑器稳定合同（{@code api/editor}），
 * 纯 Java 接口，无传输层与游戏依赖。
 *
 * <p>语义边界固定为三条通道：{@link #broadcast} 只承载可合并的 {@code playback.state}；
 * {@link #send} 只承载关键文本（{@code flight.exit}）；{@link #state} 只承载定向可合并状态
 * （{@code flight.state}）。{@code preview.stats} 不走本接口，直接用
 * {@link EditorEndpoint#sendState} 单发。</p>
 *
 * <p>线程契约：实现方必须允许任意线程调用；消息投递顺序在单端点内保持先进先出。</p>
 */
public interface EditorPush {

    /**
     * 向所有端点广播可合并状态——只用于 {@code playback.state}。
     *
     * <p>非阻塞，允许在拥塞时丢旧；无端点时为空操作。</p>
     */
    void broadcast(String json);

    /**
     * 向指定端点发送关键文本（{@code flight.exit}）；端点不存在或无法入队时返回 {@code false}。
     */
    boolean send(String endpointId, String json);

    /**
     * 向指定端点发送可合并状态（{@code flight.state}）；非阻塞，允许丢旧，端点不存在时为空操作。
     */
    void state(String endpointId, String json);

    /**
     * 当前端点 id 快照（调用时刻的副本，调用方修改不影响内部表）。
     *
     * <p>线程契约：可在任意线程调用，返回的列表不要求可变。</p>
     */
    List<String> endpoints();
}
