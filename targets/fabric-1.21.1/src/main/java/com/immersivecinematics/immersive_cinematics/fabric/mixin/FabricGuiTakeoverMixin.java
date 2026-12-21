package com.immersivecinematics.immersive_cinematics.fabric.mixin;

import com.immersivecinematics.immersive_cinematics.control.CinematicController;
import com.immersivecinematics.immersive_cinematics.fabric.hud.FabricHudLayerRegistry;
import com.immersivecinematics.immersive_cinematics.fabric.hud.FabricHudTakeover;
import com.immersivecinematics.immersive_cinematics.handler.ClientEventHandler;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.BossHealthOverlay;
import net.minecraft.client.gui.components.DebugScreenOverlay;
import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.client.gui.components.SubtitleOverlay;
import net.minecraft.client.gui.components.spectator.SpectatorGui;
import net.minecraft.world.entity.PlayerRideableJumping;
import net.minecraft.world.level.GameType;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Fabric 的画面层整帧接管（唯一模式：接管即整帧取消并重画；未接管时原版照常）。
 *
 * <p>接管条件由 {@link FabricHudTakeover#isActive()} 单点判定（与 Forge 共用
 * {@code CinematicController#isScreenLayerTakeoverActive()}）。接管期间：</p>
 * <ul>
 *   <li>原版 HUD 不再走 {@code Gui.render} 的原始路径，改由 {@link #ic$renderHud} 按 1.21.1
 *       {@code Gui} 的 {@code LayeredDraw} 层顺序逐层判定后重画；世界效果层（暗角、望远镜、南瓜 / 细雪遮罩、
 *       传送门、睡眠淡出、药水图标、F3 文本、演示水印）不参与 {@code screen_layers} 判定，照常重画。</li>
 *   <li>{@code hideGui}（F1）按 1.21.1 原版层容器处理：HUD 层不画，睡眠淡出照常。</li>
 *   <li>原生 {@code HudRenderCallback} 随整帧取消<strong>全灭</strong>——回调没有层 ID、也无法单独放行。
 *       第三方要参与白名单，必须在客户端初始化期调用 {@link FabricHudLayerRegistry#register}
 *       登记自己的层与渲染回调。</li>
 *   <li>末尾依次补画自定义层、本模组覆盖层（黑边 / 字幕 / 图片 / GIF / 跳过提示），再复位着色器颜色。</li>
 * </ul>
 *
 * <p>未接管时 {@code Gui.render} 正常执行，本 mixin 不做任何追加。各原版子段通过 {@code @Shadow}
 * 调用，确保 1.21.1 的精灵、配色与文本背景逻辑与原版一致。</p>
 */
@Mixin(Gui.class)
public abstract class FabricGuiTakeoverMixin {

    @Shadow @Final private Minecraft minecraft;
    @Shadow @Final private PlayerTabOverlay tabList;
    @Shadow @Final private BossHealthOverlay bossOverlay;
    @Shadow @Final private SubtitleOverlay subtitleOverlay;
    @Shadow @Final private SpectatorGui spectatorGui;
    @Shadow @Final private DebugScreenOverlay debugOverlay;

    @Shadow private void renderCameraOverlays(GuiGraphics guiGraphics, DeltaTracker deltaTracker) {}

    @Shadow private void renderSleepOverlay(GuiGraphics guiGraphics, DeltaTracker deltaTracker) {}

    @Shadow private void renderOverlayMessage(GuiGraphics guiGraphics, DeltaTracker deltaTracker) {}

    @Shadow private void renderTitle(GuiGraphics guiGraphics, DeltaTracker deltaTracker) {}

    @Shadow private void renderChat(GuiGraphics guiGraphics, DeltaTracker deltaTracker) {}

    @Shadow private void renderScoreboardSidebar(GuiGraphics guiGraphics, DeltaTracker deltaTracker) {}

    @Shadow private void renderTabList(GuiGraphics guiGraphics, DeltaTracker deltaTracker) {}

    @Shadow private void renderCrosshair(GuiGraphics guiGraphics, DeltaTracker deltaTracker) {}

    @Shadow private void renderEffects(GuiGraphics guiGraphics, DeltaTracker deltaTracker) {}

    @Shadow private void renderItemHotbar(GuiGraphics guiGraphics, DeltaTracker deltaTracker) {}

    @Shadow private void renderJumpMeter(PlayerRideableJumping vehicle, GuiGraphics guiGraphics, int x) {}

    @Shadow private void renderExperienceBar(GuiGraphics guiGraphics, int x) {}

    @Shadow private void renderExperienceLevel(GuiGraphics guiGraphics, DeltaTracker deltaTracker) {}

    @Shadow private boolean isExperienceBarVisible() {
        return false;
    }

    @Shadow private void renderSelectedItemName(GuiGraphics guiGraphics) {}

    @Shadow private void renderPlayerHealth(GuiGraphics guiGraphics) {}

    @Shadow private void renderVehicleHealth(GuiGraphics guiGraphics) {}

    @Shadow private void renderDemoOverlay(GuiGraphics guiGraphics, DeltaTracker deltaTracker) {}

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void ic$takeOver(GuiGraphics guiGraphics, DeltaTracker deltaTracker, CallbackInfo ci) {
        if (!FabricHudTakeover.isActive()) return;
        ci.cancel();
        ic$renderHud(guiGraphics, deltaTracker);
    }

    /**
     * 按 1.21.1 {@code Gui.render} 的 {@code LayeredDraw} 绘制顺序重画：世界效果层不判定，HUD 层逐层判定。
     */
    private void ic$renderHud(GuiGraphics guiGraphics, DeltaTracker deltaTracker) {
        Minecraft mc = this.minecraft;
        if (mc.player == null || mc.level == null) return;

        RenderSystem.enableDepthTest();

        boolean hideGui = mc.options.hideGui;

        // ===== 原版第一段（!hideGui 才绘制） =====
        if (!hideGui) {
            // 世界效果层（不参与 screen_layers 判定）
            this.renderCameraOverlays(guiGraphics, deltaTracker);

            // 1. CROSSHAIR：原版 renderCrosshair 自带第一人称 / 旁观者判定
            if (!CinematicController.INSTANCE.isLayerHidden("hud.crosshair")) {
                this.renderCrosshair(guiGraphics, deltaTracker);
            }

            // 2. HOTBAR 及装饰（1.21.1 renderHotbarAndDecorations 拆分为多个白名单层）
            if (mc.gameMode.getPlayerMode() == GameType.SPECTATOR) {
                if (!CinematicController.INSTANCE.isLayerHidden("hud.hotbar")) {
                    this.spectatorGui.renderHotbar(guiGraphics);
                }
            } else if (!CinematicController.INSTANCE.isLayerHidden("hud.hotbar")) {
                this.renderItemHotbar(guiGraphics, deltaTracker);
            }

            int hotbarX = guiGraphics.guiWidth() / 2 - 91;
            PlayerRideableJumping jumpable = mc.player.jumpableVehicle();
            if (jumpable != null) {
                // JUMP_BAR：不在 15 个规范层内，走 status 键
                if (!CinematicController.INSTANCE.isLayerHidden("status")) {
                    this.renderJumpMeter(jumpable, guiGraphics, hotbarX);
                }
            } else if (this.isExperienceBarVisible()) {
                // EXPERIENCE_BAR：经验条与 1.21.1 独立层里的等级数字共用 hud.experience
                if (!CinematicController.INSTANCE.isLayerHidden("hud.experience")) {
                    this.renderExperienceBar(guiGraphics, hotbarX);
                }
            }

            // 3. PLAYER_HEALTH / ARMOR_LEVEL / FOOD_LEVEL / AIR_LEVEL
            if (mc.gameMode.canHurtPlayer() && !CinematicController.INSTANCE.isLayerHidden("hud.health")) {
                this.renderPlayerHealth(guiGraphics);
            }

            // 4. MOUNT_HEALTH
            if (!CinematicController.INSTANCE.isLayerHidden("hud.health")) {
                this.renderVehicleHealth(guiGraphics);
            }

            // 5. ITEM_NAME：不在 15 个规范层内，走 status 键；旁观者走 spectatorGui 的 tooltip
            if (mc.gameMode.getPlayerMode() != GameType.SPECTATOR) {
                if (!CinematicController.INSTANCE.isLayerHidden("status")) {
                    this.renderSelectedItemName(guiGraphics);
                }
            } else if (mc.player.isSpectator() && !CinematicController.INSTANCE.isLayerHidden("status")) {
                this.spectatorGui.renderTooltip(guiGraphics);
            }

            // 6. EXPERIENCE_LEVEL（1.21.1 从经验条拆出的独立层；方法自带 isExperienceBarVisible 判定）
            if (!CinematicController.INSTANCE.isLayerHidden("hud.experience")) {
                this.renderExperienceLevel(guiGraphics, deltaTracker);
            }

            // 7. 世界效果层：药水图标（不参与 screen_layers 判定）
            this.renderEffects(guiGraphics, deltaTracker);

            // 8. BOSS_EVENT_PROGRESS
            if (!CinematicController.INSTANCE.isLayerHidden("hud.bossbar")) {
                mc.getProfiler().push("bossHealth");
                this.bossOverlay.render(guiGraphics);
                mc.getProfiler().pop();
            }
        }

        // ===== 世界效果层：睡眠淡出（1.21.1 位于两个 hideGui 容器之间，总是重画） =====
        this.renderSleepOverlay(guiGraphics, deltaTracker);

        // ===== 原版第二段（!hideGui 才绘制） =====
        if (!hideGui) {
            // 世界效果层（不参与 screen_layers 判定）
            this.renderDemoOverlay(guiGraphics, deltaTracker);
            if (this.debugOverlay.showDebugScreen()) {
                this.debugOverlay.render(guiGraphics);
            }

            // 9. SCOREBOARD（原版 renderScoreboardSidebar 含侧栏 objective 计算）
            if (!CinematicController.INSTANCE.isLayerHidden("hud.scoreboard")) {
                this.renderScoreboardSidebar(guiGraphics, deltaTracker);
            }

            // 10. RECORD_OVERLAY（动作栏）
            if (!CinematicController.INSTANCE.isLayerHidden("hud.action_bar")) {
                this.renderOverlayMessage(guiGraphics, deltaTracker);
            }

            // 11. TITLE_TEXT（标题 + 副标题）
            if (!CinematicController.INSTANCE.isLayerHidden("hud.title")) {
                this.renderTitle(guiGraphics, deltaTracker);
            }

            // 12. CHAT_PANEL
            if (!CinematicController.INSTANCE.isLayerHidden("hud.chat")) {
                this.renderChat(guiGraphics, deltaTracker);
            }

            // 13. PLAYER_LIST：沿用 1.20.1 契约，hud.scoreboard 同时控制玩家列表
            if (CinematicController.INSTANCE.isLayerHidden("hud.scoreboard")) {
                this.tabList.setVisible(false);
            } else {
                this.renderTabList(guiGraphics, deltaTracker);
            }

            // 14. SUBTITLES
            if (!CinematicController.INSTANCE.isLayerHidden("hud.subtitle")) {
                this.subtitleOverlay.render(guiGraphics);
            }
        }

        // ===== 第三方自定义层 → 本模组覆盖层 → 着色器复位 =====
        FabricHudLayerRegistry.renderCustom(guiGraphics, deltaTracker.getGameTimeDeltaPartialTick(false));
        ClientEventHandler.onRenderHud(guiGraphics);
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        RenderSystem.disableDepthTest();
    }
}
