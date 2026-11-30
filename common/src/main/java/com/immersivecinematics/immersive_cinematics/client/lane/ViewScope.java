package com.immersivecinematics.immersive_cinematics.client.lane;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;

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
        RenderTarget target = Minecraft.getInstance().getMainRenderTarget();
        state.colors.ensureDepthAttachment(target);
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
        if (pass != null && pass.pipeline != null && pass.fullShadowClear) {
            pass.pipeline.history.restoreAfterFullShadowClear(pass.pipeline, pass.view);
        }
    }

    public static void afterColorClear() {
        Pass pass = active;
        if (pass != null && pass.pipeline != null && (pass.switched || pass.fullColorClear)) {
            pass.pipeline.history.restoreAfterColorClear(pass.pipeline, pass.view, pass.fullColorClear);
        }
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
        boolean switched;
        boolean fullShadowClear;
        boolean fullColorClear;
        boolean finalized;

        void reset(String key) {
            view = key;
            pipeline = null;
            switched = false;
            fullShadowClear = false;
            fullColorClear = false;
            finalized = false;
        }
    }
}
