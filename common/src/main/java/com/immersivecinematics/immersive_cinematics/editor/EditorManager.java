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
import com.immersivecinematics.immersive_cinematics.editor.shared.EditorFlightAdapter;
import com.immersivecinematics.immersive_cinematics.editor.shared.EditorPlaybackAdapter;
import com.immersivecinematics.immersive_cinematics.editor.shared.EditorRuntime;
import com.immersivecinematics.immersive_cinematics.editor.webui.PreviewStreamer;
import com.immersivecinematics.immersive_cinematics.editor.webui.WebEditorServer;
import com.immersivecinematics.immersive_cinematics.editor.webui.WebPreviewScreen;
import com.immersivecinematics.immersive_cinematics.editor.webui.WebSocketEditorPush;
import com.immersivecinematics.immersive_cinematics.media.capture.CaptureHub;
import com.immersivecinematics.immersive_cinematics.media.video.Ffmpeg;
import com.immersivecinematics.immersive_cinematics.script.schema.SchemaExporter;
import net.minecraft.client.Minecraft;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.HexFormat;
import java.util.Set;
import java.util.TreeSet;

/**
 * 编辑器宿主门面实现：总开关判定、形态、会话登记、推送、播放与飞控的统一入口。
 *
 * <p>生命周期：{@link #openDefault()} 是打开键（默认 F6）的唯一落点；{@link #open(EditorMode)}
 * 负责本地服务启动与画面捕获注册；{@link #close()} 是关闭的唯一清理点，{@link #onWorldExit()}
 * 在世界退出时复用它。{@link #close()} 幂等：重复调用只做空转。</p>
 *
 * <p>开关：{@link #isEnabled()} 是唯一判定点，读 {@code Config.editorEnabled}；
 * 其他门控点一律调用本方法，不另读配置项。</p>
 */
public final class EditorManager implements EditorHostApi {

    /** 进程内单例：编辑器是客户端全局能力，端口与服务也只能有一份。 */
    public static final EditorManager INSTANCE = new EditorManager();

    private final EditorSessionRegistry sessionRegistry = new EditorSessionRegistry();
    private final EditorPush push = new WebSocketEditorPush();
    private final EditorPlaybackAdapter playback = new EditorPlaybackAdapter();
    private final EditorFlightAdapter flight = new EditorFlightAdapter(push);

    /** 当前打开的编辑器形态；{@code null} = 未打开。 */
    private volatile EditorMode currentMode;

    /** schema 哈希缓存（首次计算后固定；计算失败缓存空串）。 */
    private volatile String schemaHash;

    private EditorManager() {
        EditorRuntime.install(this, PreviewStreamer.INSTANCE::requestFrame);
        sessionRegistry.setHooks(
                PreviewStreamer.INSTANCE::onEndpointAttached,
                endpoint -> {
                    PreviewStreamer.INSTANCE.onEndpointDetached(endpoint);
                    flight.revokeOwner(endpoint.endpointId());
                });
    }

    /**
     * 打开指定形态的编辑器：开关关闭或形态不支持时返回 {@code false}。
     *
     * <p>服务已在运行时 {@link WebEditorServer#start()} 直接返回 {@code true}，捕获注册幂等。</p>
     */
    public synchronized boolean open(EditorMode mode) {
        if (!isEnabled() || mode != EditorMode.WEBUI) return false;
        if (!WebEditorServer.INSTANCE.start()) return false;
        CaptureHub.INSTANCE.register(PreviewStreamer.INSTANCE);
        currentMode = EditorMode.WEBUI;
        return true;
    }

    /**
     * 打开键（默认 F6）的统一入口：已打开时短路返回，本轮只打开 WEBUI。
     *
     * <p>AUI 轮次在同一方法内按 {@link #modes()} 增加分支，按键层不改。</p>
     */
    public boolean openDefault() {
        if (!isEnabled()) return false;
        if (currentMode == EditorMode.WEBUI) return true;
        if (!modes().contains(EditorMode.WEBUI)) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof WebPreviewScreen) {
            currentMode = EditorMode.WEBUI;
            return true;
        }
        mc.setScreen(new WebPreviewScreen());
        return true;
    }

    /**
     * 关闭编辑器：撤销飞控 → 按门控退出编辑器播放 → 停服务 → 关预览流 → 清端点表。
     *
     * <p>幂等；{@code CameraManager.exitPreview()} 只在编辑器播放激活时调用，
     * 避免误停游戏侧脚本实例。</p>
     */
    public synchronized void close() {
        if (flight.isActive()) flight.revokeOwner(flight.ownerEndpointId());
        if (CameraManager.INSTANCE.isEditorPlayback()) CameraManager.INSTANCE.exitPreview();
        WebEditorServer.INSTANCE.stop();
        PreviewStreamer.INSTANCE.close();
        sessionRegistry.clear();
        currentMode = null;
    }

    /** 世界退出统一清理入口：等价于 {@link #close()}。 */
    public void onWorldExit() {
        close();
    }

    @Override
    public boolean isEnabled() {
        return Config.editorEnabled;
    }

    @Override
    public Set<EditorMode> modes() {
        if (!isEnabled()) return Set.of();
        return Set.of(EditorMode.WEBUI);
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
        return null;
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
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(json.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return "";
        }
    }
}
