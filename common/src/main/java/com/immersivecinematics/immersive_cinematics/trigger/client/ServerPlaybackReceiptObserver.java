package com.immersivecinematics.immersive_cinematics.trigger.client;

import com.immersivecinematics.immersive_cinematics.api.PlaybackObserver;
import com.immersivecinematics.immersive_cinematics.control.CompletionReason;
import com.immersivecinematics.immersive_cinematics.trigger.network.C2SPlaybackStartedPacket;
import com.immersivecinematics.immersive_cinematics.trigger.network.NetworkGuard;
import com.immersivecinematics.immersive_cinematics.trigger.network.NetworkHandler;

/**
 * 联机播放回执观察者：把播放生命周期事件翻译成服务端账本所需的网络包。
 *
 * 只对游戏播放实例生效：编辑器预览驱动、脚本 id 为空（含 {@code null}）的事件一律忽略，不进服务端账本。
 * 起播发 {@code C2SPlaybackStarted}；结束依次通知结束原因并复位该实例的跳过投票分片。
 *
 * <p>线程：仅客户端主线程（由 {@code PlaybackLedger} 派发）。
 */
public final class ServerPlaybackReceiptObserver implements PlaybackObserver {

    /** 单例（无状态，可在重复初始化时反复注册，身份去重）。 */
    public static final ServerPlaybackReceiptObserver INSTANCE = new ServerPlaybackReceiptObserver();

    private ServerPlaybackReceiptObserver() {}

    @Override
    public void onPlaybackStarted(String scriptId, String instanceId, boolean editorDriven) {
        if (editorDriven || scriptId == null || scriptId.isEmpty()) return;
        NetworkGuard.sendToServer("C2SPlaybackStarted",
                () -> NetworkHandler.sendToServer(new C2SPlaybackStartedPacket(scriptId,
                        instanceId == null ? "" : instanceId, true)));
    }

    @Override
    public void onPlaybackFinished(String scriptId, String instanceId, CompletionReason reason,
                                   boolean editorDriven) {
        if (editorDriven || scriptId == null || scriptId.isEmpty()) return;
        String iid = instanceId == null ? "" : instanceId;
        ClientScriptNotifier.notifyScriptFinished(scriptId, iid, reason);
        ClientScriptReceiver.resetSkipVote(scriptId, iid);
    }
}
