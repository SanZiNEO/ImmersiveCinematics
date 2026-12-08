package com.immersivecinematics.immersive_cinematics.api;

import com.immersivecinematics.immersive_cinematics.control.CompletionReason;

/**
 * 播放生命周期观察者（对外稳定面）：纯 Java 契约，供联机回执与编辑器预览等内部消费者解耦使用。
 *
 * <p>与 {@link PlaybackListener} 的区别：观察者按「是否编辑器驱动」区分播放来源，
 * 编辑器预览实例也会收到回调；事件在主线程逐个派发，回调异常被隔离，不影响其它观察者与播放本身。
 *
 * <p><b>线程契约</b>：仅客户端主线程。实现应尽快返回，阻塞会拖慢整条播放链路。
 */
public interface PlaybackObserver {

    /**
     * 播放实例开始播放。
     *
     * @param scriptId     脚本 id
     * @param instanceId   播放实例 id；匿名实例为空串
     * @param editorDriven 是否编辑器预览驱动
     */
    default void onPlaybackStarted(String scriptId, String instanceId, boolean editorDriven) {}

    /**
     * 播放实例结束播放（逐实例一次）。
     *
     * @param scriptId     脚本 id
     * @param instanceId   播放实例 id；匿名实例为空串
     * @param reason       结束原因
     * @param editorDriven 是否编辑器预览驱动
     */
    default void onPlaybackFinished(String scriptId, String instanceId, CompletionReason reason,
                                    boolean editorDriven) {}
}
