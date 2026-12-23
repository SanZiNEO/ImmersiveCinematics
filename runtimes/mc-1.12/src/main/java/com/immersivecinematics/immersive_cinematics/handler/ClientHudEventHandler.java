package com.immersivecinematics.immersive_cinematics.handler;

import com.immersivecinematics.immersive_cinematics.ModMetadata;
import com.immersivecinematics.immersive_cinematics.camera.CameraManager;
import com.immersivecinematics.immersive_cinematics.control.CinematicController;
import com.immersivecinematics.immersive_cinematics.script.ScreenLayer;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import com.immersivecinematics.immersive_cinematics.util.FatalErrors;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.client.event.RenderHandEvent;
import net.minecraftforge.client.event.RenderPlayerEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.relauncher.Side;

/**
 * 1.12.2 画面层事件接线：HUD 逐元素隐藏、手臂（viewmodel）、玩家模型（player_model）、视角摇晃（view_bobbing）。
 *
 * <p>无播放（{@link CameraManager#isActive()} 为 {@code false}）时所有处理器直接放行，不改游戏状态。</p>
 *
 * <p>HUD 逐元素映射（{@code isLayerHidden(规范层名, 分类键)}，与 1.20.1 Forge 层表同口径，
 * 脚本也可用动态分类键如 {@code health} / {@code status} / {@code subtitles} 控制）：</p>
 * <ul>
 *   <li>{@code HOTBAR} → {@code hud.hotbar} / {@code hotbar}</li>
 *   <li>{@code CROSSHAIRS} → {@code hud.crosshair} / {@code crosshair}</li>
 *   <li>{@code HEALTH} / {@code ARMOR} / {@code FOOD} / {@code AIR} / {@code HEALTHMOUNT} → {@code hud.health} / {@code health}</li>
 *   <li>{@code EXPERIENCE} → {@code hud.experience} / {@code status}</li>
 *   <li>{@code JUMPBAR} → 动态键 {@code status}（无规范层，与 1.20.1 层表一致）</li>
 *   <li>{@code BOSSHEALTH} / {@code BOSSINFO} → {@code hud.bossbar} / {@code bossbar}</li>
 *   <li>{@code CHAT}（{@link RenderGameOverlayEvent.Chat}）→ {@code hud.chat} / {@code chat}</li>
 *   <li>{@code PLAYER_LIST}（Tab 玩家列表）→ {@code hud.scoreboard} / {@code scoreboard}</li>
 *   <li>{@code SUBTITLES}（声音字幕）→ {@code hud.subtitle} / {@code subtitles}</li>
 * </ul>
 *
 * <p>1.12.2 无 Forge 事件、本类不覆盖的层：{@code hud.title}（{@code renderTitle} 无事件）、
 * {@code hud.action_bar}（{@code renderRecordOverlay} 无事件）、记分板侧栏（{@code renderScoreboard}
 * 无事件，{@code PLAYER_LIST} 只覆盖 Tab 玩家列表）。{@code VIGNETTE} / {@code PORTAL} / {@code HELMET} /
 * {@code POTION_ICONS} / {@code DEBUG} / {@code TEXT} / {@code FPS_GRAPH} 属世界/调试效果层：
 * 1.20.1 层表将其作为世界效果豁免，不参与画面层隐藏，这里保持一致。</p>
 *
 * <p>{@code player_model}：lane 渲染经 {@code RenderGlobal.renderEntities → RenderManager →
 * RenderPlayer.doRender} 触发 {@link RenderPlayerEvent.Pre}（1.12 无 mixin，等价于 1.20.1
 * {@code CameraMixin.onIsDetached} 的 {@code !isLayerHidden("player_model")}）；仅取消本地玩家
 * （{@code mc.player}），{@code player_model: true}（未判隐藏）时不取消，lane 与主画面都正常渲染模型。</p>
 *
 * <p>{@code view_bobbing}：1.12 无 Forge 钩子，采用每帧临时覆盖 {@code gameSettings.viewBobbing}
 * （仅当用户原值为 {@code true} 时置 {@code false}）：渲染 tick START 施加，HUD 前置事件（世界已渲染完毕、
 * GUI 屏幕尚未绘制）与渲染 tick END 恢复原值；不永久修改用户设置。</p>
 *
 * <p>{@code screen_effects}：1.12.2 没有 {@code screenEffectScale} 选项，反胃 / 传送门扭曲在
 * {@code EntityRenderer.setupCameraTransform} 内直接按玩家字段计算，没有可取消的 Forge 事件，
 * 因此本类不接该项。</p>
 */
@Mod.EventBusSubscriber(modid = ModMetadata.MOD_ID, value = Side.CLIENT)
public final class ClientHudEventHandler {

    /** 本帧是否已把 {@code viewBobbing} 从用户原值临时改为 {@code false}。 */
    private static boolean bobbingOverridden = false;

    /** 覆盖前的用户原值（只在 {@link #bobbingOverridden} 为 {@code true} 时有效）。 */
    private static boolean bobbingOriginal = true;

    private ClientHudEventHandler() {}

    /**
     * HUD 前置事件：按画面层逐元素取消。{@code Pre(ALL)} 只用于结束本帧的视角摇晃临时覆盖。
     */
    @SubscribeEvent
    public static void onRenderGameOverlayPre(RenderGameOverlayEvent.Pre event) {
        try {
            if (event.getType() == RenderGameOverlayEvent.ElementType.ALL) {
                // 世界 / 相机已渲染完毕，GUI 屏幕在本帧更晚绘制：此处恢复用户真实设置
                if (bobbingOverridden) restoreViewBobbing(Minecraft.getMinecraft());
                return;
            }
            if (!CameraManager.INSTANCE.isActive()) return;
            if (!isHudElementHidden(event.getType())) return;
            event.setCanceled(true);
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Hud", "overlay-pre", 5000L,
                    "HUD 画面层判定异常（本帧不取消该元素，后续渲染继续）", e);
        }
    }

    /** 第一人称手臂 / 手持物品：{@code viewmodel} 层隐藏时取消。 */
    @SubscribeEvent
    public static void onRenderHand(RenderHandEvent event) {
        try {
            if (!CameraManager.INSTANCE.isActive()) return;
            if (CinematicController.INSTANCE.isLayerHidden(ScreenLayer.VIEWMODEL.id())) {
                event.setCanceled(true);
            }
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Hud", "render-hand", 5000L,
                    "viewmodel 画面层判定异常（本帧手臂按原样渲染）", e);
        }
    }

    /**
     * 玩家模型：{@code player_model} 层隐藏时取消本地玩家的模型渲染。
     * lane pass 内（渲染视角实体为 lane 相机实体）与主画面走同一事件；{@code true} 时不取消，模型照常渲染。
     */
    @SubscribeEvent
    public static void onRenderPlayerPre(RenderPlayerEvent.Pre event) {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null || mc.player == null || event.getEntityPlayer() != mc.player) return;
            if (!CameraManager.INSTANCE.isActive()) return;
            // 1.12.2 RenderGlobal.renderEntities 会把 renderManager.renderViewEntity 重置为当前渲染视角实体
            // （lane 相机实体），而 RenderPlayer.doRender 对本地玩家有门：renderViewEntity != 本地玩家时跳过模型
            // （只剩 RenderManager 的阴影）。Pre 事件恰在该门之前触发，这里把 renderViewEntity 指回本地玩家。
            mc.getRenderManager().renderViewEntity = mc.player;
            if (CinematicController.INSTANCE.isLayerHidden(ScreenLayer.PLAYER_MODEL.id())) {
                event.setCanceled(true);
            }
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Hud", "render-player-pre", 5000L,
                    "player_model 画面层判定异常（本帧玩家模型按原样渲染）", e);
        }
    }

    /**
     * 渲染 tick：START 施加 {@code view_bobbing} 临时覆盖，END 恢复原值（兜底，覆盖 HUD 未渲染的帧）。
     */
    @SubscribeEvent
    public static void onRenderTick(TickEvent.RenderTickEvent event) {
        try {
            if (event.phase == TickEvent.Phase.START) {
                applyViewBobbingSuppression();
            } else if (bobbingOverridden) {
                restoreViewBobbing(Minecraft.getMinecraft());
            }
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Hud", "render-tick:bobbing", 5000L,
                    "view_bobbing 画面层处理异常（本帧跳过，设置将在下一帧恢复）", e);
        }
    }

    /** 该 HUD 元素是否判为隐藏；无对应画面层的元素返回 {@code false}。 */
    private static boolean isHudElementHidden(RenderGameOverlayEvent.ElementType type) {
        CinematicController controller = CinematicController.INSTANCE;
        switch (type) {
            case HOTBAR:
                return controller.isLayerHidden(ScreenLayer.HUD_HOTBAR.id(), "hotbar");
            case CROSSHAIRS:
                return controller.isLayerHidden(ScreenLayer.HUD_CROSSHAIR.id(), "crosshair");
            case ARMOR:
            case HEALTH:
            case FOOD:
            case AIR:
            case HEALTHMOUNT:
                return controller.isLayerHidden(ScreenLayer.HUD_HEALTH.id(), "health");
            case EXPERIENCE:
                return controller.isLayerHidden(ScreenLayer.HUD_EXPERIENCE.id(), "status");
            case JUMPBAR:
                return controller.isLayerHidden("status", "status");
            case BOSSHEALTH:
            case BOSSINFO:
                return controller.isLayerHidden(ScreenLayer.HUD_BOSSBAR.id(), "bossbar");
            case CHAT:
                return controller.isLayerHidden(ScreenLayer.HUD_CHAT.id(), "chat");
            case PLAYER_LIST:
                return controller.isLayerHidden(ScreenLayer.HUD_SCOREBOARD.id(), "scoreboard");
            case SUBTITLES:
                return controller.isLayerHidden(ScreenLayer.HUD_SUBTITLE.id(), "subtitles");
            default:
                return false;
        }
    }

    /** 渲染 tick START：激活且 {@code view_bobbing} 隐藏时，临时把用户开启的摇晃开关置为关闭。 */
    private static void applyViewBobbingSuppression() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.gameSettings == null) return;
        boolean suppress = mc.world != null
                && CameraManager.INSTANCE.isActive()
                && CinematicController.INSTANCE.isLayerHidden(ScreenLayer.VIEW_BOBBING.id());
        if (suppress) {
            if (!bobbingOverridden && mc.gameSettings.viewBobbing) {
                bobbingOverridden = true;
                bobbingOriginal = true;
                mc.gameSettings.viewBobbing = false;
            }
        } else if (bobbingOverridden) {
            restoreViewBobbing(mc);
        }
    }

    /** 还原 {@code viewBobbing}：仅当本帧确实覆盖过用户开启的开关时还原一次。 */
    private static void restoreViewBobbing(Minecraft mc) {
        if (!bobbingOverridden) return;
        bobbingOverridden = false;
        if (mc != null && mc.gameSettings != null) {
            mc.gameSettings.viewBobbing = bobbingOriginal;
        }
    }
}
