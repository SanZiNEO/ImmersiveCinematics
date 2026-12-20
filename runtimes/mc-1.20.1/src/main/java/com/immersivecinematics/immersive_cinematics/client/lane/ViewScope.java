package com.immersivecinematics.immersive_cinematics.client.lane;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import org.lwjgl.opengl.GL30;

/** A lane chooses its view before changing worlds, but only the Iris pipeline hook can bind its history. */
public final class ViewScope {

    // Reserved independently of lane capture IDs and lease keys.
    static final String MAIN = "\0main";
    private static final Pass MAIN_PASS = new Pass();
    private static final Pass LANE_PASS = new Pass();
    private static Pass active;
    private static IrisLaneState laneState;
    private static int uniformPass;

    private ViewScope() {
    }

    public static void onLevelHead() {
        if (ShaderCompat.isPresent() && !LaneRenderer.isRenderingLane()) {
            enter(MAIN_PASS, MAIN);
        }
    }

    public static void onLevelReturn() {
        if (active == MAIN_PASS) {
            active = null;
            MAIN_PASS.reset(null);
        }
    }

    static boolean enterLane(String view, LevelRenderer renderer, Minecraft mc) {
        laneState = IrisLaneState.capture(renderer, mc);
        if (laneState == null) {
            return false;
        }
        enter(LANE_PASS, view);
        return true;
    }

    private static void enter(Pass pass, String view) {
        pass.reset(view);
        active = pass;
        ++uniformPass;
    }

    /** Iris uses this only for its update cache, not for the shader-visible frameCounter uniform. */
    public static int uniformPass() {
        return uniformPass;
    }

    /** Also called before a new dimension pipeline's constructor, after PipelineManager reset the clock. */
    static void restoreLaneTime() {
        if (laneState != null) {
            laneState.restoreTime();
        }
    }

    public static void onPipelinePrepared(Object pipeline) {
        if (laneState != null) {
            laneState.bindPipeline(pipeline);
        }
    }

    /** Runs before any Iris clear, frame listener, or shader in beginLevelRendering. */
    public static void onPipelineBegin(Object pipeline) {
        Pass pass = active;
        ShaderCompat.PipelineState state = ShaderCompat.state(pipeline);
        if (pass == null || state == null) {
            return;
        }
        pass.pipeline = state;
        pass.integrityFailure = null;
        RenderTarget target = Minecraft.getInstance().getMainRenderTarget();
        pass.target = target;
        state.colors.ensureDepthHandoff(target);
        pass.fullColorClear = state.colors.fullClearRequired() || state.colors.willResize(target.width, target.height);
        pass.switched = !pass.view.equals(state.residentView);
        String resident = state.residentView;
        pass.fullShadowClear = state.shadows.fullClearRequired();
        if (MAIN.equals(resident) && (pass.switched || pass.fullColorClear || pass.fullShadowClear)) {
            // Main normally renders in place. Save it before a view switch or full clear overwrites it.
            state.uniforms.save(MAIN);
            state.history.save(state, MAIN);
        }
        state.residentView = null;
        if (pass.switched) {
            state.uniforms.restore(pass.view);
            state.history.restoreBeforeClears(state, pass.view, pass.fullShadowClear);
        }
        if (pass == LANE_PASS) {
            laneState.restoreCloudTime();
        }
    }

    public static void afterShadowClear() {
        Pass pass = active;
        // Sample before this class's own history copies: an error here came from Iris's
        // shadow/pre-compute work inside beginLevelRendering. This point is before resize/re-attach.
        checkLaneIntegrity("begin 内 · 阴影/预计算后（FrameUpdateNotifier；深度重挂尚未执行）");
        if (pass != null && pass.pipeline != null && pass.fullShadowClear) {
            pass.pipeline.history.restoreAfterFullShadowClear(pass.pipeline, pass.view);
        }
    }

    public static void afterColorClear() {
        Pass pass = active;
        if (pass != null && pass.pipeline != null) {
            if (pass.switched || pass.fullColorClear) {
                pass.pipeline.history.restoreAfterColorClear(pass.pipeline, pass.view, pass.fullColorClear);
            }
            // resizeIfNeeded and the depth re-attach have run: the hand-off requested at begin HEAD
            // either reached Oculus's owned framebuffers or the begin aborted before this point.
            pass.pipeline.colors.confirmDepthHandoff();
        }
        // main.bindWrite(true) has run but isMainBound is not assigned yet: resizeIfNeeded and the
        // depth re-attach are done. This is the first point where the lane FBO can be checked after
        // Iris changed attachments, but beginLevelRendering's own draws have already happened.
        checkLaneIntegrity("begin 内 · 颜色清屏/深度重挂后（main.bindWrite 已完成，不能拦截 begin 内已发生的绘制）");
    }

    /**
     * Samples the lane FBO and the GL error queue at one point inside beginLevelRendering.
     * The first failure is kept for {@link LaneRenderer} to abort before outline / colour adjust;
     * it cannot undo draws that already happened inside the third-party method.
     */
    private static void checkLaneIntegrity(String moment) {
        Pass pass = active;
        if (pass != LANE_PASS || pass.pipeline == null) {
            return;
        }
        LaneRenderer.GlErrors errors = LaneRenderer.drainGlErrors();
        int status = LaneRenderer.framebufferStatus(pass.target);
        boolean incomplete = status != GL30.GL_FRAMEBUFFER_COMPLETE;
        if (errors.count() == 0 && !incomplete) {
            return;
        }
        LaneIntegrity previous = pass.integrityFailure;
        if (previous != null) {
            // Keep the first detail, but do not lose a 1286 that only appears at a later sampling point.
            pass.integrityFailure = new LaneIntegrity(
                    previous.detail() + "；后续采样 " + moment + "：" + errors.describe(),
                    previous.invalidFramebuffer() || errors.invalidFramebuffer(),
                    previous.incompleteFramebuffer() || incomplete);
            return;
        }
        pass.integrityFailure = new LaneIntegrity(
                LaneRenderer.describeFramebuffer(pass.target, moment) + "；" + errors.describe()
                        + "；" + pass.pipeline.colors.depthState(pass.target)
                        + "（此处只补查 lane FBO；GL 错误可能来自 begin 内 Iris 自有 FBO）",
                errors.invalidFramebuffer(), incomplete);
    }

    /** beginLevelRendering 内采到的第一处失败；读取即清除，保证同一帧只报告一次。 */
    static LaneIntegrity takeLaneIntegrityFailure() {
        LaneIntegrity failure = LANE_PASS.integrityFailure;
        LANE_PASS.integrityFailure = null;
        return failure;
    }

    /** One integrity sample taken inside beginLevelRendering (before LaneRenderer can abort). */
    record LaneIntegrity(String detail, boolean invalidFramebuffer, boolean incompleteFramebuffer) {
    }

    /** FinalPassRenderer has written back the live ping-pong textures at this point. */
    public static void onPipelineFinalized(Object pipeline) {
        Pass pass = active;
        if (pass != null && pass.pipeline != null && pass.pipeline == ShaderCompat.state(pipeline)) {
            pass.finalized = true;
            if (pass == MAIN_PASS) {
                pass.pipeline.residentView = MAIN;
            }
        }
    }

    static void exitLane(boolean rendered) {
        IrisLaneState saved = laneState;
        if (saved == null) {
            return;
        }
        try {
            ShaderCompat.PipelineState state = LANE_PASS.pipeline;
            if (rendered && LANE_PASS.finalized && state != null) {
                state.uniforms.save(LANE_PASS.view);
                state.history.save(state, LANE_PASS.view);
                state.residentView = LANE_PASS.view;
            }
        } finally {
            laneState = null;
            active = null;
            LANE_PASS.reset(null);
            saved.restore(rendered);
        }
    }

    static void restoreMain(ShaderCompat.PipelineState state) {
        if (state != null && !MAIN.equals(state.residentView) && state.history.restoreMain(state)) {
            state.uniforms.restore(MAIN);
            state.residentView = MAIN;
        }
    }

    private static final class Pass {
        String view;
        ShaderCompat.PipelineState pipeline;
        RenderTarget target;
        LaneIntegrity integrityFailure;
        boolean switched;
        boolean fullShadowClear;
        boolean fullColorClear;
        boolean finalized;

        void reset(String key) {
            view = key;
            pipeline = null;
            target = null;
            integrityFailure = null;
            switched = false;
            fullShadowClear = false;
            fullColorClear = false;
            finalized = false;
        }
    }
}
