package com.immersivecinematics.immersive_cinematics.client.lane;

import com.immersivecinematics.immersive_cinematics.Config;
import com.immersivecinematics.immersive_cinematics.util.FatalErrors;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.logging.LogUtils;
import org.joml.Vector3d;
import org.joml.Vector4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.slf4j.Logger;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Optional Iris/Oculus state, keyed by the actual pipeline instance returned by the loader. */
public final class ShaderCompat {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Map<Object, PipelineState> PIPELINES = new IdentityHashMap<>();
    private static final Class<?> IRIS = irisClass("Iris");
    private static final Class<?> CAPTURED_RENDERING_STATE = irisClass("uniforms.CapturedRenderingState");
    private static final Vector4f BLACK = new Vector4f();
    static final Vector4f WHITE = new Vector4f(1.0F);

    private static final ClassValue<Members> MEMBERS = new ClassValue<>() {
        @Override
        protected Members computeValue(Class<?> type) {
            return new Members(type);
        }
    };

    /** 仅用于「Iris 版本字段不可用，退回旧缓存交接」的一次性告警。 */
    private static boolean laneDepthFallbackWarned;

    private ShaderCompat() {
    }

    static boolean isPresent() {
        return IRIS != null;
    }

    static Object manager() {
        return invokeStatic(IRIS, "getPipelineManager");
    }

    static PipelineState activePipeline() {
        return PIPELINES.get(invoke(manager(), "getPipelineNullable"));
    }

    static PipelineState state(Object pipeline) {
        return PIPELINES.get(pipeline);
    }

    static void registerPipeline(Object pipeline, ViewStateCapture.Uniforms uniforms) {
        Object renderTargets = field(pipeline, "renderTargets");
        if (renderTargets != null) {
            PipelineState state = new PipelineState(pipeline, renderTargets, uniforms);
            PIPELINES.put(pipeline, state);
            if (Config.debugLogging) {
                LOGGER.info("[shader-compat] created pipeline={} colortex={} shadowcolor={} centerDepth={}",
                        System.identityHashCode(pipeline), state.colors.size(), state.shadows.size(), state.centerDepth != null);
            }
        }
    }

    public static void destroyPipeline(Object pipeline) {
        PipelineState state = PIPELINES.remove(pipeline);
        if (state != null) {
            state.history.close();
            if (PIPELINES.isEmpty()) {
                ColorHistoryCapture.deleteFramebuffers();
            }
        }
        // A new pipeline re-creates Iris's framebuffers; give every lane a fresh render attempt.
        LaneRenderer.INSTANCE.resetFailures();
    }

    static void releaseView(String view) {
        for (PipelineState state : PIPELINES.values()) {
            state.uniforms.release(view);
            state.history.release(view);
        }
    }

    static final class PipelineState {
        final Targets colors;
        final Targets shadows;
        final Buffer centerDepth;
        final boolean earlyShadowCompute;
        final boolean shadowClearsEachPass;
        final ViewStateCapture.Uniforms uniforms;
        final ColorHistoryCapture history = new ColorHistoryCapture();
        String residentView;
        IrisLaneState.Settings settings;

        PipelineState(Object pipeline, Object renderTargets, ViewStateCapture.Uniforms uniforms) {
            Object shadowTargets = field(pipeline, "shadowRenderTargets");
            colors = new Targets(renderTargets, field(renderTargets, "targetSettingsMap"), false);
            Object shadowDirectives = field(pipeline, "shadowDirectives");
            shadows = new Targets(shadowTargets, invoke(shadowDirectives, "getColorSamplingSettings"), true);
            Object shadowEnabled = invoke(shadowDirectives, "isShadowEnabled");
            shadowClearsEachPass = !(shadowEnabled instanceof Enum<?> value && value.name().equals("FALSE"));
            earlyShadowCompute = shadowClearsEachPass && hasPrograms(field(pipeline, "shadowComputes"));
            int depth = intValue(field(field(pipeline, "centerDepthSampler"), "altTexture"));
            centerDepth = depth > 0 ? new Buffer(null, depth, 0,
                    new Format(GL30.GL_R32F, GL11.GL_RED, GL11.GL_FLOAT), false,
                    new Vector4f(Float.NaN, 0.0F, 0.0F, 0.0F), false) : null;
            this.uniforms = uniforms;
        }

        private static boolean hasPrograms(Object programs) {
            if (programs instanceof Object[] array) {
                for (Object program : array) {
                    if (program != null) {
                        return true;
                    }
                }
            }
            return false;
        }
    }

    /** Iris allocates targets lazily and resizes them in place. Keep the array, never create a target to inspect it. */
    static final class Targets {
        private final Object owner;
        private final Object[] live;
        private final Buffer[] buffers;
        private final Map<?, ?> declarations;
        private final boolean shadow;
        /**
         * The one hand-off Oculus's single-valued depth cache can still be describing.
         * A target switch means the cache now belongs to another target, regardless of a version
         * or texture-name coincidence.
         */
        private RenderTarget handoffTarget;
        private int handoffVersion;
        private int handoffDepth;
        /**
         * Set only after the begin that should consume the request reached the resize/re-attach
         * point. A begin that aborted mid-way leaves it false so the next begin forces Oculus again.
         */
        private boolean handoffConfirmed;

        Targets(Object owner, Object declarations, boolean shadow) {
            this.owner = owner;
            live = field(owner, "targets") instanceof Object[] targets ? targets : null;
            buffers = new Buffer[live == null ? 0 : live.length];
            this.declarations = declarations instanceof Map<?, ?> map ? map : Map.of();
            this.shadow = shadow;
        }

        int size() {
            return buffers.length;
        }

        boolean fullClearRequired() {
            return Boolean.TRUE.equals(invoke(owner, "isFullClearRequired"));
        }

        boolean willResize(int width, int height) {
            return owner != null && (intValue(field(owner, "cachedWidth")) != width
                    || intValue(field(owner, "cachedHeight")) != height);
        }

        /**
         * Makes Oculus re-attach {@code target}'s depth through its own bookkeeping
         * ({@code resizeIfNeeded} compares {@code iris$depthBufferVersion}, then updates
         * {@code currentDepthTexture} and every owned framebuffer).
         *
         * <p>Iris only re-attaches when the target's real version differs from
         * {@code cachedDepthBufferVersion}. Main and the shared lane FBO unfortunately both start
         * at version 0, so on the first lane pass (and after a resize that lands on the same
         * number) the versions can be equal and the lane silently keeps the main depth texture.
         * Bumping the target's own version is the supported hand-off; never rewrite Iris's cache
         * here, because that would claim {@code currentDepthTexture} was replaced while it was not.
         *
         * <p>{@code currentDepthTexture}/{@code cachedDepthBufferVersion} are written before
         * Oculus walks its owned framebuffers, and GL may reuse a deleted depth texture's name.
         * They therefore cannot prove that a framebuffer is actually attached. A hand-off is
         * trusted only while it is the most recent one AND {@link #confirmDepthHandoff()} observed
         * its version consumed after the resize/re-attach point. Anything else (another lane, a
         * begin that aborted mid-way, a version collision, a resized texture) forces another
         * version change so the next begin lets Oculus re-attach the main depth itself.
         */
        void ensureDepthHandoff(RenderTarget target) {
            Field cacheField = member(owner == null ? null : owner.getClass(), "cachedDepthBufferVersion");
            if (cacheField == null || target == null) {
                return;
            }
            int cached = intValue(read(cacheField, owner));
            Field versionField = member(target.getClass(), "iris$depthBufferVersion");
            int version = versionField != null ? intValue(read(versionField, target))
                    : intValue(invoke(target, "iris$getDepthBufferVersion"));
            int depth = target.getDepthTextureId();
            int current = intValue(field(owner, "currentDepthTexture"));
            if (handoffConfirmed && handoffTarget == target && handoffVersion == version
                    && handoffDepth == depth && cached == version && current == depth) {
                // The begin that consumed this exact hand-off completed and no other target has
                // used the shared depth cache since; a stable main pass must not force a re-attach.
                // A matching texture ID is only a necessary condition here, never the proof: the
                // last hand-off and its confirmation above are what make the attachment trustworthy.
                return;
            }
            handoffConfirmed = false;
            if (version != cached) {
                recordHandoff(target, version, depth);
                return; // Iris's resizeIfNeeded sees the version change and re-attaches by itself.
            }
            int next = version == Integer.MAX_VALUE ? version - 1 : version + 1;
            if (versionField != null) {
                write(versionField, target, next);
                if (intValue(read(versionField, target)) == next) {
                    recordHandoff(target, next, depth);
                    return; // Version changed: Oculus re-attaches it in beginLevelRendering.
                }
            }
            // Iris build without the MixinRenderTarget version field (or an inaccessible one):
            // keep the legacy cache hand-off so main<->lane depth still gets re-attached.
            if (!laneDepthFallbackWarned) {
                laneDepthFallbackWarned = true;
                LOGGER.warn("[shader-compat] iris$depthBufferVersion 不可用，退回 cachedDepthBufferVersion 交接"
                        + "（lane 深度重挂由缓存版本差触发；语义由缓存字段承担）");
            }
            write(cacheField, owner, version ^ 1);
            recordHandoff(target, version, depth);
        }

        private void recordHandoff(RenderTarget target, int version, int depth) {
            handoffTarget = target;
            handoffVersion = version;
            handoffDepth = depth;
            handoffConfirmed = false;
        }

        /**
         * Marks the pending hand-off consumed after Oculus passed its resize/re-attach point.
         * If the begin aborted before that point the request stays unconfirmed, so the next begin
         * forces a fresh version change instead of trusting a cache that was updated before the
         * failure (or a texture ID that GL reused).
         */
        void confirmDepthHandoff() {
            if (handoffTarget == null || handoffConfirmed) {
                return;
            }
            Field cacheField = member(owner == null ? null : owner.getClass(), "cachedDepthBufferVersion");
            if (cacheField != null && intValue(read(cacheField, owner)) == handoffVersion
                    && intValue(field(owner, "currentDepthTexture")) == handoffDepth) {
                handoffConfirmed = true;
            }
        }

        /** Compact depth hand-off state for one-shot lane failure diagnostics. */
        String depthState(RenderTarget target) {
            if (owner == null || target == null) {
                return "irisDepth=n/a";
            }
            Object version = read(member(target.getClass(), "iris$depthBufferVersion"), target);
            return "irisDepth currentTex=" + intValue(field(owner, "currentDepthTexture"))
                    + " cachedVer=" + intValue(field(owner, "cachedDepthBufferVersion"))
                    + " targetDepthTex=" + target.getDepthTextureId()
                    + " targetVer=" + (version instanceof Number number ? number.intValue() : -1);
        }

        Buffer get(int index) {
            Object target = live[index];
            Buffer cached = buffers[index];
            if (target == null || (cached != null && cached.target == target)) {
                return target == null ? null : cached;
            }
            Object internalFormat = invoke(target, "getInternalFormat");
            int internal = intValue(invoke(internalFormat, "getGlFormat"));
            int external = intValue(invoke(invoke(internalFormat, "getPixelFormat"), "getGlFormat"));
            int main = intValue(invoke(target, "getMainTexture"));
            int alt = intValue(invoke(target, "getAltTexture"));
            if (internal == 0 || external == 0 || main <= 0 || alt <= 0) {
                return null;
            }
            String formatName = internalFormat instanceof Enum<?> value ? value.name() : "";
            int type = formatName.endsWith("UI") ? GL11.GL_UNSIGNED_INT
                    : formatName.endsWith("I") ? GL11.GL_INT : GL11.GL_FLOAT;
            Object settings = declarations.get(index);
            boolean clears;
            boolean mipmaps = false;
            Vector4f clear;
            if (shadow) {
                clears = ShadowColorClear.clears(owner, index, settings);
                clear = ShadowColorClear.initialColor(settings);
                mipmaps = Boolean.TRUE.equals(invoke(settings, "getMipmap")) && type == GL11.GL_FLOAT;
            } else {
                clears = Boolean.TRUE.equals(invoke(settings, "shouldClear"));
                Object custom = invoke(settings, "getClearColor");
                Object value = custom instanceof Optional<?> optional ? optional.orElse(null) : null;
                // null means Iris's fog-color default for colortex0.
                clear = value instanceof Vector4f color ? color : index == 0 ? null : index == 1 ? WHITE : BLACK;
            }
            Buffer buffer = new Buffer(target, main, alt, new Format(internal, external, type), clears, clear, mipmaps);
            buffers[index] = buffer;
            return buffer;
        }
    }

    record Buffer(Object target, int main, int alt, Format format, boolean clears, Vector4f clearColor, boolean mipmaps) {
        int width() {
            return target == null ? 1 : intValue(field(target, "width"));
        }

        int height() {
            return target == null ? 1 : intValue(field(target, "height"));
        }
    }

    record Format(int internal, int external, int type) {
    }

    static Vector4f fogClearColor() {
        Object captured = staticField(CAPTURED_RENDERING_STATE, "INSTANCE");
        Object fog = invoke(captured, "getFogColor");
        return fog instanceof Vector3d color ? new Vector4f((float) color.x, (float) color.y, (float) color.z, 1.0F) : BLACK;
    }

    static Class<?> irisClass(String name) {
        for (String prefix : new String[]{"net.irisshaders.iris.", "net.coderbot.iris."}) {
            try {
                return Class.forName(prefix + name, false, ShaderCompat.class.getClassLoader());
            } catch (ClassNotFoundException | LinkageError ignored) {
                // Optional dependency.
            }
        }
        return null;
    }

    static int intValue(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    static Object field(Object owner, String name) {
        return owner == null ? null : read(member(owner.getClass(), name), owner);
    }

    static Object staticField(Class<?> owner, String name) {
        return read(member(owner, name), null);
    }

    static Field member(Class<?> type, String name) {
        if (type == null) {
            return null;
        }
        Members members = MEMBERS.get(type);
        return members.fields.computeIfAbsent(name, members::findField).orElse(null);
    }

    static Object read(Field field, Object owner) {
        if (field != null && (owner != null || Modifier.isStatic(field.getModifiers()))) {
            try {
                return field.get(owner);
            } catch (IllegalAccessException | IllegalArgumentException ignored) {
                // Optional field.
            }
        }
        return null;
    }

    static void write(Field field, Object owner, Object value) {
        if (field != null && (owner != null || Modifier.isStatic(field.getModifiers()))) {
            try {
                field.set(owner, value);
            } catch (IllegalAccessException | IllegalArgumentException ignored) {
                // Optional field.
            }
        }
    }

    static Object invoke(Object owner, String name) {
        return owner == null ? null : invoke(owner.getClass(), owner, name);
    }

    static Object invokeStatic(Class<?> owner, String name) {
        return invoke(owner, null, name);
    }

    private static Object invoke(Class<?> type, Object owner, String name) {
        if (type == null) {
            return null;
        }
        Members members = MEMBERS.get(type);
        Method method = members.methods.computeIfAbsent(name, members::findMethod).orElse(null);
        if (method != null && (owner != null || Modifier.isStatic(method.getModifiers()))) {
            try {
                return method.invoke(owner);
            } catch (InvocationTargetException e) {
                FatalErrors.rethrowIfFatal(e.getCause());
            } catch (IllegalAccessException | IllegalArgumentException | LinkageError ignored) {
                // Optional method.
            }
        }
        return null;
    }

    private static final class Members {
        final Class<?> owner;
        final Map<String, Optional<Field>> fields = new ConcurrentHashMap<>();
        final Map<String, Optional<Method>> methods = new ConcurrentHashMap<>();

        Members(Class<?> owner) {
            this.owner = owner;
        }

        Optional<Field> findField(String name) {
            for (Class<?> type = owner; type != null; type = type.getSuperclass()) {
                try {
                    Field field = type.getDeclaredField(name);
                    return field.trySetAccessible() ? Optional.of(field) : Optional.empty();
                } catch (NoSuchFieldException ignored) {
                    // Continue through subclasses of optional classes.
                } catch (SecurityException | LinkageError ignored) {
                    break;
                }
            }
            return Optional.empty();
        }

        Optional<Method> findMethod(String name) {
            try {
                return Optional.of(owner.getMethod(name));
            } catch (NoSuchMethodException | SecurityException | LinkageError ignored) {
                return Optional.empty();
            }
        }
    }
}
