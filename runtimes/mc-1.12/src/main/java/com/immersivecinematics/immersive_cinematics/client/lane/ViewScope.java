package com.immersivecinematics.immersive_cinematics.client.lane;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderGlobal;

/**
 * 1.12.2 无 Iris：视角作用域保留接口，全部为无光影安全 no-op。
 *
 * 原 1.21 版本由 Iris pipeline 钩子（beginLevelRendering / FinalPassRenderer）驱动主画面与 lane 的
 * 历史绑定；1.12 没有该运行时，因此主 / lane 视角不需要额外换入换出，enterLane 恒返回 {@code false}。
 */
public final class ViewScope {

    // Reserved independently of lane capture IDs and lease keys.
    static final String MAIN = "\0main";
    private static int uniformPass;

    private ViewScope() {
    }

    public static void onLevelHead() {
    }

    public static void onLevelReturn() {
    }

    static boolean enterLane(String view, RenderGlobal renderer, Minecraft mc) {
        return false;
    }

    /** Iris uses this only for its update cache, not for the shader-visible frameCounter uniform. */
    public static int uniformPass() {
        return uniformPass;
    }

    /** Also called before a new dimension pipeline's constructor, after PipelineManager reset the clock. */
    static void restoreLaneTime() {
    }

    public static void onPipelinePrepared(Object pipeline) {
    }

    /** Runs before any Iris clear, frame listener, or shader in beginLevelRendering. */
    public static void onPipelineBegin(Object pipeline) {
    }

    public static void afterShadowClear() {
    }

    public static void afterColorClear() {
    }

    /** beginLevelRendering 内采到的第一处失败；读取即清除，保证同一帧只报告一次。 */
    static LaneIntegrity takeLaneIntegrityFailure() {
        return null;
    }

    /** One integrity sample taken inside beginLevelRendering (before LaneRenderer can abort). */
    static final class LaneIntegrity {
        private final String detail;
        private final boolean invalidFramebuffer;
        private final boolean incompleteFramebuffer;

        LaneIntegrity(String detail, boolean invalidFramebuffer, boolean incompleteFramebuffer) {
            this.detail = detail;
            this.invalidFramebuffer = invalidFramebuffer;
            this.incompleteFramebuffer = incompleteFramebuffer;
        }

        String detail() {
            return detail;
        }

        boolean invalidFramebuffer() {
            return invalidFramebuffer;
        }

        boolean incompleteFramebuffer() {
            return incompleteFramebuffer;
        }
    }

    /** FinalPassRenderer has written back the live ping-pong textures at this point. */
    public static void onPipelineFinalized(Object pipeline) {
    }

    static void exitLane(boolean rendered) {
    }

    static void restoreMain(ShaderCompat.PipelineState state) {
    }
}
