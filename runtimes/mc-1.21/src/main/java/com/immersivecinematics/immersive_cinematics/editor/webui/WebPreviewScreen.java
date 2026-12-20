package com.immersivecinematics.immersive_cinematics.editor.webui;

import com.immersivecinematics.immersive_cinematics.api.editor.EditorFlightControl;
import com.immersivecinematics.immersive_cinematics.api.editor.EditorMode;
import com.immersivecinematics.immersive_cinematics.control.CinematicKeyBindings;
import com.immersivecinematics.immersive_cinematics.control.FlightModeManager;
import com.immersivecinematics.immersive_cinematics.editor.EditorManager;
import com.immersivecinematics.immersive_cinematics.editor.shared.WebEditorApi;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/**
 * WebUI 编辑器预览屏幕。
 *
 * 游戏端只做三件事：
 * 1. 画面传输：把游戏主画面（含 HUD）编码后发给前端；时间源 = 编辑器播放头
 * 2. 播放控制（接收前端的 play/pause/seek/stop/pushScript 指令）
 * 3. 飞控模式（F7 进入/退出；前端 enter_flight_mode 指令也可进入，玩家在游戏中用 WASD 飞行编辑关键帧）
 *
 * 所有编辑器按键绑定由前端自己处理，游戏端不转发。
 */
public class WebPreviewScreen extends Screen {

    /** 播放状态广播节流：50ms 一次（约 20Hz） */
    private long lastPlaybackStateBroadcast;

    /** 打开预览屏：{@code init()} 时启动本地 WebUI 服务并开始推流。 */
    public WebPreviewScreen() {
        super(Component.literal("Web Preview"));
    }

    @Override
    protected void init() {
        if (!EditorManager.INSTANCE.isEnabled()) return;
        if (!EditorManager.INSTANCE.open(EditorMode.WEBUI)) {
            if (minecraft != null && minecraft.player != null) {
                minecraft.player.displayClientMessage(
                        Component.translatable("message.immersive_cinematics.webui_not_running"), false);
            }
            return;
        }
        if (minecraft != null && minecraft.player != null) {
            if (WebEditorServer.INSTANCE.hasClients()) {
                minecraft.player.displayClientMessage(
                        Component.translatable("message.immersive_cinematics.webui_connected"), false);
            } else {
                minecraft.player.displayClientMessage(
                        Component.translatable("message.immersive_cinematics.webui_not_running"), false);
            }
        }
    }

    @Override
    public void render(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
        if (!EditorManager.INSTANCE.isEnabled()) return;
        minecraft.renderBuffers().bufferSource().endBatch();

        // WebSocket 会话连接期间持续出画面，播放暂停、停止、定位或没有脚本都不影响预览流。
        // 统计推送内部按 1s 节流：preview.stats + 限频日志。
        PreviewStreamer.INSTANCE.tick(minecraft);

        // 核心双向通信：按 50ms 节流把真实播放器时间/播放状态推给外部编辑器。
        // 没有这个，前端只能收到画面，永远不知道脚本是否在播放、播到哪。
        long nowPs = System.currentTimeMillis();
        if (nowPs - lastPlaybackStateBroadcast >= 50) {
            lastPlaybackStateBroadcast = nowPs;
            WebEditorApi.pushPlaybackState();
        }

        // 飞控模式下：每帧驱动移动/光学并绘制 HUD；状态推送由飞控适配器统一按 10Hz 完成，
        // 宿主 AUI 走同一个 EditorFlightControl.tickFrame()，此处不能重复 tick。
        EditorFlightControl flight = EditorManager.INSTANCE.flight();
        if (flight.isActive()) {
            flight.tickFrame();
            drawFlightHud(guiGraphics);
        }
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        // F6 / ESC 关闭编辑器
        if (CinematicKeyBindings.EDITOR_OPEN.matches(keyCode, scanCode)) {
            onClose();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            // 飞控模式下 ESC = 取消并恢复初始值
            if (FlightModeManager.INSTANCE.isActive()) {
                exitFlight(false);
                return true;
            }
            onClose();
            return true;
        }

        // F7 切换飞控模式：已激活则保存退出，未激活则进入（有 WebUI 端点绑端点，否则本地）
        if (CinematicKeyBindings.EDITOR_FLIGHT.matches(keyCode, scanCode)) {
            if (FlightModeManager.INSTANCE.isActive()) {
                exitFlight(true);
            } else {
                enterFlight();
            }
            return true;
        }

        // 飞控模式下把按键事件转给独立飞控模块
        if (FlightModeManager.INSTANCE.isActive()) {
            FlightModeManager.INSTANCE.onKeyEvent(keyCode, scanCode, 1);
            return true;
        }

        return true;
    }

    @Override
    public boolean keyReleased(int keyCode, int scanCode, int modifiers) {
        if (FlightModeManager.INSTANCE.isActive()) {
            FlightModeManager.INSTANCE.onKeyEvent(keyCode, scanCode, 0);
            return true;
        }
        return super.keyReleased(keyCode, scanCode, modifiers);
    }

    /**
     * 进入飞控（F7 未激活时）：绑定首个仍开放的 WebUI 端点；没有端点则进入本地键盘飞控。
     *
     * <p>参数全为 {@code null} 表示按当前机位逐字段回落，{@code absolute=false} 与前端
     * {@code enter_flight_mode} 未提供字段时的默认一致。本地飞控只发本地 HUD，不推送状态。</p>
     */
    private static void enterFlight() {
        String endpointId = null;
        for (WebSocketSession session : WebEditorServer.INSTANCE.sessions()) {
            if (session.isOpen()) {
                endpointId = session.endpointId();
                break;
            }
        }
        EditorManager.INSTANCE.flight().enter(endpointId,
                null, null, null, null, null, null, null, null, false);
    }

    /**
     * 退出飞控：{@code ownerEndpointId()} 非空 = WebUI 端点飞控，交适配器定向发送 flight.exit；
     * null = 本地键盘飞控或已无 owner，直接取消。
     */
    private static void exitFlight(boolean record) {
        String owner = EditorManager.INSTANCE.flight().ownerEndpointId();
        if (owner != null) EditorManager.INSTANCE.flight().exit(owner, record);
        else if (FlightModeManager.INSTANCE.isActive()) FlightModeManager.INSTANCE.cancel();
    }

    /** WebUI 自己的飞控 UI：叠加在游戏原生画面上，只画 HUD 和按键提示，不重复画低分辨率预览 */
    private void drawFlightHud(GuiGraphics gui) {
        Minecraft mc = Minecraft.getInstance();
        FlightModeManager.FlightState state = FlightModeManager.INSTANCE.getState();
        if (state == null) return;

        RenderSystem.disableScissor();
        RenderSystem.disableDepthTest();

        var font = mc.font;
        List<String> lines = new ArrayList<>();
        lines.add("Flight Camera" + (FlightModeManager.INSTANCE.isSlowDown() ? "  [SLOW]" : ""));
        lines.add(String.format("XYZ: %.3f / %.3f / %.3f", state.pos.x, state.pos.y, state.pos.z));
        lines.add(String.format("Yaw: %.2f  Pitch: %.2f  Roll: %.2f", state.yaw, state.pitch, state.roll));
        lines.add(String.format("FOV: %.2f  Zoom: %.2f", state.fov, state.zoom));
        lines.add("Mode: " + (FlightModeManager.INSTANCE.isModeAbsolute() ? "ABSOLUTE" : "RELATIVE"));
        drawPanel(gui, font, 8, 8, lines);

        List<String> hints = buildFlightHints(mc.options);
        int lineH = font.lineHeight + 1;
        int maxW = 0;
        for (String h : hints) maxW = Math.max(maxW, font.width(h));
        int bw = maxW + 6;
        int bh = hints.size() * lineH + 6;
        int hx = width - bw - 12;
        int hy = height - bh - 12;
        drawPanel(gui, font, hx, hy, hints);

        RenderSystem.enableDepthTest();
    }

    private List<String> buildFlightHints(Options opts) {
        List<String> rows = new ArrayList<>();
        rows.add(I18n.get("editor.flight.key.look") + ": 鼠标");
        rows.add(I18n.get("editor.flight.key.move") + ": " +
                keyLabel(opts.keyUp) + " " + keyLabel(opts.keyLeft) + " " + keyLabel(opts.keyDown) + " " + keyLabel(opts.keyRight));
        rows.add(I18n.get("editor.flight.key.up_down") + ": " +
                keyLabel(opts.keyJump) + " " + keyLabel(opts.keyShift));
        rows.add(I18n.get("editor.flight.key.slow") + ": Ctrl");
        rows.add(I18n.get("editor.flight.key.roll") + ": " +
                keyLabel(CinematicKeyBindings.EDITOR_FLIGHT_ROLL_LEFT) + " " + keyLabel(CinematicKeyBindings.EDITOR_FLIGHT_ROLL_RIGHT));
        rows.add(I18n.get("editor.flight.key.fov") + ": " +
                keyLabel(CinematicKeyBindings.EDITOR_FLIGHT_FOV_OUT) + " " + keyLabel(CinematicKeyBindings.EDITOR_FLIGHT_FOV_IN));
        rows.add(I18n.get("editor.flight.key.zoom") + ": " +
                keyLabel(CinematicKeyBindings.EDITOR_FLIGHT_ZOOM_OUT) + " " + keyLabel(CinematicKeyBindings.EDITOR_FLIGHT_ZOOM_IN));
        rows.add(I18n.get("editor.flight.key.save_mode") + ": " + keyLabel(CinematicKeyBindings.EDITOR_FLIGHT_MODE));
        rows.add(I18n.get("editor.flight.key.reset_optics") + ": " + keyLabel(CinematicKeyBindings.EDITOR_FLIGHT_RESET_OPTICS));
        rows.add(I18n.get("editor.flight.key.save_exit") + ": " + keyLabel(CinematicKeyBindings.EDITOR_FLIGHT));
        rows.add(I18n.get("editor.flight.key.cancel") + ": Esc");
        return rows;
    }

    private static String keyLabel(KeyMapping mapping) {
        return mapping.getTranslatedKeyMessage().getString();
    }

    private void drawPanel(GuiGraphics gui, Font font, int x, int y, List<String> lines) {
        int lineH = font.lineHeight + 1;
        int w = 0;
        for (String line : lines) w = Math.max(w, font.width(line));
        int h = lines.size() * lineH;
        gui.fill(x - 3, y - 3, x + w + 3, y + h + 3, 0x80000000);
        for (int i = 0; i < lines.size(); i++) {
            gui.drawString(font, lines.get(i), x, y + i * lineH, 0xFFE0E0E0, false);
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) { return true; }
    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) { return true; }
    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) { return true; }
    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) { return true; }
    @Override
    public boolean isPauseScreen() { return false; }

    @Override
    public void onClose() {
        EditorManager.INSTANCE.close();
        CinematicKeyBindings.notifyEditorClosed();
        if (minecraft != null) minecraft.setScreen(null);
    }
}
