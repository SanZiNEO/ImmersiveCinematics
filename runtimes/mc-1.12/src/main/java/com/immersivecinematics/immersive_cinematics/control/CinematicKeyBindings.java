package com.immersivecinematics.immersive_cinematics.control;

import com.immersivecinematics.immersive_cinematics.Config;
import com.immersivecinematics.immersive_cinematics.camera.CameraManager;
import com.immersivecinematics.immersive_cinematics.camera.PlaybackInstance;
import com.immersivecinematics.immersive_cinematics.editor.EditorManager;
import com.immersivecinematics.immersive_cinematics.editor.webui.WebEditorServer;
import com.immersivecinematics.immersive_cinematics.trigger.client.ClientScriptReceiver;
import com.immersivecinematics.immersive_cinematics.trigger.network.C2SSkipVotePacket;
import com.immersivecinematics.immersive_cinematics.trigger.network.NetworkHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.util.text.TextComponentTranslation;
import org.lwjgl.input.Keyboard;

/**
 * 客户端键位注册与每 tick 输入轮询（跳过键长按、F6 编辑器（统一入口）、Ctrl+P 强制退出）。
 *
 * 跳过键要按住累计到 {@code Config.skipHoldThresholdMs} 才投出一张跳过票：投票不结束本机播放，
 * 只把票记到当前播放实例上，票数达比例后由服务端统一停掉这一批。每个实例每人只投一票
 * （{@code ClientScriptReceiver.hasVoted} 门控，已投票者不再响应长按）；
 * {@code skipTriggered} 只负责「本轮长按已经投过」，松键即复位。
 * F6 重开有 {@code EDITOR_REOPEN_COOLDOWN} 冷却，防止预览屏关闭瞬间的残留按键立刻重开。
 *
 * <p>1.12.2：键位用原版 {@link KeyBinding}（LWJGL2 {@link Keyboard} 键码），由平台在客户端初始化时
 * 经 {@code ClientRegistry.registerKeyBinding} 注册（见 {@code ClientEventHandler}）。</p>
 */
public class CinematicKeyBindings {

    private static final String EDITOR_CATEGORY = "key.categories.immersive_cinematics";

    /** 跳过键（默认 C）：长按触发，非单击。 */
    public static final KeyBinding SKIP_KEY = new KeyBinding(
        "key.immersive_cinematics.skip",
        Keyboard.KEY_C,
        EDITOR_CATEGORY
    );
    public static final KeyBinding EDITOR_FLIGHT        = new KeyBinding("key.immersive_cinematics.editor.flight",        Keyboard.KEY_F7,            EDITOR_CATEGORY);
    public static final KeyBinding EDITOR_OPEN          = new KeyBinding("key.immersive_cinematics.editor.open",          Keyboard.KEY_F6,            EDITOR_CATEGORY);
    public static final KeyBinding EDITOR_FLIGHT_FOV_IN  = new KeyBinding("key.immersive_cinematics.editor.flight.fov_in",   Keyboard.KEY_EQUALS,        EDITOR_CATEGORY);
    public static final KeyBinding EDITOR_FLIGHT_FOV_OUT = new KeyBinding("key.immersive_cinematics.editor.flight.fov_out",  Keyboard.KEY_MINUS,         EDITOR_CATEGORY);
    public static final KeyBinding EDITOR_FLIGHT_ZOOM_IN = new KeyBinding("key.immersive_cinematics.editor.flight.zoom_in",  Keyboard.KEY_RBRACKET,      EDITOR_CATEGORY);
    public static final KeyBinding EDITOR_FLIGHT_ZOOM_OUT= new KeyBinding("key.immersive_cinematics.editor.flight.zoom_out", Keyboard.KEY_LBRACKET,      EDITOR_CATEGORY);
    public static final KeyBinding EDITOR_FLIGHT_ROLL_LEFT = new KeyBinding("key.immersive_cinematics.editor.flight.roll_left", Keyboard.KEY_Q,          EDITOR_CATEGORY);
    public static final KeyBinding EDITOR_FLIGHT_ROLL_RIGHT = new KeyBinding("key.immersive_cinematics.editor.flight.roll_right", Keyboard.KEY_E,        EDITOR_CATEGORY);
    public static final KeyBinding EDITOR_FLIGHT_MODE    = new KeyBinding("key.immersive_cinematics.editor.flight.mode",     Keyboard.KEY_R,             EDITOR_CATEGORY);
    public static final KeyBinding EDITOR_FLIGHT_RESET_OPTICS = new KeyBinding("key.immersive_cinematics.editor.flight.reset_optics", Keyboard.KEY_C,  EDITOR_CATEGORY);

    private static long skipKeyDownSince = 0;
    private static boolean skipTriggered = false;
    private static long editorClosedAt;
    private static final long EDITOR_REOPEN_COOLDOWN = 500;
    private static boolean webUiConnectedNotified = false;

    /** 每 tick 轮询输入；无世界时直接返回。 */
    public static void onClientTick() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.world == null) return;

        CameraManager mgr = CameraManager.INSTANCE;
        if (!mgr.isActive()) {
            skipKeyDownSince = 0;
            skipTriggered = false;
        }

        if (mc.isGamePaused()) {
            skipKeyDownSince = 0;
        }

        // F6：编辑器统一入口（本轮 WEBUI）；1.12 用 KeyBinding.isPressed() 消费单次按下
        if (EditorManager.INSTANCE.isEnabled()) {
            while (EDITOR_OPEN.isPressed()) {
                if (System.currentTimeMillis() - editorClosedAt > EDITOR_REOPEN_COOLDOWN) {
                    EditorManager.INSTANCE.openDefault();
                }
            }

            // 服务端运行时，检测到首次客户端连接后在聊天框提示一次
            if (WebEditorServer.INSTANCE.isRunning() && !webUiConnectedNotified && WebEditorServer.INSTANCE.hasClients()) {
                webUiConnectedNotified = true;
                if (mc.player != null) {
                    mc.player.sendMessage(new TextComponentTranslation("message.immersive_cinematics.webui_connected"));
                }
            }
            if (!WebEditorServer.INSTANCE.hasClients()) {
                webUiConnectedNotified = false;
            }
        }

        if (skipTriggered) {
        } else {
            boolean skipDown = SKIP_KEY.isKeyDown();
            if (skipDown) {
                if (skipKeyDownSince == 0) {
                    skipKeyDownSince = System.currentTimeMillis();
                } else if (System.currentTimeMillis() - skipKeyDownSince >= Config.skipHoldThresholdMs) {
                    // 长按只投一票：本机继续播放，票数达比例后由服务端统一停掉这一批。
                    // 已投票者（本地标记或服务端回执）不再响应长按。
                    PlaybackInstance top = mgr.activeInstance();
                    if (top != null && top.isSkippable()
                            && !ClientScriptReceiver.hasVoted(top.scriptId(), top.instanceId())) {
                        NetworkHandler.sendToServer(new C2SSkipVotePacket(top.scriptId(), top.instanceId()));
                        ClientScriptReceiver.markVoted(top.scriptId(), top.instanceId());
                        skipTriggered = true;   // 本轮已投票，仅防重复发包；松键后复位
                        skipKeyDownSince = 0;
                    }
                }
            } else {
                skipKeyDownSince = 0;
                skipTriggered = false;
            }
        }

        boolean ctrlDown = Keyboard.isKeyDown(Keyboard.KEY_LCONTROL)
                        || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL);
        boolean pDown = Keyboard.isKeyDown(Keyboard.KEY_P);
        if (ctrlDown && pDown) {
            mgr.requestExit(ExitReason.FORCE_QUIT);
        }
    }

    /** 预览屏关闭时调用，记录时间戳以启动 F6 重开冷却。 */
    public static void notifyEditorClosed() {
        editorClosedAt = System.currentTimeMillis();
    }

    /** 跳过键长按进度 [0,1]：已达阈值或已触发为 1，未按下为 0。 */
    public static float getSkipHoldProgress() {
        if (skipTriggered) return 1f;
        if (skipKeyDownSince == 0) return 0f;
        return Math.min(1f, (float)(System.currentTimeMillis() - skipKeyDownSince) / Config.skipHoldThresholdMs);
    }
}
