package com.immersivecinematics.immersive_cinematics.api.editor;

/**
 * 编辑器端点：一条已建立的编辑器连接（WebUI 为一条 WebSocket，AUI 为一套游戏内界面）。
 *
 * <p>属于编辑器稳定合同（{@code api/editor}）：纯 Java 接口，无传输层与游戏依赖。实现方负责
 * 把「可合并状态」与「关键文本」分成两条发送通道——前者允许丢旧，后者必须可靠投递。</p>
 *
 * <p>稳定性：方法只增不删；{@link #endpointId()} 的取值一旦返回，在连接存续期间不得变化，
 * 也不得复用（同一 id 不指向两条不同连接）。</p>
 */
public interface EditorEndpoint {

    /**
     * 端点标识，非空，稳定到连接结束（WebUI 为 {@code "ws-<n>"}）。用作定向消息的寻址键。
     *
     * <p>线程契约：可在任意线程调用，返回值不可变。</p>
     */
    String endpointId();

    /**
     * 发送可合并状态（{@code playback.state} / {@code flight.state} / {@code preview.stats}）。
     *
     * <p>非阻塞；队列拥塞时允许丢弃旧状态，实现方不得在此抛异常或阻塞调用线程。</p>
     */
    void sendState(String json);

    /**
     * 发送关键文本（命令回执 / 错误 / {@code flight.exit}）：必须可靠入队。
     *
     * <p>返回 {@code false} 表示无法入队（端点已关闭或队列连关键区都满），调用方据此放弃该端点；
     * 实现方不得静默改写为可丢弃状态。</p>
     */
    boolean sendCritical(String json);

    /**
     * 发送关键文本的通用入口：默认等价于 {@link #sendCritical(String)}，供不区分传输层的调用方使用。
     *
     * <p>WebSocket 端点沿用 {@link #sendCritical(String)} 的既有语义；其它端点可覆写以接入自己的
     * 可靠通道。返回值即真实入队结果，调用方可直接据此判定能否继续使用该端点。</p>
     */
    default boolean sendText(String json) {
        return sendCritical(json);
    }

    /**
     * 端点是否仍可发送。关闭后应稳定返回 {@code false}。
     *
     * <p>线程契约：可在任意线程调用；用于快速判断，不代表随后一次发送必然成功。</p>
     */
    boolean isOpen();
}
