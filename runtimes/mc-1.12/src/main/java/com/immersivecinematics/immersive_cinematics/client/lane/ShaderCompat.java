package com.immersivecinematics.immersive_cinematics.client.lane;

import com.immersivecinematics.immersive_cinematics.Config;
import com.immersivecinematics.immersive_cinematics.util.FatalErrors;
import org.lwjgl.util.vector.Vector3f;
import org.lwjgl.util.vector.Vector4f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 1.12.2 无 Iris / Oculus 光影运行时：本类保留 1.21.1 的接口形状，实际逻辑全部为无光影安全 no-op。
 * 仅保留反射辅助方法供跨版本调用方（ViewScope / ViewStateCapture / 诊断）编译与降级使用。
 */
public final class ShaderCompat {

    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/ShaderCompat");
    private static final Map<Object, PipelineState> PIPELINES = new IdentityHashMap<>();
    private static final Class<?> IRIS = irisClass("Iris");
    private static final Class<?> CAPTURED_RENDERING_STATE = irisClass("uniforms.CapturedRenderingState");
    private static final Vector4f BLACK = new Vector4f(0.0F, 0.0F, 0.0F, 0.0F);
    static final Vector4f WHITE = new Vector4f(1.0F, 1.0F, 1.0F, 1.0F);

    private static final ClassValue<Members> MEMBERS = new ClassValue<Members>() {
        @Override
        protected Members computeValue(Class<?> type) {
            return new Members(type);
        }
    };

    /** 仅用于「Iris 版本字段不可用，退回旧缓存交接」的一次性告警（1.12 无 Iris，保留字段兼容）。 */
    private static boolean laneDepthFallbackWarned;

    private ShaderCompat() {
    }

    static boolean isPresent() {
        return false;
    }

    static Object manager() {
        return null;
    }

    static PipelineState activePipeline() {
        return null;
    }

    static PipelineState state(Object pipeline) {
        return null;
    }

    static void registerPipeline(Object pipeline, ViewStateCapture.Uniforms uniforms) {
        // 1.12.2 无 Iris：不注册 pipeline 状态
    }

    public static void destroyPipeline(Object pipeline) {
        // 1.12.2 无 Iris：仅解除 lane 失败熔断（与 1.21 版本同义）
        LaneRenderer.INSTANCE.resetFailures();
    }

    static void releaseView(String view) {
        // 1.12.2 无 Iris：无视角历史可释放
    }

    /** Iris pipeline 状态占位：1.12.2 恒为空壳，不持有任何 GL 资源。 */
    static final class PipelineState {
        String residentView;

        PipelineState() {
        }
    }

    static Vector4f fogClearColor() {
        Object captured = staticField(CAPTURED_RENDERING_STATE, "INSTANCE");
        Object fog = invoke(captured, "getFogColor");
        if (fog instanceof Vector3f) {
            Vector3f color = (Vector3f) fog;
            return new Vector4f(color.x, color.y, color.z, 1.0F);
        }
        return new Vector4f(BLACK.x, BLACK.y, BLACK.z, BLACK.w);
    }

    static Class<?> irisClass(String name) {
        // 1.12.2 无 Iris / Oculus：不加载任何光影类
        return null;
    }

    static int intValue(Object value) {
        return value instanceof Number ? ((Number) value).intValue() : 0;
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
        Field found = members.fields.get(name);
        if (found == null) {
            found = members.findField(name);
            members.fields.put(name, found);
        }
        return found;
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
        Method method = members.methods.get(name);
        if (method == null) {
            method = members.findMethod(name);
            members.methods.put(name, method);
        }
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
        final Map<String, Field> fields = new ConcurrentHashMap<>();
        final Map<String, Method> methods = new ConcurrentHashMap<>();

        Members(Class<?> owner) {
            this.owner = owner;
        }

        Field findField(String name) {
            for (Class<?> type = owner; type != null; type = type.getSuperclass()) {
                try {
                    Field field = type.getDeclaredField(name);
                    if (!field.isAccessible()) {
                        field.setAccessible(true);
                    }
                    return field;
                } catch (NoSuchFieldException ignored) {
                    // Continue through subclasses of optional classes.
                } catch (SecurityException | LinkageError ignored) {
                    break;
                }
            }
            return null;
        }

        Method findMethod(String name) {
            try {
                Method method = owner.getMethod(name);
                if (!method.isAccessible()) {
                    method.setAccessible(true);
                }
                return method;
            } catch (NoSuchMethodException | SecurityException | LinkageError ignored) {
                return null;
            }
        }
    }
}
