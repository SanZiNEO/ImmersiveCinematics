package com.immersivecinematics.immersive_cinematics.client.lane;

import com.immersivecinematics.immersive_cinematics.util.FatalErrors;
import com.mojang.blaze3d.platform.GlStateManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderBuffers;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** State Iris normally resets on RETURN. Lane rendering must restore it even on exceptional exits. */
final class IrisLaneState {

    private static final String[] PIPELINE_FLAGS = {"isRenderingWorld", "isMainBound", "isBeforeTranslucent", "phase", "overridePhase"};
    private static final String[] CAPTURED_FIELDS = {"gbufferModelView", "gbufferProjection", "fogColor", "fogDensity",
            "darknessLightFactor", "tickDelta", "realTickDelta", "currentRenderedBlockEntity", "currentRenderedEntity",
            "currentRenderedItem", "currentAlphaTest", "cloudTime"};
    private static final String[] SHADOW_FIELDS = {"ACTIVE", "visibleBlockEntities", "renderDistance", "MODELVIEW", "PROJECTION", "FRUSTUM"};
    private static final String[] HAND_FIELDS = {"ACTIVE", "renderingSolid"};
    private static final String[] TIMER_FIELDS = {"frameTimeCounter", "lastFrameTime", "lastStartTime"};
    private static final String[] COUNTER_FIELDS = {"count"};

    private final Object manager;
    private final Field managerPipeline;
    private final Object previousPipeline;
    private final LevelRenderer renderer;
    private final Field rendererPipeline;
    private final Object previousRendererPipeline;
    private final Object renderBuffers;
    private final Minecraft mc;
    private final boolean smartCull;
    private final SavedFields captured;
    private final SavedFields shadow;
    private final SavedFields hand;
    private final SavedFields counter;
    private final SavedFields timer;
    private SavedFields pipeline;
    private final Settings mainSettings;
    private final Object mainFallback;
    private ShaderCompat.PipelineState boundState;

    static IrisLaneState capture(LevelRenderer renderer, Minecraft mc) {
        Object manager = ShaderCompat.manager();
        return manager == null ? null : new IrisLaneState(manager, renderer, mc);
    }

    private IrisLaneState(Object manager, LevelRenderer renderer, Minecraft mc) {
        this.manager = manager;
        this.renderer = renderer;
        this.mc = mc;
        smartCull = mc.smartCull;
        managerPipeline = ShaderCompat.member(manager.getClass(), "pipeline");
        previousPipeline = ShaderCompat.read(managerPipeline, manager);
        rendererPipeline = ShaderCompat.member(LevelRenderer.class, "pipeline");
        previousRendererPipeline = ShaderCompat.read(rendererPipeline, renderer);
        renderBuffers = ShaderCompat.invoke(renderer, "getRenderBuffers");
        captured = SavedFields.instance(IrisClasses.CAPTURED, "INSTANCE", CAPTURED_FIELDS);
        shadow = new SavedFields(IrisClasses.SHADOW, null, SHADOW_FIELDS);
        hand = SavedFields.instance(IrisClasses.HAND, "INSTANCE", HAND_FIELDS);
        counter = SavedFields.instance(IrisClasses.TIME, "COUNTER", COUNTER_FIELDS);
        timer = SavedFields.instance(IrisClasses.TIME, "TIMER", TIMER_FIELDS);
        mainSettings = renderer != mc.levelRenderer ? new Settings() : null;
        mainFallback = mainSettings == null ? null : ShaderCompat.read(IrisClasses.FALLBACK, null);
    }

    void bindPipeline(Object bound) {
        restoreTime();
        pipeline = bound == null ? null : new SavedFields(bound.getClass(), bound, PIPELINE_FLAGS);
        if (mainSettings != null) {
            boundState = ShaderCompat.state(bound);
            if (boundState != null && boundState.settings != null) {
                boundState.settings.restore();
            }
        }
    }

    void restoreTime() {
        counter.restore();
        timer.restore();
    }

    void restoreCloudTime() {
        captured.restore("cloudTime");
    }

    void restore(boolean rendered) {
        try {
            if (!rendered) {
                restoreRenderBuffers();
                ShaderCompat.invokeStatic(IrisClasses.UNIFORMS, "clearActiveUniforms");
                ShaderCompat.invokeStatic(IrisClasses.SAMPLERS, "clearActiveSamplers");
                GlStateManager._glUseProgram(0);
            }
        } finally {
            if (mainSettings != null) {
                if (boundState != null) {
                    if (boundState.settings == null) {
                        boundState.settings = new Settings();
                    } else {
                        boundState.settings.capture();
                    }
                }
                mainSettings.restore();
                ShaderCompat.write(IrisClasses.FALLBACK, null, mainFallback);
            }
            if (pipeline != null) {
                pipeline.restore();
            }
            ShaderCompat.write(rendererPipeline, renderer, previousRendererPipeline);
            ShaderCompat.write(managerPipeline, manager, previousPipeline);
            captured.restore();
            shadow.restore();
            hand.restore();
            restoreTime();
            mc.smartCull = smartCull;
        }
    }

    private void restoreRenderBuffers() {
        if (renderBuffers == null || renderBuffers == ShaderCompat.invoke(renderer, "getRenderBuffers")) {
            return;
        }
        if (IrisClasses.SET_RENDER_BUFFERS != null) {
            try {
                IrisClasses.SET_RENDER_BUFFERS.invoke(renderer, renderBuffers);
            } catch (InvocationTargetException e) {
                FatalErrors.rethrowIfFatal(e.getCause());
            } catch (IllegalAccessException | IllegalArgumentException ignored) {
                // Optional Iris accessor.
            }
        }
    }

    private static final class IrisClasses {
        static final Class<?> CAPTURED = ShaderCompat.irisClass("uniforms.CapturedRenderingState");
        static final Class<?> SHADOW = ShaderCompat.irisClass("shadows.ShadowRenderer");
        static final Class<?> HAND = ShaderCompat.irisClass("pathways.HandRenderer");
        static final Class<?> TIME = ShaderCompat.irisClass("uniforms.SystemTimeUniforms");
        static final Class<?> UNIFORMS = ShaderCompat.irisClass("gl.program.ProgramUniforms");
        static final Class<?> SAMPLERS = ShaderCompat.irisClass("gl.program.ProgramSamplers");
        static final Field FALLBACK = ShaderCompat.member(ShaderCompat.irisClass("Iris"), "fallback");
        static final Method SET_RENDER_BUFFERS = renderBuffersSetter();

        private static Method renderBuffersSetter() {
            try {
                return LevelRenderer.class.getMethod("setRenderBuffers", RenderBuffers.class);
            } catch (NoSuchMethodException | LinkageError ignored) {
                return null;
            }
        }
    }

    /** Iris keeps dimension-dependent block mappings and render flags in a singleton. */
    static final class Settings {
        private static final Class<?> TYPE = ShaderCompat.irisClass("shaderpack.materialmap.WorldRenderingSettings");
        private static final String[] FIELDS = {"reloadRequired", "blockStateIds", "blockTypeIds", "entityIds", "itemIds",
                "ambientOcclusionLevel", "disableDirectionalShading", "hasVillagerConversionId", "useSeparateAo",
                "useExtendedVertexFormat", "separateEntityDraws", "voxelizeLightBlocks"};
        private final SavedFields saved = SavedFields.instance(TYPE, "INSTANCE", FIELDS);

        void capture() {
            saved.capture();
        }

        void restore() {
            saved.restore();
        }
    }

    private static final class SavedFields {
        private final Class<?> type;
        private final Object owner;
        private final Field[] fields;
        private final Object[] values;

        static SavedFields instance(Class<?> type, String singleton, String[] names) {
            Object owner = ShaderCompat.staticField(type, singleton);
            return new SavedFields(owner == null ? null : owner.getClass(), owner, names);
        }

        SavedFields(Class<?> type, Object owner, String[] names) {
            this.type = type;
            this.owner = owner;
            fields = new Field[names.length];
            values = new Object[names.length];
            for (int i = 0; i < names.length; i++) {
                fields[i] = ShaderCompat.member(type, names[i]);
            }
            capture();
        }

        void capture() {
            for (int i = 0; i < fields.length; i++) {
                values[i] = ShaderCompat.read(fields[i], owner);
            }
        }

        void restore(String name) {
            Field field = ShaderCompat.member(type, name);
            for (int i = 0; i < fields.length; i++) {
                if (field != null && fields[i] == field) {
                    ShaderCompat.write(field, owner, values[i]);
                    return;
                }
            }
        }

        void restore() {
            for (int i = 0; i < fields.length; i++) {
                ShaderCompat.write(fields[i], owner, values[i]);
            }
        }
    }
}
