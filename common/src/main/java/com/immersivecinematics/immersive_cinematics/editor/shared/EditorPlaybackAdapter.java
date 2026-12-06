package com.immersivecinematics.immersive_cinematics.editor.shared;

import com.immersivecinematics.immersive_cinematics.api.editor.EditorPlaybackControl;
import com.immersivecinematics.immersive_cinematics.api.editor.EditorPushResult;
import com.immersivecinematics.immersive_cinematics.camera.CameraManager;
import net.minecraft.client.Minecraft;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 编辑器播放控制适配器：把 {@link EditorPlaybackControl} 转发到 {@link CameraManager}
 * 的编辑器播放通道（{@code PreviewChannel}）。
 *
 * <p>行为边界：{@code pushScript} 与 {@code seek}/{@code setCamera} 之后主动请求一帧预览，
 * 保证暂停状态下也立即看到新脚本或新机位；{@code play}/{@code pause}/{@code stop} 只改播放状态，
 * 帧由预览屏的每帧 tick 持续驱动。</p>
 *
 * <p>线程契约：除 {@link #onEndpointDetached(String)} 可从网络线程调用（内部切回主线程）外，
 * 其余方法只在主线程调用。</p>
 */
public final class EditorPlaybackAdapter implements EditorPlaybackControl {

    /** 已接受过的每个文档的最新修订；退出活跃状态后仍保留，用来挡迟到的旧推送。 */
    private final Map<String, Long> latestRevisionByDocument = new HashMap<>();

    /** 当前 WebUI 活跃文档；{@code null} = 没有带身份的活跃文档。 */
    private ActiveDocument activeDocument;

    @Override
    public EditorPushResult pushScript(String json) {
        EditorPushResult result = CameraManager.INSTANCE.pushScript(json);
        if (result.ok()) {
            // 旧协议 / AUI 推送改变了编辑器内容，不再属于任何一个带身份的活跃文档。
            activeDocument = null;
            CameraManager.INSTANCE.leaveEditorClock();
        }
        EditorRuntime.requestPreviewFrame();
        return result;
    }

    /**
     * 装载带文档身份的 WebUI 推送。
     *
     * <p>{@code replace} 可切换文档，{@code update} 只能更新当前文档；切换先失效旧编辑器实例与缓存，
     * 因此后续装载失败也不会让旧文档续播。同文档有效修订直接复用增量替换，保留播放头与播放状态。</p>
     *
     * @param json 脚本 JSON；{@code null} = 缺失或不是字符串
     */
    public EditorPushResult pushDocument(String documentId, long revision, String mode, String json,
                                         String endpointId) {
        if (documentId == null || documentId.isBlank()) {
            return EditorPushResult.failure(List.of(), "invalid documentId");
        }
        if (!"replace".equals(mode) && !"update".equals(mode)) {
            return EditorPushResult.failure(List.of(), "invalid mode");
        }

        ActiveDocument current = activeDocument;
        boolean sameDocument = current != null && current.documentId().equals(documentId);
        if (sameDocument) {
            if (revision < current.revision()) {
                return EditorPushResult.failure(List.of(), "stale revision");
            }
        } else {
            if (current != null && !"replace".equals(mode)) {
                return EditorPushResult.failure(List.of(), "document mismatch");
            }
            Long latest = latestRevisionByDocument.get(documentId);
            if (latest != null && revision < latest) {
                return EditorPushResult.failure(List.of(), "stale revision");
            }
            // 首个带身份推送也要清掉旧协议的未知缓存；不同文档则在此基础上切换。
            invalidateEditorChannel();
        }

        if (json == null) {
            return EditorPushResult.failure(List.of(), "missing script");
        }

        EditorPushResult result;
        try {
            result = CameraManager.INSTANCE.pushScript(json);
        } catch (RuntimeException e) {
            return EditorPushResult.failure(List.of(), "apply failed: " + briefMessage(e));
        }
        EditorRuntime.requestPreviewFrame();

        if (result.ok()) {
            activeDocument = new ActiveDocument(documentId, revision, endpointId == null ? "" : endpointId);
            latestRevisionByDocument.put(documentId, revision);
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

    /**
     * 端点移除：仅在它仍是当前文档所属端点时失效编辑器通道。
     *
     * <p>注销回调可能来自网络线程，游戏状态改动统一切到主线程；执行时再复查端点，
     * 防止旧连接的迟到断开清掉新会话已经接管或新建的文档。</p>
     */
    public void onEndpointDetached(String endpointId) {
        if (endpointId == null || endpointId.isBlank()) return;
        Minecraft.getInstance().execute(() -> {
            ActiveDocument current = activeDocument;
            if (current == null || !endpointId.equals(current.endpointId())) return;
            invalidateEditorChannel();
        });
    }

    /** 编辑器会话关闭：清空文档身份记录。 */
    public void resetDocumentSync() {
        activeDocument = null;
        latestRevisionByDocument.clear();
    }

    private void invalidateEditorChannel() {
        activeDocument = null;
        CameraManager.INSTANCE.discardEditorScript();
    }

    private static String briefMessage(Throwable e) {
        String message = e.getMessage();
        if (message == null || message.isBlank()) return e.getClass().getSimpleName();
        message = message.replace('\n', ' ').replace('\r', ' ').trim();
        return message.length() <= 200 ? message : message.substring(0, 200) + "...";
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

    private record ActiveDocument(String documentId, long revision, String endpointId) {
    }
}
