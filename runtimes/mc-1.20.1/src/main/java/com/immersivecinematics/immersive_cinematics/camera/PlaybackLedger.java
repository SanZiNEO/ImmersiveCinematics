package com.immersivecinematics.immersive_cinematics.camera;

import com.immersivecinematics.immersive_cinematics.api.PlaybackObserver;
import com.immersivecinematics.immersive_cinematics.control.CompletionReason;
import com.immersivecinematics.immersive_cinematics.script.CinematicScript;
import com.immersivecinematics.immersive_cinematics.trigger.network.AckTracker;
import com.immersivecinematics.immersive_cinematics.trigger.network.C2SScriptPausePacket;
import com.immersivecinematics.immersive_cinematics.trigger.network.NetworkGuard;
import com.immersivecinematics.immersive_cinematics.trigger.network.NetworkHandler;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;

import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 播放账本：播放生命周期观察者登记与按序派发、暂停/恢复握手。
 *
 * 观察者（{@link PlaybackObserver}）在起播 / 结束点收到「是否编辑器驱动」标记；网络回执等副作用由观察者
 * 自行按来源过滤，本类只负责按注册顺序派发并隔离单个观察者的异常。暂停握手按实例发一条 + 登记 ACK 超时
 * 重发，触发时机 = 帧级暂停↔恢复转换。
 *
 * 线程：仅客户端主线程；发包只在事件帧发生。
 */
final class PlaybackLedger {

    /** 观察者异常日志分类（控制台 / 文件里的 {@code [Playback]}）。 */
    private static final String ERROR_CATEGORY = "Playback";
    /** 观察者异常日志限频键：所有观察者回调异常共用一桶（同一失败点不同观察者不重复刷屏）。 */
    private static final String ERROR_KEY = "PlaybackObserver";
    private static final long ERROR_INTERVAL_MS = 5000L;

    /** 上一帧的暂停状态，用于检测暂停↔恢复的转换。 */
    private boolean lastFramePaused = false;

    /**
     * 播放生命周期观察者（注册顺序 = 派发顺序，同一观察者对象只登记一次）。写方 =
     * {@code CameraManager#registerObserver}；读方 = 起播 / 结束派发。{@link CopyOnWriteArrayList}
     * 保证派发期间的注册 / 注销不破坏遍历。
     */
    private final CopyOnWriteArrayList<ObserverRegistration> observers = new CopyOnWriteArrayList<>();

    /**
     * 注册观察者（非 {@code null}）：同一观察者对象重复注册复用已有条目并返回原句柄（派发顺序不变）；
     * 已注销的条目不再复用，因此注销后重新注册会落到列表末尾，且旧句柄只认自己那份注册。
     */
    AutoCloseable registerObserver(PlaybackObserver observer) {
        for (ObserverRegistration registration : observers) {
            if (registration.matches(observer)) return registration;
        }
        ObserverRegistration registration = new ObserverRegistration(observer);
        observers.add(registration);
        return registration;
    }

    /**
     * 脚本真正开始播放时派发 {@link PlaybackObserver#onPlaybackStarted}（编辑器预览实例也会派发，
     * 由观察者自行按来源过滤）。
     *
     * @param script  已开始播放的脚本；{@code null} 或 id 为空 = 不派发
     * @param started 本次刚启动的实例（取其播放实例 id 与来源）；{@code null} = 空 id、非编辑器驱动
     */
    void reportPlaybackStarted(CinematicScript script, PlaybackInstance started) {
        if (script == null) return;
        String scriptId = script.getId();
        if (scriptId == null || scriptId.isEmpty()) return;
        String instanceId = started != null && started.instanceId() != null ? started.instanceId() : "";
        boolean editorDriven = started != null && started.isEditorDriven();
        for (ObserverRegistration registration : observers) {
            if (registration.closed) continue;
            try {
                registration.observer.onPlaybackStarted(scriptId, instanceId, editorDriven);
            } catch (Throwable t) {
                ErrorLog.logRateLimited(ERROR_CATEGORY, ERROR_KEY, ERROR_INTERVAL_MS,
                        "PlaybackObserver.onPlaybackStarted 回调异常", t);
            }
        }
    }

    /**
     * 暂停/恢复握手（按实例）：立即发一条 + 登记 ACK 超时重发（服务端处理幂等）。{@code paused} = 本实例
     * 暂停中（游戏暂停或规则挂起任一成立即冻结服务端 EVENT 时间线）；载荷带本实例的内容相对位置
     * （{@code clipStart} + {@code offset}），服务端据此把 EVENT 时间线基准对到客户端真实位置，
     * 不再靠墙钟推算暂停时长。
     */
    void sendPausePacket(String scriptId, String instanceId, boolean paused, float clipStart, float offset) {
        String refId = AckTracker.newRefId();
        AckTracker.expect(refId,
                () -> NetworkGuard.sendToServer("C2SScriptPause",
                        () -> NetworkHandler.sendToServer(
                                new C2SScriptPausePacket(scriptId, instanceId, paused, refId, clipStart, offset))));
        NetworkGuard.sendToServer("C2SScriptPause",
                () -> NetworkHandler.sendToServer(
                        new C2SScriptPausePacket(scriptId, instanceId, paused, refId, clipStart, offset)));
    }

    /**
     * seek 握手（按实例）：立即发一条 + 登记 ACK 超时重发（服务端处理幂等）。
     * 载荷 = 目标内容时间（全局秒）；服务端据此重定 EVENT 时间线基准并重置事件游标
     * （前跳不补触发 / 后跳不重复），见 {@code ScriptEventManager#handleSeek}。
     */
    void sendSeekPacket(String scriptId, String instanceId, double targetSeconds) {
        String refId = AckTracker.newRefId();
        AckTracker.expect(refId,
                () -> NetworkGuard.sendToServer("C2SScriptSeek",
                        () -> NetworkHandler.sendScriptSeekToServer(scriptId, instanceId, targetSeconds, refId)));
        NetworkGuard.sendToServer("C2SScriptSeek",
                () -> NetworkHandler.sendScriptSeekToServer(scriptId, instanceId, targetSeconds, refId));
    }

    /** 本帧暂停↔恢复是否发生转换，并记录本帧暂停态（只跟游戏暂停）。 */
    boolean pauseTransition(boolean gamePaused) {
        boolean transition = gamePaused != lastFramePaused;
        if (transition) {
            lastFramePaused = gamePaused;
        }
        return transition;
    }

    /**
     * 结束通知：先按实例派发 {@link PlaybackObserver#onPlaybackFinished}（编辑器预览实例也会派发，
     * 由观察者自行按来源过滤），再按既有口径（仅游戏实例）广播 {@link PlaybackListeners#finished}。
     *
     * <p>跳过投票缓存按 {@code (scriptId, instanceId)} 分片，网络观察者据此只清刚结束的那一份：
     * 同脚本多实例 / 多脚本并存时互不覆盖。
     *
     * @param instance 刚停用的实例；{@code null} 或 scriptId 为 {@code null} = 无实例可通知
     * @param reason   上报的完成原因
     */
    void reportScriptFinished(PlaybackInstance instance, CompletionReason reason) {
        if (instance == null) return;
        String scriptId = instance.scriptId();
        if (scriptId == null) return;
        String instanceId = instance.instanceId() != null ? instance.instanceId() : "";
        boolean editorDriven = instance.isEditorDriven();
        for (ObserverRegistration registration : observers) {
            if (registration.closed) continue;
            try {
                registration.observer.onPlaybackFinished(scriptId, instanceId, reason, editorDriven);
            } catch (Throwable t) {
                ErrorLog.logRateLimited(ERROR_CATEGORY, ERROR_KEY, ERROR_INTERVAL_MS,
                        "PlaybackObserver.onPlaybackFinished 回调异常", t);
            }
        }
        // 对外监听：与网络通知同口径（非编辑器、脚本 id 非空时逐实例一次）。
        if (!editorDriven) {
            PlaybackListeners.finished(scriptId, instanceId, reason);
        }
    }

    /**
     * 一次 {@code registerObserver} 注册的句柄：注销按<b>本次注册对象</b>身份移除（不按观察者匹配），
     * 因此旧句柄不会误删之后重新注册的同一观察者；重复 {@code close()} 无副作用。同一观察者对象在未注销
     * 期间重复注册复用本对象（见 {@link #matches}）。{@code closed} 用 volatile 以兼容外部线程发起的注销。
     */
    private final class ObserverRegistration implements AutoCloseable {

        private final PlaybackObserver observer;
        private volatile boolean closed;

        ObserverRegistration(PlaybackObserver observer) {
            this.observer = observer;
        }

        /** 本次注册是否仍可代表 {@code candidate}（按对象身份，且未注销）。 */
        boolean matches(PlaybackObserver candidate) {
            return !closed && observer == candidate;
        }

        /** 幂等注销本次注册：只移除本对象，之后重新注册的同一观察者不受影响。 */
        @Override
        public void close() {
            if (closed) return;
            closed = true;
            observers.remove(this);
        }
    }
}
