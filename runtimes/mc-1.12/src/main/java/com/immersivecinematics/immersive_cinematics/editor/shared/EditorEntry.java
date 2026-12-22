package com.immersivecinematics.immersive_cinematics.editor.shared;

import com.immersivecinematics.immersive_cinematics.api.editor.EditorHostApi;
import com.immersivecinematics.immersive_cinematics.editor.EditorManager;
import com.immersivecinematics.immersive_cinematics.editor.webui.WebPreviewScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.util.text.TextComponentString;
import net.minecraft.util.text.TextComponentTranslation;

/**
 * 编辑器单键入口：持有唯一的活动载体指针，负责互斥、回退与关闭调度。
 *
 * <p>入口只认“当前哪一个载体是活动的”，不知道任何载体的界面类型。主模组内置
 * {@code WEBUI} 载体；附属模组在客户端初始化阶段通过 {@link #registerInGame(EditorCarrier)}
 * 注册 {@code INGAME} 载体，注册即把活动指针指向它。打开时优先使用已注册且
 * {@link EditorCarrier#isAvailable() 可用}的 {@code INGAME}；未注册时走默认 {@code WEBUI}
 * 且不提示，已注册却不可用或打开被拒时回退 {@code WEBUI} 并给可见提示。同一时刻只允许
 * 一个载体打开，切换时先关当前、再开目标。</p>
 *
 * <p>不做缓存判定：{@link #open(EditorHostApi)} 每次按载体的实时 {@link EditorCarrier#isOpen()}
 * 回答“现在是否已打开”，因此用户在界面内按 ESC/F6 自然退出后，下一次按键仍能正常打开；
 * 由外部路径（如直接构造 {@link WebPreviewScreen}）打开的 WebUI 也会被识别为已打开。</p>
 *
 * <p>线程契约：注册与全部动作只允许在客户端线程调用；{@link #isInGameAvailable()} 是给宿主
 * 模式列表使用的只读查询，可在任意线程调用。</p>
 */
public final class EditorEntry {

    /** 附属模组注册的 INGAME 载体；{@code null} = 未注册，入口回退 WEBUI。 */
    private static volatile EditorCarrier inGame;

    /** 主模组内置的 WEBUI 载体：入口不对外注册它，默认路径永远可用（总开关开启时）。 */
    private static final EditorCarrier WEBUI = new EditorCarrier() {

        @Override
        public boolean isAvailable() {
            // WEBUI 是主模组的基线形态：开关开启即可用，不依赖载体注册。
            return EditorManager.INSTANCE.isEnabled();
        }

        @Override
        public boolean isOpen() {
            Minecraft mc = Minecraft.getMinecraft();
            return mc != null && mc.currentScreen instanceof WebPreviewScreen;
        }

        @Override
        public boolean open(EditorHostApi host) {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null) return false;
            if (!(mc.currentScreen instanceof WebPreviewScreen)) {
                // 服务启动、捕获注册与失败提示仍由屏幕 init → EditorManager.open(WEBUI) 完成。
                mc.displayGuiScreen(new WebPreviewScreen());
            }
            return mc.currentScreen instanceof WebPreviewScreen;
        }

        @Override
        public void close() {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null && mc.currentScreen instanceof WebPreviewScreen) {
                // 1.12.2 GuiScreen 没有 onClose()：displayGuiScreen(null) 会先调当前屏幕的 onGuiClosed()，
                // 走屏幕自己的关闭路径，保留 EditorManager.close() 清理与 F6 重开冷却。
                mc.displayGuiScreen(null);
            } else {
                // 屏幕已不在栈上但服务/捕获可能仍在：只做 WEBUI 清理，不碰 INGAME。
                EditorManager.INSTANCE.close();
            }
        }
    };

    private EditorEntry() {
    }

    /**
     * 注册 INGAME 载体并把活动指针指向它；{@code null} 表示注销并回退 WEBUI。
     *
     * <p>只在客户端初始化阶段调用。注册不打开任何界面；若替换掉一个仍打开的旧载体，
     * 先关闭它，保证同一时刻只有一个编辑器界面。</p>
     */
    public static void registerInGame(EditorCarrier carrier) {
        EditorCarrier previous = inGame;
        inGame = carrier;
        if (previous != null && previous != carrier && previous.isOpen()) {
            previous.close();
        }
    }

    /**
     * 当前 INGAME 载体是否可用；供 {@link EditorHostApi#modes()} 回答形态集合。
     *
     * <p>可在任意线程调用：只读注册字段与载体的可用性查询，不接触界面。</p>
     */
    public static boolean isInGameAvailable() {
        EditorCarrier carrier = inGame;
        return carrier != null && carrier.isAvailable();
    }

    /** INGAME 界面当前是否打开；供显式 WEBUI 入口做互斥判定。只在客户端线程调用。 */
    public static boolean isInGameOpen() {
        EditorCarrier carrier = inGame;
        return carrier != null && carrier.isOpen();
    }

    /**
     * 单键入口：打开当前活动载体。
     *
     * <p>已打开同一载体时直接返回；若该载体是“已注册的 INGAME 不可用”后的 WEBUI 回退，
     * 同样给出可见提示。已打开另一个载体时先关再开。目标载体 {@code open} 拒绝时先收敛该载体
     * 的半边资源，INGAME 再回退 WEBUI；回退也失败才返回 {@code false} 并给可见提示。</p>
     */
    public static boolean open(EditorHostApi host) {
        if (host == null || !host.isEnabled()) return false;

        EditorCarrier carrier = inGame;
        boolean fallback = false;
        EditorCarrier target = carrier;
        if (target == null || !target.isAvailable()) {
            // 未注册 = 默认正常 WebUI，不提示；已注册却不可用 = 回退，必须可见。
            fallback = carrier != null;
            target = WEBUI;
        }
        if (!target.isAvailable()) {
            notifyUnavailable();
            return false;
        }

        EditorCarrier current = findOpen();
        if (current == target) {
            // 已打开的 WEBUI 也可能正是“注册了 INGAME 却不可用”的回退目标。
            if (fallback) notifyFallback();
            return true;
        }
        if (current != null) {
            current.close();
            // close 是同步契约；若旧载体仍未关闭，绝不再启动第二个界面。
            if (current.isOpen()) return false;
        }

        if (target != WEBUI && !WEBUI.isOpen()
                && EditorManager.INSTANCE.isWebUiSessionActive()) {
            // 预览屏可能被 setScreen 直接替换（如 PlaybackLifecycle 开播时），removed() 不清理；
            // 打开外部载体前收回遗留的 WEBUI 服务与捕获，避免两条通路并存。
            EditorManager.INSTANCE.close();
        }

        if (target.open(host)) {
            if (fallback) notifyFallback();
            return true;
        }

        // INGAME 自报可用但实际打开被拒绝：按当场不可用处理，收敛后回退 WEBUI。
        if (target != WEBUI) {
            target.close();
            // 失败的 INGAME 仍占用界面时，绝不再叠开 WEBUI。
            if (target.isOpen()) return false;
            if (WEBUI.isAvailable() && WEBUI.open(host)) {
                notifyFallback();
                return true;
            }
        }
        notifyUnavailable();
        return false;
    }

    /** 关闭当前打开的任何载体；活动指针保持不变，下次按键仍可按它打开。幂等。 */
    public static void close() {
        EditorCarrier carrier = inGame;
        if (carrier != null && carrier.isOpen()) carrier.close();
        if (WEBUI.isOpen()) WEBUI.close();
    }

    /** 实时查找已打开的载体（不缓存）：优先 INGAME，其次 WEBUI。 */
    private static EditorCarrier findOpen() {
        EditorCarrier carrier = inGame;
        if (carrier != null && carrier.isOpen()) return carrier;
        if (WEBUI.isOpen()) return WEBUI;
        return null;
    }

    /** 已注册的 INGAME 不可用或打开被拒、成功回退 WEBUI 后的可见提示；未注册不提示。 */
    private static void notifyFallback() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.player != null) {
            mc.player.sendStatusMessage(
                    new TextComponentString("In-game editor unavailable; falling back to WebUI."), false);
        }
    }

    /** 两个载体都不可用时的可见提示；不打开空壳。 */
    private static void notifyUnavailable() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.player != null) {
            mc.player.sendStatusMessage(
                    new TextComponentTranslation("message.immersive_cinematics.webui_start_failed"), false);
        }
    }
}
