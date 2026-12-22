package com.immersivecinematics.immersive_cinematics.editor;

import com.immersivecinematics.immersive_cinematics.Config;
import com.immersivecinematics.immersive_cinematics.api.editor.EditorFlightControl;
import com.immersivecinematics.immersive_cinematics.api.editor.EditorFrameSource;
import com.immersivecinematics.immersive_cinematics.api.editor.EditorHostApi;
import com.immersivecinematics.immersive_cinematics.api.editor.EditorMode;
import com.immersivecinematics.immersive_cinematics.api.editor.EditorPlaybackControl;
import com.immersivecinematics.immersive_cinematics.api.editor.EditorPush;
import com.immersivecinematics.immersive_cinematics.api.editor.EditorSessionApi;
import com.immersivecinematics.immersive_cinematics.camera.CameraManager;
import com.immersivecinematics.immersive_cinematics.editor.shared.EditorEntry;
import com.immersivecinematics.immersive_cinematics.editor.shared.EditorFlightAdapter;
import com.immersivecinematics.immersive_cinematics.editor.shared.EditorPlaybackAdapter;
import com.immersivecinematics.immersive_cinematics.editor.shared.EditorRuntime;
import com.immersivecinematics.immersive_cinematics.editor.webui.PreviewStreamer;
import com.immersivecinematics.immersive_cinematics.editor.webui.WebEditorServer;
import com.immersivecinematics.immersive_cinematics.editor.webui.WebSocketEditorPush;
import com.immersivecinematics.immersive_cinematics.media.capture.CaptureHub;
import com.immersivecinematics.immersive_cinematics.media.video.Ffmpeg;
import com.immersivecinematics.immersive_cinematics.script.schema.SchemaExporter;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import java.util.TreeSet;

/**
 * 编辑器宿主门面实现：总开关判定、形态、会话登记、推送、播放与飞控的统一入口。
 *
 * <p>生命周期：{@link #openDefault()} 是打开键（默认 F6）的唯一落点，委托
 * {@link EditorEntry} 选择活动载体；{@link #open(EditorMode)} 是 WEBUI 的实际启动点，
 * 负责本地服务启动与画面捕获注册；{@link #close()} 是 WEBUI 的清理点，由预览屏关闭路径与
 * {@link #onWorldExit()} 调用。世界退出先经 {@link EditorEntry#close()} 关闭当前载体
 * （含附属模组的 INGAME），再执行本类清理。{@link #close()} 幂等：重复调用只做空转。</p>
 *
 * <p>开关：{@link #isEnabled()} 是唯一判定点，读 {@code Config.editorEnabled}；
 * 其他门控点一律调用本方法，不另读配置项。</p>
 */
public final class EditorManager implements EditorHostApi {

    /** 进程内单例：编辑器是客户端全局能力，端口与服务也只能有一份。 */
    public static final EditorManager INSTANCE = new EditorManager();

    private final EditorSessionRegistry sessionRegistry = new EditorSessionRegistry();
    private final EditorPush push = new WebSocketEditorPush(sessionRegistry);
    private final EditorPlaybackAdapter playback = new EditorPlaybackAdapter();
    private final EditorFlightAdapter flight = new EditorFlightAdapter(push);

    /** WEBUI 会话是否仍在运行：本地服务、捕获与会话表已启动且尚未关闭。 */
    private volatile boolean webUiSessionActive;

    /** schema 哈希缓存（首次计算后固定；计算失败缓存空串）。 */
    private volatile String schemaHash;

    private EditorManager() {
        EditorRuntime.install(this, PreviewStreamer.INSTANCE::requestFrame);
        sessionRegistry.setHooks(
                endpoint -> {
                    if (WebSocketEditorPush.isWebSocketEndpoint(endpoint)) {
                        PreviewStreamer.INSTANCE.onEndpointAttached(endpoint);
                    }
                },
                endpoint -> {
                    if (WebSocketEditorPush.isWebSocketEndpoint(endpoint)) {
                        PreviewStreamer.INSTANCE.onEndpointDetached(endpoint);
                    }
                    flight.revokeOwner(endpoint.endpointId());
                    playback.onEndpointDetached(endpoint.endpointId());
                });
    }

    /**
     * 打开指定形态的编辑器：开关关闭或形态不支持时返回 {@code false}。
     *
     * <p>只负责 WEBUI 的实际启动（服务 + 捕获注册）；INGAME 由 {@link EditorEntry} 调度，
     * 不经过本方法。INGAME 已打开时拒绝启动 WEBUI，避免显式入口绕过载体互斥、在同一个
     * 客户端里同时挂起两条编辑器通路。</p>
     *
     * <p>服务已在运行时 {@link WebEditorServer#start()} 直接返回 {@code true}，捕获注册幂等。</p>
     */
    public synchronized boolean open(EditorMode mode) {
        if (!isEnabled() || mode != EditorMode.WEBUI) return false;
        if (EditorEntry.isInGameOpen()) return false;
        if (!WebEditorServer.INSTANCE.start()) return false;
        CaptureHub.INSTANCE.register(PreviewStreamer.INSTANCE);
        webUiSessionActive = true;
        return true;
    }

    /**
     * 打开键（默认 F6）的统一入口：委托 {@link EditorEntry} 打开当前活动载体。
     *
     * <p>已打开同一载体时短路返回；实际“再次按下关闭”由已打开界面的按键处理完成
     * （WebUI 预览屏的 F6/ESC 路径保持不变）。</p>
     */
    public boolean openDefault() {
        return EditorEntry.open(this);
    }

    /**
     * 关闭 WEBUI：撤销飞控 → 按门控退出编辑器播放 → 停服务 → 关预览流 → 清端点表。
     *
     * <p>只处理主模组自己的 WEBUI 资源，不关闭附属模组的 INGAME 载体；载体统一关闭由
     * {@link EditorEntry#close()} 负责，世界退出走 {@link #onWorldExit()}。幂等；
     * {@code CameraManager.exitPreview()} 只在编辑器播放激活时调用，避免误停游戏侧脚本实例。</p>
     */
    public synchronized void close() {
        if (flight.isActive()) flight.revokeOwner(flight.ownerEndpointId());
        if (CameraManager.INSTANCE.isEditorPlayback()) CameraManager.INSTANCE.exitPreview();
        WebEditorServer.INSTANCE.stop();
        PreviewStreamer.INSTANCE.close();
        sessionRegistry.clear();
        playback.resetDocumentSync();
        webUiSessionActive = false;
    }

    /** 世界退出统一清理入口：先关闭当前载体（含 INGAME），再执行 WEBUI 清理。 */
    public void onWorldExit() {
        EditorEntry.close();
        close();
    }

    @Override
    public boolean isEnabled() {
        return Config.editorEnabled;
    }

    /** WEBUI 服务/捕获是否仍处于启动会话中；用于回收预览屏被其它 Screen 直接替换后遗留的资源。 */
    public boolean isWebUiSessionActive() {
        return webUiSessionActive;
    }

    @Override
    public Set<EditorMode> modes() {
        if (!isEnabled()) return Collections.emptySet();
        if (EditorEntry.isInGameAvailable()) {
            return Collections.unmodifiableSet(EnumSet.of(EditorMode.WEBUI, EditorMode.INGAME));
        }
        return Collections.singleton(EditorMode.WEBUI);
    }

    @Override
    public EditorSessionApi sessions() {
        return sessionRegistry;
    }

    @Override
    public EditorPush push() {
        return push;
    }

    @Override
    public EditorFrameSource frames() {
        return CaptureHub.editorFrames();
    }

    @Override
    public EditorPlaybackControl playback() {
        return playback;
    }

    @Override
    public EditorFlightControl flight() {
        return flight;
    }

    @Override
    public String schemaHash() {
        String cached = schemaHash;
        if (cached == null) {
            cached = computeSchemaHash();
            schemaHash = cached;
        }
        return cached;
    }

    @Override
    public Set<String> capabilities() {
        Set<String> caps = new TreeSet<>();
        caps.add("preview.rgba");
        if (Ffmpeg.encoderAvailable()) caps.add("preview.h264");
        caps.add("resource.all");
        caps.add("script.graph");
        caps.add("flight");
        return Collections.unmodifiableSet(caps);
    }

    /** 导出全部 schema 并求 SHA-256 小写 hex；任何异常返回空串。 */
    private static String computeSchemaHash() {
        try {
            String json = SchemaExporter.exportAll().toString();
            return toHex(MessageDigest.getInstance("SHA-256")
                    .digest(json.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return "";
        }
    }

    /** 字节数组转小写十六进制串（等价于 Java 17 的 HexFormat.of().formatHex）。 */
    private static String toHex(byte[] bytes) {
        char[] digits = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 0xFF;
            out[i * 2] = digits[value >>> 4];
            out[i * 2 + 1] = digits[value & 0x0F];
        }
        return new String(out);
    }
}
