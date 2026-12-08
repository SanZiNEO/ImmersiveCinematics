package com.immersivecinematics.immersive_cinematics.api.editor;

/**
 * 会话登记与消息入口。属于编辑器稳定合同（{@code api/editor}），纯 Java 接口，
 * 无传输层与游戏依赖。
 *
 * <p>职责边界：本接口只负责端点集合的增删与「把消息交给编辑器处理」；消息解析与业务不在合同内。
 * 传输层（WebSocket / AUI 界面）只调用 {@link #attach} / {@link #detach} / {@link #handle}，
 * 不得绕过本接口直接投递。</p>
 */
public interface EditorSessionApi {

    /**
     * 登记端点；幂等（同一端点重复登记不产生第二次挂接回调）。
     *
     * <p>线程契约：可在任意线程调用；实现方负责与内部并发集合保持一致。</p>
     */
    void attach(EditorEndpoint endpoint);

    /**
     * 注销端点；幂等。只释放该端点自己的资源与飞控所有权，不影响其他端点。
     *
     * <p>线程契约：可在任意线程调用；未登记过的端点为空操作。</p>
     */
    void detach(EditorEndpoint endpoint);

    /**
     * 处理一条来自该端点的文本消息，内部切主线程执行（实现方负责线程切换）。
     *
     * <p>端点已注销时消息应被丢弃，不得再投递给编辑器逻辑。</p>
     */
    void handle(String message, EditorEndpoint endpoint);
}
