package com.immersivecinematics.immersive_cinematics.handler;

import com.immersivecinematics.immersive_cinematics.ModMetadata;
import com.immersivecinematics.immersive_cinematics.camera.CameraManager;
import com.immersivecinematics.immersive_cinematics.control.CinematicController;
import com.immersivecinematics.immersive_cinematics.control.CinematicKeyBindings;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import com.immersivecinematics.immersive_cinematics.util.FatalErrors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.util.MouseHelper;
import net.minecraft.util.MovementInput;
import net.minecraftforge.client.event.GuiScreenEvent;
import net.minecraftforge.client.event.InputUpdateEvent;
import net.minecraftforge.client.event.MouseEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.InputEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.relauncher.Side;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

/**
 * 1.12.2 客户端输入屏蔽接收层：把 `block_keyboard` / `block_mouse` 落到原版输入链路上。
 *
 * <p>判定口径与 1.20.1 {@code InputRouter} 一致：{@code CameraManager.isActive()} +
 * {@code CinematicController.isBlockKeyboard/isBlockMouse()}，并在
 * {@code mc.isGamePaused() && CameraManager.isAnyPauseWhenGamePaused()} 时放行。
 * ESC 永远放行；跳过键（{@link CinematicKeyBindings#SKIP_KEY}）优先于键盘屏蔽与 GUI 输入。</p>
 *
 * <p>1.12.2 接入点（核对原版字节码顺序）：</p>
 * <ul>
 *   <li>键盘：{@code runTickKeyboard()} 处理原始事件时先 {@code KeyBinding.setKeyBindState} /
 *       {@code KeyBinding.onTick}，再在每次事件末尾触发 {@link InputEvent.KeyInputEvent}，最后调用
 *       {@code processKeyBinds()}；因此在该事件里撤销 {@code pressed} 并清掉 {@code pressTime}
 *       才能挡住攻击 / 使用 / 切换物品等动作。移动输入另在 {@link InputUpdateEvent} 归零 {@link MovementInput}。</li>
 *   <li>GUI：GUI 打开时原始键鼠事件先由 {@code GuiScreen.handleInput()} 消费并触发
 *       {@link GuiScreenEvent.KeyboardInputEvent.Pre} / {@link GuiScreenEvent.MouseInputEvent.Pre}，
 *       必须在 Pre 上取消才能阻止 GUI 处理。</li>
 *   <li>鼠标按键 / 滚轮：游戏内鼠标事件由 {@code Minecraft.runTickMouse()} 先触发 {@link MouseEvent}，
 *       取消后整条原版处理（KeyBinding 状态、onTick、滚轮切槽、GUI handleMouseInput）被跳过。</li>
 *   <li>鼠标视角：1.12.2 视角旋转在 {@code EntityRenderer.updateCameraAndRender()} 中每帧先调用
 *       {@code mouseHelper.mouseXYChange()} 从 LWJGL 覆盖 {@code deltaX/deltaY}，随后立即读取并应用；
 *       仅在 tick 里清零字段会被下一帧覆盖。这里把 {@code mc.mouseHelper} 换成透明子类，
 *       在屏蔽时于 {@code mouseXYChange()} 内清零并返回（完全拦截），否则原样调用父类（零影响）。</li>
 * </ul>
 */
@Mod.EventBusSubscriber(modid = ModMetadata.MOD_ID, value = Side.CLIENT)
public final class ClientInputEventHandler {

    /** 单次 drain 的防卫上限，避免异常 pressTime 导致死循环。 */
    private static final int MAX_PRESS_TIME_DRAIN = 64;

    /** 上一次 tick 判定（用于屏蔽开关切换时的一次性清理 / 物理状态重同步）。 */
    private static boolean keyboardBlockedLast = false;
    private static boolean mouseBlockedLast = false;

    private ClientInputEventHandler() {
    }

    // ===== 生命周期 / 鼠标视角接管 =====

    /**
     * Forge 客户端 tick：安装透明视角拦截器，并在键盘/鼠标屏蔽状态切换时做一次性清理与恢复。
     * START/END 都处理：播放启停发生在 ClientTickEvent END 的相机 tick 中，两个阶段都判能保证同 tick 收口。
     */
    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null) return;
            ensureBlockingMouseHelper(mc);

            if (mc.world == null || mc.gameSettings == null) {
                keyboardBlockedLast = false;
                mouseBlockedLast = false;
                return;
            }

            boolean blockKeyboard = shouldBlockKeyboard();
            boolean blockMouse = shouldBlockMouse();

            if (blockKeyboard) {
                // 每 tick 都撤销被屏蔽按键的 pressed / pressTime：原版 setIngameFocus() 等路径会调用
                // KeyBinding.updateKeyBindState() 按物理键重建状态，只在状态切换时清一次会漏掉（如 ESC 关 GUI）。
                suppressAllKeyboardBindings(mc);
                if (!keyboardBlockedLast) {
                    // 屏蔽开始时把跳过键同步到物理状态（播放启动时 releaseAllKeys 清过其 pressed）。
                    syncSkipKeyToPhysical();
                }
            } else if (keyboardBlockedLast) {
                if (blockMouse) {
                    // 键盘解除但鼠标仍屏蔽：只重建键盘绑定，鼠标绑定保持清空。
                    KeyBinding.updateKeyBindState();
                    suppressMouseBindings(mc);
                    clearMouseDelta(mc);
                } else {
                    // 优雅交接：按物理状态重建全部键鼠绑定并清残留鼠标增量（与退出播放同口径）。
                    CinematicController.INSTANCE.syncInputStateAfterExit();
                }
            }
            keyboardBlockedLast = blockKeyboard;

            if (blockMouse) {
                // 鼠标按键绑定也每 tick 清理：GUI 关闭的 setIngameFocus() 等原版路径会重刷绑定状态。
                suppressMouseBindings(mc);
                clearMouseDelta(mc);
            } else if (mouseBlockedLast) {
                syncMouseButtons();
            }
            mouseBlockedLast = blockMouse;
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Input", "client-tick", 5000L,
                    "客户端输入屏蔽 tick 处理异常（本 tick 跳过）", e);
        }
    }

    /**
     * 安装透明 {@link MouseHelper} 子类（仅替换一次；后续若被外部替换会在下一 tick 重新接管）。
     * 非屏蔽状态下逐字委托 {@code super.mouseXYChange()}，不改变原版输入。
     */
    private static void ensureBlockingMouseHelper(Minecraft mc) {
        MouseHelper current = mc.mouseHelper;
        if (current == null || current instanceof BlockingMouseHelper) return;
        BlockingMouseHelper replacement = new BlockingMouseHelper();
        replacement.deltaX = current.deltaX;
        replacement.deltaY = current.deltaY;
        mc.mouseHelper = replacement;
    }

    /** 鼠标视角拦截器：屏蔽时在每次 {@code mouseXYChange()} 后立刻清零 delta，不让 EntityRenderer 读到位移。 */
    private static final class BlockingMouseHelper extends MouseHelper {
        @Override
        public void mouseXYChange() {
            try {
                if (shouldBlockMouse()) {
                    this.deltaX = 0;
                    this.deltaY = 0;
                    return;
                }
            } catch (Exception e) {
                FatalErrors.rethrowIfFatal(e);
                ErrorLog.logRateLimited("Input", "mouse:turn", 5000L,
                        "鼠标视角屏蔽判定异常（本帧回退原版 mouseXYChange）", e);
            }
            super.mouseXYChange();
        }
    }

    // ===== 键盘 =====

    /** 屏蔽期间把本地玩家 MovementInput 的移动 / 跳跃 / 潜行全部归零（对应 block_keyboard）。 */
    @SubscribeEvent
    public static void onInputUpdate(InputUpdateEvent event) {
        try {
            if (!shouldBlockKeyboard()) return;
            MovementInput input = event.getMovementInput();
            if (input == null) return;
            input.moveForward = 0.0F;
            input.moveStrafe = 0.0F;
            input.jump = false;
            input.sneak = false;
            input.forwardKeyDown = false;
            input.backKeyDown = false;
            input.leftKeyDown = false;
            input.rightKeyDown = false;
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Input", "input-update", 5000L,
                    "MovementInput 屏蔽处理异常（本 tick 跳过归零）", e);
        }
    }

    /**
     * 游戏内原始键盘事件（在 runTickKeyboard 的 setKeyBindState/onTick 之后、processKeyBinds 之前触发）：
     * 撤销被屏蔽按键的 KeyBinding 状态与 pressTime；跳过键与 ESC 放行。
     */
    @SubscribeEvent
    public static void onKeyInput(InputEvent.KeyInputEvent event) {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null || mc.world == null || mc.gameSettings == null) return;
            if (!shouldBlockKeyboard()) return;
            int keyCode = Keyboard.getEventKey();
            if (keyCode <= 0) return;
            if (keyCode == Keyboard.KEY_ESCAPE) return;
            if (keyCode == CinematicKeyBindings.SKIP_KEY.getKeyCode()) return;
            suppressKeyBinding(mc, keyCode);
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Input", "keyboard:press", 5000L,
                    "键盘屏蔽事件处理异常（本事件不撤销原版按键状态）", e);
        }
    }

    /**
     * GUI 打开时的键盘入口：block_keyboard 期间吞掉 GUI 输入，仅放行 ESC；跳过键优先于屏蔽与 GUI，
     * 手动同步其 pressed 状态（GUI 打开时原版不会更新 KeyBinding 状态）。
     */
    @SubscribeEvent
    public static void onGuiKeyboardInput(GuiScreenEvent.KeyboardInputEvent.Pre event) {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null || mc.world == null) return;
            int keyCode = currentEventKeyCode();
            if (keyCode <= 0) return;

            if (CameraManager.INSTANCE.isActive()
                    && keyCode == CinematicKeyBindings.SKIP_KEY.getKeyCode()) {
                // 跳过键：不交给 GUI（与 1.20.1 SELF 路由一致），手动维护按下状态，长按跳过仍生效。
                event.setCanceled(true);
                KeyBinding.setKeyBindState(keyCode, Keyboard.getEventKeyState());
                return;
            }

            if (!shouldBlockKeyboard()) return;
            if (keyCode == Keyboard.KEY_ESCAPE) return;
            event.setCanceled(true);
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Input", "gui:keyboard", 5000L,
                    "GUI 键盘屏蔽处理异常（本事件放行 GUI 原版处理）", e);
        }
    }

    /** 还原一次键盘事件对应的原版绑定状态。 */
    private static void suppressKeyBinding(Minecraft mc, int keyCode) {
        KeyBinding.setKeyBindState(keyCode, false);
        KeyBinding[] bindings = mc.gameSettings.keyBindings;
        if (bindings == null) return;
        for (KeyBinding binding : bindings) {
            if (binding != null && binding.getKeyCode() == keyCode) {
                drainPressTime(binding);
            }
        }
    }

    /** 进入键盘屏蔽时清理所有已按住的键盘绑定（排除 ESC / 跳过键 / 鼠标绑定）。 */
    private static void suppressAllKeyboardBindings(Minecraft mc) {
        KeyBinding[] bindings = mc.gameSettings.keyBindings;
        if (bindings == null) return;
        int skipCode = CinematicKeyBindings.SKIP_KEY.getKeyCode();
        for (KeyBinding binding : bindings) {
            if (binding == null) continue;
            int code = binding.getKeyCode();
            if (code <= 0) continue; // 0 = 未绑定；负数 = 鼠标绑定，由 block_mouse 单独处理
            if (code == Keyboard.KEY_ESCAPE || code == skipCode) continue;
            KeyBinding.setKeyBindState(code, false);
            drainPressTime(binding);
        }
    }

    /**
     * 清掉 KeyBinding 的 pressTime：{@code isPressed()} 返回 true 时会自减，循环调用直到 0。
     * 不改变 pressed，也不动其他绑定。
     */
    private static void drainPressTime(KeyBinding binding) {
        int guard = 0;
        while (binding.isPressed() && guard++ < MAX_PRESS_TIME_DRAIN) {
            // 丢弃 onTick 本次累积的单击计数，阻止 processKeyBinds 中的攻击 / 使用 / 切换动作
        }
    }

    /** 屏蔽开始时把跳过键 pressed 同步到物理状态（播放启动 releaseAllKeys 不会恢复已按住的跳过键）。 */
    private static void syncSkipKeyToPhysical() {
        int skipCode = CinematicKeyBindings.SKIP_KEY.getKeyCode();
        if (skipCode <= 0) return;
        KeyBinding.setKeyBindState(skipCode, Keyboard.isKeyDown(skipCode));
    }

    // ===== 鼠标按键 / 滚轮 / GUI =====

    /** 游戏内鼠标事件（含按键、滚轮、移动）：block_mouse 期间整条取消，原版处理与 GUI handleMouseInput 均跳过。 */
    @SubscribeEvent
    public static void onMouseEvent(MouseEvent event) {
        try {
            if (!shouldBlockMouse()) return;
            event.setCanceled(true);
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Input", "mouse:event", 5000L,
                    "鼠标按键/滚轮屏蔽处理异常（本事件放行原版处理）", e);
        }
    }

    /** GUI 打开时的鼠标入口：block_mouse 期间取消（暂停豁免口径与输入路由一致）。 */
    @SubscribeEvent
    public static void onGuiMouseInput(GuiScreenEvent.MouseInputEvent.Pre event) {
        try {
            if (!shouldBlockMouse()) return;
            event.setCanceled(true);
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Input", "gui:mouse", 5000L,
                    "GUI 鼠标屏蔽处理异常（本事件放行 GUI 原版处理）", e);
        }
    }

    /** 清空鼠标按钮绑定状态（keyCode < 0 的绑定；不触碰键盘绑定）。 */
    private static void suppressMouseBindings(Minecraft mc) {
        KeyBinding[] bindings = mc.gameSettings.keyBindings;
        if (bindings == null) return;
        for (KeyBinding binding : bindings) {
            if (binding == null) continue;
            int code = binding.getKeyCode();
            if (code >= 0) continue;
            KeyBinding.setKeyBindState(code, false);
            drainPressTime(binding);
        }
    }

    /** 按物理鼠标按钮状态重建鼠标绑定（与 CinematicController.syncInputStateAfterExit 同口径）。 */
    private static void syncMouseButtons() {
        int buttons = Math.min(8, Mouse.getButtonCount());
        for (int button = 0; button < buttons; button++) {
            KeyBinding.setKeyBindState(button - 100, Mouse.isButtonDown(button));
        }
    }

    private static void clearMouseDelta(Minecraft mc) {
        if (mc.mouseHelper == null) return;
        mc.mouseHelper.deltaX = 0;
        mc.mouseHelper.deltaY = 0;
    }

    // ===== 判定 =====

    /** 对应 1.20.1 InputRouter.routeKeyboard 的 BLOCK 条件（白名单由各事件入口单独排除）。 */
    private static boolean shouldBlockKeyboard() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.world == null) return false;
        if (!CameraManager.INSTANCE.isActive()) return false;
        if (!CinematicController.INSTANCE.isBlockKeyboard()) return false;
        if (mc.isGamePaused() && CameraManager.INSTANCE.isAnyPauseWhenGamePaused()) return false;
        return true;
    }

    /** 对应 1.20.1 InputRouter.shouldBlockMouse。 */
    private static boolean shouldBlockMouse() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.world == null) return false;
        if (!CameraManager.INSTANCE.isActive()) return false;
        if (!CinematicController.INSTANCE.isBlockMouse()) return false;
        if (mc.isGamePaused() && CameraManager.INSTANCE.isAnyPauseWhenGamePaused()) return false;
        return true;
    }

    /** 复刻 runTickKeyboard 的事件键码映射（按键为 0 时用 字符码 + 256）。 */
    private static int currentEventKeyCode() {
        int key = Keyboard.getEventKey();
        if (key != 0) return key;
        char c = Keyboard.getEventCharacter();
        return c <= 255 ? c + 256 : 0;
    }
}
