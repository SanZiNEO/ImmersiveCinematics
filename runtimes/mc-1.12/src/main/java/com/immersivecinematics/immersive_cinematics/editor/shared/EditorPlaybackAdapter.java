package com.immersivecinematics.immersive_cinematics.editor.shared;

import com.immersivecinematics.immersive_cinematics.api.editor.EditorPlaybackControl;
import com.immersivecinematics.immersive_cinematics.api.editor.EditorPushResult;
import com.immersivecinematics.immersive_cinematics.camera.CameraManager;
import net.minecraft.client.Minecraft;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 编辑器播放控制适配器：把 {@link EditorPlaybackControl} 转发到 {@link CameraManager}
 * 的编辑器播放通道（{@code PreviewChannel}）。
 *
 * <p>行为边界：{@code pushScript} 与 {@code seek}/{@code setCamera} 之后主动请求一帧预览，
 * 保证暂停状态下也立即看到新脚本或新机位；{@code play}/{@code pause}/{@code stop} 只改播放状态，
 * 帧由预览屏的每帧 tick 持续驱动。</p>
 *
 * <p>v2 时钟：本类负责文档所有权、修订门控、轮次身份与 epoch，渲染读数 / 范围 / 派生生命周期
 * 由 {@link CameraManager} 的 v2 编辑器时钟拥有。轮次身份只在 {@code editor-v2} 通道使用，
 * 旧协议与 AUI 的 {@link EditorPlaybackControl} 入口不变。</p>
 *
 * <p>线程契约：除 {@link #onEndpointDetached(String)} 可从网络线程调用（内部切回主线程）外，
 * 其余方法只在主线程调用。</p>
 */
public final class EditorPlaybackAdapter implements EditorPlaybackControl {

    /** 已接受过的每个文档的最新修订；退出活跃状态后仍保留，用来挡迟到的旧推送。 */
    private final Map<String, Long> latestRevisionByDocument = new HashMap<>();

    /** 每条连接的 v2 协商结果；端点 id 不复用，detach / 关闭时移除。 */
    private final Map<String, V2Negotiation> v2Negotiation = new HashMap<>();

    /** 当前 WebUI 活跃文档；{@code null} = 没有带身份的活跃文档。 */
    private ActiveDocument activeDocument;

    /** 当前 v2 编辑器时钟轮次；{@code null} = 无有效轮次（ended 保留末帧时仍非 null）。 */
    private V2Round v2Round;

    /**
     * 最近结束 / 停止 / 被替换的 playbackId 与所属文档（单槽，不建历史集合）：阻止旧轮次的
     * epoch 0 时间样本进入同文档复用同一 ID 的新轮次。
     */
    private String retiredPlaybackId;
    private String retiredPlaybackDocumentId;

    @Override
    public EditorPushResult pushScript(String json) {
        EditorPushResult result = CameraManager.INSTANCE.pushScript(json);
        if (result.ok()) {
            // 旧协议 / AUI 推送改变了编辑器内容，不再属于任何一个带身份的活跃文档。
            activeDocument = null;
            v2Round = null;
            CameraManager.INSTANCE.leaveEditorClock();
        }
        EditorRuntime.requestPreviewFrame();
        return result;
    }

    /**
     * 装载带文档身份的 WebUI 推送。
     *
     * <p>{@code replace} 可切换文档，{@code update} 只能更新当前文档。v2 会话换文档时先让宿主
     * 校验 / 解析新内容再失效旧预览：成功清旧轮次，失败保留已接受的 v2 状态。同文档成功更新
     * 只推进修订，保留 v2 轮次、上限与时钟。</p>
     *
     * @param json 脚本 JSON；{@code null} = 缺失或不是字符串
     */
    public EditorPushResult pushDocument(String documentId, long revision, String mode, String json,
                                         String endpointId) {
        if (documentId == null || isBlank(documentId)) {
            return EditorPushResult.failure(Collections.<String>emptyList(), "invalid documentId");
        }
        if (!"replace".equals(mode) && !"update".equals(mode)) {
            return EditorPushResult.failure(Collections.<String>emptyList(), "invalid mode");
        }

        String owner = endpointId == null ? "" : endpointId;
        ActiveDocument current = activeDocument;
        boolean sameDocument = current != null && current.documentId().equals(documentId);
        V2Round round = v2Round;
        boolean v2Session = round != null || v2Negotiation.get(owner) == V2Negotiation.V2;

        // 有 v2 轮次时只允许所属端点改文档，其他连接不能替换轮次内容。
        if (round != null && !Objects.equals(round.endpointId, owner)) {
            return EditorPushResult.failure(Collections.<String>emptyList(), "not document owner");
        }

        if (sameDocument) {
            if (revision < current.revision()) {
                return EditorPushResult.failure(Collections.<String>emptyList(), "stale revision");
            }
        } else {
            if (current != null && !"replace".equals(mode)) {
                return EditorPushResult.failure(Collections.<String>emptyList(), "document mismatch");
            }
            Long latest = latestRevisionByDocument.get(documentId);
            if (latest != null && revision < latest) {
                return EditorPushResult.failure(Collections.<String>emptyList(), "stale revision");
            }
        }

        if (json == null) {
            return EditorPushResult.failure(Collections.<String>emptyList(), "missing script");
        }

        if (v2Session && !sameDocument) {
            // 不同文档：宿主先校验 / 解析，成功才失效旧预览并缓存；失败不动已接受状态。
            EditorPushResult result;
            try {
                result = CameraManager.INSTANCE.replaceEditorScript(json);
            } catch (RuntimeException e) {
                return EditorPushResult.failure(Collections.<String>emptyList(),
                        "apply failed: " + briefMessage(e));
            }
            EditorRuntime.requestPreviewFrame();
            if (result.ok()) {
                activeDocument = new ActiveDocument(documentId, revision, owner);
                latestRevisionByDocument.put(documentId, revision);
                // 换文档成功即结束旧轮次；新文档随后静态定位 / 开播。
                v2Round = null;
            }
            return result;
        }

        if (!sameDocument && !v2Session) {
            // 旧协议换文档保持原有语义：装载前先失效旧预览。
            invalidateEditorChannel();
        }

        EditorPushResult result;
        try {
            result = CameraManager.INSTANCE.pushScript(json);
        } catch (RuntimeException e) {
            return EditorPushResult.failure(Collections.<String>emptyList(),
                    "apply failed: " + briefMessage(e));
        }
        EditorRuntime.requestPreviewFrame();

        if (result.ok()) {
            activeDocument = new ActiveDocument(documentId, revision, owner);
            latestRevisionByDocument.put(documentId, revision);
            if (round != null) {
                // 同文档 / 同所有者成功更新：保留轮次、上限与时钟，只推进活动修订。
                round.revision = revision;
            }
        } else if (!sameDocument) {
            // 切换已在装载前失效旧文档；装载失败保持“无活跃文档”，不能让旧内容续播。
            activeDocument = null;
        }
        return result;
    }

    /** 播放动作身份门控：{@code null} = 与当前活跃文档一致；否则为拒绝短句。 */
    public String actionRejectReason(String documentId, long revision) {
        ActiveDocument current = activeDocument;
        if (current == null) {
            return "document not active";
        }
        if (!current.documentId().equals(documentId)) {
            return "document mismatch";
        }
        if (revision < current.revision()) {
            return "stale revision";
        }
        if (revision > current.revision()) {
            return "revision mismatch";
        }
        return null;
    }

    /**
     * 当前活跃文档与端点是否匹配。
     *
     * <p>只用于高频时钟跟随和终止的所有权隔离。这里不比较 revision、不修改文档身份，
     * 同一文档热更新的 ACK 往返期间仍保持控制权；普通操作继续走
     * {@link #actionRejectReason(String, long)} 的完整身份 / revision 校验。</p>
     */
    public boolean ownsActiveDocument(String documentId, String endpointId) {
        ActiveDocument current = activeDocument;
        return current != null
                && Objects.equals(current.documentId(), documentId)
                && Objects.equals(current.endpointId(), endpointId);
    }

    // ========== v2 编辑器时钟：hello 协商与轮次门控 ==========

    /**
     * 记录一条连接的 hello 能力请求。
     *
     * @param v2Requested {@code null} = hello 未带请求能力字段（之后由 v2 marker 选择）；
     *                    {@code true} = 明确请求 {@code editor.clock.v2}；
     *                    {@code false} = 明确只请求旧时钟（v2 marker 不再生效）
     */
    public void noteHello(String endpointId, Boolean v2Requested) {
        if (endpointId == null || isBlank(endpointId)) return;
        v2Negotiation.put(endpointId,
                v2Requested == null ? V2Negotiation.PENDING
                        : (v2Requested ? V2Negotiation.V2 : V2Negotiation.BLOCKED));
    }

    /**
     * 一条带 {@code clock:"editor-v2"} 的消息是否可以把该连接选入 v2。
     * hello 未带请求能力字段时由 marker 选择；明确拒绝过 v2 的连接保持旧路径。
     */
    public boolean acceptV2Marker(String endpointId) {
        if (endpointId == null || isBlank(endpointId)) return false;
        V2Negotiation state = v2Negotiation.get(endpointId);
        if (state == V2Negotiation.BLOCKED) return false;
        v2Negotiation.put(endpointId, V2Negotiation.V2);
        return true;
    }

    /** 是否存在有效 v2 轮次（含保留末帧的 ended）；停止 / 静态定位 / 预览失效清除。 */
    public boolean hasEditorClockV2Round() {
        reconcileV2Round();
        return v2Round != null;
    }

    /** 当前 v2 轮次快照；无轮次时为 {@code null}。 */
    public V2Snapshot v2RoundSnapshot() {
        reconcileV2Round();
        V2Round round = v2Round;
        return round == null ? null : snapshot(round);
    }

    /**
     * 无活动轮次、但当前文档所属端点已协商 v2 时的 idle 状态快照。
     * playbackId / epoch 明确为 {@code null}；其他端点仍走旧格式状态。
     */
    public V2Snapshot v2IdleSnapshot() {
        reconcileV2Round();
        if (v2Round != null) return null;
        ActiveDocument doc = activeDocument;
        if (doc == null) return null;
        if (v2Negotiation.get(doc.endpointId()) != V2Negotiation.V2) return null;
        return new V2Snapshot(doc.documentId(), doc.revision(), null, null, V2State.IDLE,
                CameraManager.INSTANCE.getPreviewTimeSeconds(), null, doc.endpointId());
    }

    /**
     * 开新轮次：文档所有权与修订必须精确匹配当前成功接受的活跃文档。
     * 失败不改动已有轮次（ended 的保留末帧也不被提前清掉）。
     */
    public V2Result startV2Round(String endpointId, String documentId, long revision, String playbackId,
                                 double start, Double end, Consumer<V2Ended> onEnded) {
        reconcileV2Round();
        String reason = v2StartRejectReason(endpointId, documentId, revision, playbackId);
        if (reason != null) return V2Result.failure(reason);
        if (playbackId == null || isBlank(playbackId)) return V2Result.failure("invalid playbackId");
        if (!Double.isFinite(start) || start < 0) return V2Result.failure("invalid start");
        if (end != null && (!Double.isFinite(end) || end <= start)) {
            return V2Result.failure("invalid end");
        }

        V2Round round = new V2Round(playbackId, documentId, revision, endpointId, end);
        V2Round previous = v2Round;
        // 先替换本地轮次，让同步触发的自然结束也能读到当前轮次；启动失败再恢复旧值。
        v2Round = round;
        boolean started;
        try {
            started = CameraManager.INSTANCE.startEditorClockV2(start, end,
                    () -> notifyV2Ended(round, onEnded));
        } catch (RuntimeException e) {
            v2Round = previous;
            return V2Result.failure("start failed: " + briefMessage(e));
        }
        if (!started) {
            v2Round = previous;
            return V2Result.failure("playback not started");
        }
        // 被替换的 ended 轮次 ID 退出使用；之后复用同一 ID 会被拒绝。
        if (previous != null) {
            retiredPlaybackId = previous.playbackId;
            retiredPlaybackDocumentId = previous.documentId;
        }
        if (round.state != V2State.ENDED) {
            round.state = V2State.PLAYING;
            round.time = start;
        }
        EditorRuntime.requestPreviewFrame();
        return V2Result.success(snapshot(round));
    }

    /** 续播：保留本轮上限与实际暂停位置，不重新定位；成功后 epoch 前进。 */
    public V2Result resumeV2Round(String endpointId, String documentId, long revision,
                                  String playbackId, long epoch) {
        String reason = v2RoundRejectReason(endpointId, documentId, revision, playbackId, epoch);
        if (reason != null) return V2Result.failure(reason);
        V2Round round = v2Round;
        if (round.state != V2State.PAUSED) {
            return V2Result.failure(round.state == V2State.ENDED ? "round ended" : "not paused");
        }
        if (!CameraManager.INSTANCE.resumeEditorClockV2()) {
            return V2Result.failure("resume failed");
        }
        round.epoch++;
        round.state = V2State.PLAYING;
        round.time = CameraManager.INSTANCE.getPreviewTimeSeconds();
        return V2Result.success(snapshot(round));
    }

    /**
     * 暂停：冻结实际播放头，不 seek、不重置派生状态。已经处于暂停且 epoch 匹配时
     * 幂等成功并推进 epoch，避免重复命令重建轮次。
     */
    public V2Result pauseV2Round(String endpointId, String documentId, long revision,
                                 String playbackId, long epoch) {
        String reason = v2RoundRejectReason(endpointId, documentId, revision, playbackId, epoch);
        if (reason != null) return V2Result.failure(reason);
        V2Round round = v2Round;
        if (round.state == V2State.ENDED) return V2Result.failure("round ended");
        if (round.state == V2State.PAUSED) {
            round.epoch++;
            round.time = CameraManager.INSTANCE.getPreviewTimeSeconds();
            return V2Result.success(snapshot(round));
        }
        if (round.state != V2State.PLAYING) return V2Result.failure("not playing");
        if (!CameraManager.INSTANCE.pauseEditorClockV2()) {
            return V2Result.failure("pause failed");
        }
        round.epoch++;
        round.state = V2State.PAUSED;
        round.time = CameraManager.INSTANCE.getPreviewTimeSeconds();
        return V2Result.success(snapshot(round));
    }

    /** 轮次内显式定位：保持暂停；负的有限输入交给宿主钳到下界，ACK 读实际时间。 */
    public V2Result seekV2Round(String endpointId, String documentId, long revision,
                                String playbackId, long epoch, double time) {
        if (!Double.isFinite(time)) return V2Result.failure("invalid time");
        String reason = v2RoundRejectReason(endpointId, documentId, revision, playbackId, epoch);
        if (reason != null) return V2Result.failure(reason);
        V2Round round = v2Round;
        // 自然结束 / 停止后的轮次不再复活：结束后只能无 ID 静态定位，下一次播放必须 start 新轮。
        if (round.state == V2State.ENDED) {
            return V2Result.failure("round ended");
        }
        // 负的有限输入钳在下界；上界由宿主按本轮 end 钳位。
        if (!CameraManager.INSTANCE.seekEditorClockV2(Math.max(0.0, time), true)) {
            return V2Result.failure("seek failed");
        }
        // 活动轮次定位回到轮次内即重新进入暂停态（end 保留末帧时亦可）。
        round.epoch++;
        round.state = V2State.PAUSED;
        round.time = CameraManager.INSTANCE.getPreviewTimeSeconds();
        return V2Result.success(snapshot(round));
    }

    /**
     * 初始静态定位（playbackId / epoch 明确为 null）：没有活动轮次，不清除 ended 后再开轮。
     * 只接受当前文档所属端点，且不打断正在进行的轮次。
     */
    public V2Result seekV2Static(String endpointId, String documentId, long revision, double time) {
        if (!Double.isFinite(time)) return V2Result.failure("invalid time");
        String reason = activeDocumentRejectReason(endpointId, documentId, revision);
        if (reason != null) return V2Result.failure(reason);
        reconcileV2Round();
        V2Round round = v2Round;
        if (round != null && round.state != V2State.ENDED) {
            return V2Result.failure("round active");
        }
        boolean positioned = CameraManager.INSTANCE.seekEditorClockV2(Math.max(0.0, time), false);
        // 静态定位先清活动轮次；即使宿主没能建出实例，也不再保留旧轮次身份。
        if (round != null) {
            retiredPlaybackId = round.playbackId;
            retiredPlaybackDocumentId = round.documentId;
        }
        v2Round = null;
        if (!positioned) {
            return V2Result.failure("seek failed");
        }
        return V2Result.success(new V2Snapshot(documentId, revision, null, null, V2State.IDLE,
                CameraManager.INSTANCE.getPreviewTimeSeconds(), null, endpointId));
    }

    /** 停止：结束轮次并归零；ACK 仍使用被停止轮次的 playbackId / epoch，再清活跃轮次。 */
    public V2Result stopV2Round(String endpointId, String documentId, long revision,
                                String playbackId, long epoch) {
        String reason = v2RoundRejectReason(endpointId, documentId, revision, playbackId, epoch);
        if (reason != null) return V2Result.failure(reason);
        V2Round round = v2Round;
        if (!CameraManager.INSTANCE.stopEditorClockV2()) {
            return V2Result.failure("stop failed");
        }
        V2Snapshot stopped = new V2Snapshot(round.documentId, round.revision, round.playbackId,
                round.epoch, V2State.IDLE, 0.0, round.end, round.endpointId);
        retiredPlaybackId = round.playbackId;
        retiredPlaybackDocumentId = round.documentId;
        v2Round = null;
        return V2Result.success(stopped);
    }

    /** v2 时间样本：仅当前播放中的轮次接受；旧样本 / 暂停状态样本静默丢弃。 */
    public boolean syncV2Time(String endpointId, String documentId, long revision,
                              String playbackId, long epoch, double time) {
        if (!Double.isFinite(time) || time < 0) return false;
        reconcileV2Round();
        V2Round round = v2Round;
        if (round == null || round.state != V2State.PLAYING) return false;
        if (v2RoundRejectReason(endpointId, documentId, revision, playbackId, epoch) != null) {
            return false;
        }
        CameraManager.INSTANCE.syncEditorClockV2(time);
        return true;
    }

    private String v2StartRejectReason(String endpointId, String documentId, long revision,
                                       String playbackId) {
        String reason = activeDocumentRejectReason(endpointId, documentId, revision);
        if (reason != null) return reason;
        V2Round current = v2Round;
        if (current != null) {
            if (!Objects.equals(current.endpointId, endpointId)) return "not round owner";
            if (current.state != V2State.ENDED) return "round active";
            // ended 轮次保留时禁止复用其 ID：旧 epoch 0 样本不能进入新轮。
            if (current.playbackId.equals(playbackId)) return "playbackId reused";
        }
        if (retiredPlaybackId != null && retiredPlaybackId.equals(playbackId)
                && Objects.equals(retiredPlaybackDocumentId, documentId)) {
            return "playbackId reused";
        }
        return null;
    }

    /** 活动文档 + 所有者 + 精确修订；失败短句不暴露其他端点的轮次状态。 */
    private String activeDocumentRejectReason(String endpointId, String documentId, long revision) {
        ActiveDocument current = activeDocument;
        if (current == null) return "document not active";
        if (!Objects.equals(current.endpointId(), endpointId)) return "not document owner";
        if (!current.documentId().equals(documentId)) return "document mismatch";
        if (revision < current.revision()) return "stale revision";
        if (revision > current.revision()) return "revision mismatch";
        return null;
    }

    private String v2RoundRejectReason(String endpointId, String documentId, long revision,
                                       String playbackId, long epoch) {
        String reason = activeDocumentRejectReason(endpointId, documentId, revision);
        if (reason != null) return reason;
        reconcileV2Round();
        V2Round round = v2Round;
        if (round == null) return "no active round";
        if (!Objects.equals(round.endpointId, endpointId)) return "not round owner";
        if (!round.playbackId.equals(playbackId)) return "playback mismatch";
        if (epoch < round.epoch) return "stale epoch";
        if (epoch > round.epoch) return "epoch mismatch";
        return null;
    }

    /**
     * 摄像机层的 v2 轮次已被其他路径结束 / 失效时，解除本适配器的过期绑定：
     * 否则遗留的 {@code v2Round} 会挡住新 start，并向 owner 推送已不存在的轮次状态。
     * 这里只释放绑定，不回收 playbackId——宿主侧意外失效后允许原 ID 重试。
     */
    private void reconcileV2Round() {
        if (v2Round != null && !CameraManager.INSTANCE.hasEditorClockV2Round()) {
            v2Round = null;
        }
    }

    /**
     * 自然结束：只认当前轮次与仍在所属端点、仍为活跃文档的那一份；从活跃文档重新读取最新修订。
     * 端点存活与 wire 发送由 WebEditorApi 的监听器复核。
     */
    private void notifyV2Ended(V2Round round, Consumer<V2Ended> onEnded) {
        if (v2Round != round) return;
        ActiveDocument doc = activeDocument;
        if (doc == null
                || !doc.documentId().equals(round.documentId)
                || !Objects.equals(doc.endpointId(), round.endpointId)) {
            return;
        }
        round.revision = doc.revision();
        round.state = V2State.ENDED;
        round.time = CameraManager.INSTANCE.getPreviewTimeSeconds();
        if (onEnded != null) {
            onEnded.accept(new V2Ended(round.endpointId, round.documentId, round.revision,
                    round.playbackId, round.epoch, round.time));
        }
    }

    private static V2Snapshot snapshot(V2Round round) {
        return new V2Snapshot(round.documentId, round.revision, round.playbackId, round.epoch,
                round.state, round.time, round.end, round.endpointId);
    }

    /**
     * 端点移除：仅在它仍是当前文档 / 当前轮次所属端点时失效编辑器通道，并清掉该连接的协商记录。
     *
     * <p>注销回调可能来自网络线程，游戏状态改动统一切到主线程；执行时再复查端点，
     * 防止旧连接的迟到断开清掉新会话已经接管或新建的文档。</p>
     */
    public void onEndpointDetached(String endpointId) {
        if (endpointId == null || isBlank(endpointId)) return;
        Minecraft.getMinecraft().addScheduledTask(() -> {
            v2Negotiation.remove(endpointId);
            V2Round round = v2Round;
            ActiveDocument current = activeDocument;
            boolean roundOwner = round != null && endpointId.equals(round.endpointId);
            boolean documentOwner = current != null && endpointId.equals(current.endpointId());
            if (!roundOwner && !documentOwner) return;
            invalidateEditorChannel();
        });
    }

    /** 编辑器会话关闭：清空文档 / 轮次 / 协商身份记录。 */
    public void resetDocumentSync() {
        activeDocument = null;
        v2Round = null;
        retiredPlaybackId = null;
        retiredPlaybackDocumentId = null;
        latestRevisionByDocument.clear();
        v2Negotiation.clear();
    }

    private void invalidateEditorChannel() {
        activeDocument = null;
        v2Round = null;
        CameraManager.INSTANCE.discardEditorScript();
    }

    private static String briefMessage(Throwable e) {
        String message = e.getMessage();
        if (message == null || isBlank(message)) return e.getClass().getSimpleName();
        message = message.replace('\n', ' ').replace('\r', ' ').trim();
        return message.length() <= 200 ? message : message.substring(0, 200) + "...";
    }

    /** Java 8 没有 String#isBlank：对 null / 空白串统一判定为空。 */
    private static boolean isBlank(String text) {
        if (text == null) return true;
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isWhitespace(text.charAt(i))) return false;
        }
        return true;
    }

    @Override
    public void seek(double seconds) {
        CameraManager.INSTANCE.pause();
        CameraManager.INSTANCE.setTime(seconds);
        EditorRuntime.requestPreviewFrame();
    }

    @Override
    public void play() {
        CameraManager.INSTANCE.resume();
    }

    /** 从 WebUI 编辑器权威时钟启动 / 恢复播放。 */
    public boolean playFromEditorClock(double start) {
        boolean started = CameraManager.INSTANCE.playFromEditorClock(start);
        if (started) {
            EditorRuntime.requestPreviewFrame();
        }
        return started;
    }

    /** 跟随 WebUI 编辑器权威时钟；高频调用不请求额外预览帧。 */
    public void syncEditorTime(double seconds) {
        CameraManager.INSTANCE.syncEditorTime(seconds);
    }

    /** 在 WebUI 指定时间暂停；成功定位到有效实例后才渲染一次终点画面。 */
    public boolean pauseAtEditorTime(double seconds) {
        boolean paused = CameraManager.INSTANCE.pauseAtEditorTime(seconds);
        if (paused) {
            EditorRuntime.requestPreviewFrame();
        }
        return paused;
    }

    @Override
    public void pause() {
        CameraManager.INSTANCE.pause();
    }

    @Override
    public void stop() {
        CameraManager.INSTANCE.stop();
    }

    @Override
    public void setCamera(float yaw, float pitch, float roll, float fov, float zoom) {
        CameraManager.INSTANCE.setCameraDirect(yaw, pitch, roll, fov, zoom);
        EditorRuntime.requestPreviewFrame();
    }

    @Override
    public double timeSeconds() {
        return CameraManager.INSTANCE.getPreviewTimeSeconds();
    }

    @Override
    public boolean isPlaying() {
        return CameraManager.INSTANCE.isEditorPlaying();
    }

    /** v2 轮次生命周期状态；{@link #wire()} 是 editor.ack / playback.state 的短名。 */
    public enum V2State {
        IDLE("idle"),
        PLAYING("playing"),
        PAUSED("paused"),
        ENDED("ended");

        private final String wire;

        V2State(String wire) {
            this.wire = wire;
        }

        public String wire() {
            return wire;
        }
    }

    /** v2 轮次快照；静态定位没有 playbackId / epoch。 */
    public static final class V2Snapshot {
        private final String documentId;
        private final long revision;
        private final String playbackId;
        private final Long epoch;
        private final V2State state;
        private final double time;
        private final Double end;
        private final String endpointId;

        public V2Snapshot(String documentId, long revision, String playbackId, Long epoch,
                          V2State state, double time, Double end, String endpointId) {
            this.documentId = documentId;
            this.revision = revision;
            this.playbackId = playbackId;
            this.epoch = epoch;
            this.state = state;
            this.time = time;
            this.end = end;
            this.endpointId = endpointId;
        }

        public String documentId() {
            return documentId;
        }

        public long revision() {
            return revision;
        }

        public String playbackId() {
            return playbackId;
        }

        public Long epoch() {
            return epoch;
        }

        public V2State state() {
            return state;
        }

        public double time() {
            return time;
        }

        public Double end() {
            return end;
        }

        public String endpointId() {
            return endpointId;
        }
    }

    /** 自然结束事件：携带结束时已复核的文档身份、轮次身份与精确协议时间。 */
    public static final class V2Ended {
        private final String endpointId;
        private final String documentId;
        private final long revision;
        private final String playbackId;
        private final long epoch;
        private final double time;

        public V2Ended(String endpointId, String documentId, long revision, String playbackId,
                       long epoch, double time) {
            this.endpointId = endpointId;
            this.documentId = documentId;
            this.revision = revision;
            this.playbackId = playbackId;
            this.epoch = epoch;
            this.time = time;
        }

        public String endpointId() {
            return endpointId;
        }

        public String documentId() {
            return documentId;
        }

        public long revision() {
            return revision;
        }

        public String playbackId() {
            return playbackId;
        }

        public long epoch() {
            return epoch;
        }

        public double time() {
            return time;
        }
    }

    /** v2 命令结果；失败只带短句，不带其他端点的活动状态。 */
    public static final class V2Result {
        private final boolean ok;
        private final String reason;
        private final V2Snapshot snapshot;

        public V2Result(boolean ok, String reason, V2Snapshot snapshot) {
            this.ok = ok;
            this.reason = reason;
            this.snapshot = snapshot;
        }

        public boolean ok() {
            return ok;
        }

        public String reason() {
            return reason;
        }

        public V2Snapshot snapshot() {
            return snapshot;
        }

        public static V2Result failure(String reason) {
            return new V2Result(false, reason, null);
        }

        public static V2Result success(V2Snapshot snapshot) {
            return new V2Result(true, null, snapshot);
        }
    }

    private enum V2Negotiation {
        /** hello 未带请求能力字段：之后的 v2 marker 可以选择 v2。 */
        PENDING,
        /** 已协商 v2。 */
        V2,
        /** 明确只请求旧时钟：v2 marker 不生效。 */
        BLOCKED
    }

    private static final class ActiveDocument {
        private final String documentId;
        private final long revision;
        private final String endpointId;

        private ActiveDocument(String documentId, long revision, String endpointId) {
            this.documentId = documentId;
            this.revision = revision;
            this.endpointId = endpointId;
        }

        private String documentId() {
            return documentId;
        }

        private long revision() {
            return revision;
        }

        private String endpointId() {
            return endpointId;
        }
    }

    private static final class V2Round {
        private final String playbackId;
        private final String documentId;
        private final String endpointId;
        private final Double end;
        private long revision;
        private long epoch;
        private V2State state = V2State.IDLE;
        private double time;

        private V2Round(String playbackId, String documentId, long revision, String endpointId,
                        Double end) {
            this.playbackId = playbackId;
            this.documentId = documentId;
            this.revision = revision;
            this.endpointId = endpointId;
            this.end = end;
        }
    }
}
