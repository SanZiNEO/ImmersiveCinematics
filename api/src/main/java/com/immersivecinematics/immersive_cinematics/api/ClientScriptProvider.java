package com.immersivecinematics.immersive_cinematics.api;

/**
 * 客户端本地脚本提供者（对外稳定面）：按脚本 id 提供原始脚本 JSON。
 *
 * <p>用于让外部模组 / 编辑器在没有服务端下发缓存的情况下，仍能按 id 发起播放：
 * 播放链路会先查服务端下发的脚本缓存，未命中时再按注册顺序询问已注册的提供者，
 * 首个返回可用 JSON 的提供者生效；单个提供者抛错会被隔离，不影响其它提供者与播放。
 *
 * <p><b>线程契约</b>：调用发生在客户端主线程（起播链路）。实现应尽快返回，避免阻塞。
 *
 * @see PlaybackObserver
 */
@FunctionalInterface
public interface ClientScriptProvider {

    /**
     * 解析脚本 id 对应的原始脚本 JSON。
     *
     * @param scriptId 脚本 id，非 {@code null}
     * @return 原始脚本 JSON；未找到返回 {@code null}。禁止抛受检异常
     */
    String resolveScriptJson(String scriptId);
}
