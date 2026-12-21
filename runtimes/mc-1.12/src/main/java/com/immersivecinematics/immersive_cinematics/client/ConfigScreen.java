package com.immersivecinematics.immersive_cinematics.client;

import com.immersivecinematics.immersive_cinematics.Config;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.resources.I18n;
import org.lwjgl.input.Keyboard;

import java.io.IOException;

/**
 * 1.12.2 配置屏幕：跳过 HUD / 长按阈值 / 调试日志三项，外加完成按钮。
 * 布局与 1.21 版本一致；按钮下方悬停显示对应 tooltip 翻译。
 */
public class ConfigScreen extends GuiScreen {

    private static final int OPTION_WIDTH = 200;
    private static final int BTN_SHOW_SKIP_HUD = 0;
    private static final int BTN_SKIP_HOLD_THRESHOLD = 1;
    private static final int BTN_DEBUG_LOGGING = 2;
    private static final int BTN_DONE = 3;

    private final GuiScreen parent;
    private final String title;

    public ConfigScreen(GuiScreen parent) {
        this.parent = parent;
        this.title = I18n.format("config.immersive_cinematics.title");
    }

    @Override
    public void initGui() {
        this.buttonList.clear();
        int midX = this.width / 2;
        int y = this.height / 6;

        this.buttonList.add(new OptionButton(BTN_SHOW_SKIP_HUD,
                midX - OPTION_WIDTH / 2, y, OPTION_WIDTH, 20,
                I18n.format("config.immersive_cinematics.showSkipHud", toggleStr(Config.showSkipHud)),
                "config.immersive_cinematics.showSkipHud.tooltip"));
        y += 28;

        this.buttonList.add(new OptionButton(BTN_SKIP_HOLD_THRESHOLD,
                midX - OPTION_WIDTH / 2, y, OPTION_WIDTH, 20,
                I18n.format("config.immersive_cinematics.skipHoldThresholdMs",
                        Config.skipHoldThresholdMs + "ms"),
                "config.immersive_cinematics.skipHoldThresholdMs.tooltip"));
        y += 28;

        this.buttonList.add(new OptionButton(BTN_DEBUG_LOGGING,
                midX - OPTION_WIDTH / 2, y, OPTION_WIDTH, 20,
                I18n.format("config.immersive_cinematics.debugLogging", toggleStr(Config.debugLogging)),
                "config.immersive_cinematics.debugLogging.tooltip"));
        y += 28;

        y += 10;
        this.buttonList.add(new GuiButton(BTN_DONE,
                midX - OPTION_WIDTH / 2, y, OPTION_WIDTH, 20, I18n.format("gui.done")));
    }

    @Override
    protected void actionPerformed(GuiButton button) {
        switch (button.id) {
            case BTN_SHOW_SKIP_HUD:
                Config.setShowSkipHud(!Config.showSkipHud);
                button.displayString = I18n.format("config.immersive_cinematics.showSkipHud",
                        toggleStr(Config.showSkipHud));
                break;
            case BTN_SKIP_HOLD_THRESHOLD:
                int next = Config.skipHoldThresholdMs >= 10000
                        ? 500
                        : Config.skipHoldThresholdMs + 500;
                Config.setSkipHoldThresholdMs(next);
                button.displayString = I18n.format("config.immersive_cinematics.skipHoldThresholdMs",
                        Config.skipHoldThresholdMs + "ms");
                break;
            case BTN_DEBUG_LOGGING:
                Config.setDebugLogging(!Config.debugLogging);
                button.displayString = I18n.format("config.immersive_cinematics.debugLogging",
                        toggleStr(Config.debugLogging));
                break;
            case BTN_DONE:
                this.mc.displayGuiScreen(this.parent);
                break;
            default:
                break;
        }
    }

    @Override
    protected void keyTyped(char typedChar, int keyCode) throws IOException {
        if (keyCode == Keyboard.KEY_ESCAPE) {
            this.mc.displayGuiScreen(this.parent);
            return;
        }
        super.keyTyped(typedChar, keyCode);
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        this.drawDefaultBackground();
        super.drawScreen(mouseX, mouseY, partialTicks);
        this.drawCenteredString(this.fontRenderer, this.title, this.width / 2, 15, 0xFFFFFF);

        for (int i = 0; i < this.buttonList.size(); i++) {
            GuiButton button = this.buttonList.get(i);
            if (!(button instanceof OptionButton) || !button.visible) {
                continue;
            }
            if (mouseX >= button.x && mouseY >= button.y
                    && mouseX < button.x + button.width && mouseY < button.y + button.height) {
                this.drawHoveringText(I18n.format(((OptionButton) button).tooltipKey), mouseX, mouseY);
                break;
            }
        }
    }

    private static String toggleStr(boolean v) {
        return v ? "§aON" : "§7OFF";
    }

    /** 带 tooltip 翻译键的选项按钮。 */
    private static final class OptionButton extends GuiButton {

        private final String tooltipKey;

        private OptionButton(int id, int x, int y, int width, int height, String text, String tooltipKey) {
            super(id, x, y, width, height, text);
            this.tooltipKey = tooltipKey;
        }
    }
}
