package com.immersivecinematics.immersive_cinematics.client.lane;

/**
 * 1.12.2 无 Iris：视角状态捕获保留接口，全部为 no-op。
 *
 * 原 1.21 版本把 pipeline 构造期的相机 tracker / previous 矩阵捕获与 pipeline 绑定；1.12 无光影
 * 运行时与其 pipeline，因此不注册任何状态，createPipeline 直接透传工厂调用。
 */
public final class ViewStateCapture {

    private static final ThreadLocal<Uniforms> CONSTRUCTING = new ThreadLocal<Uniforms>();
    private static final String[] TRACKER_FIELDS = {
            "currentCameraPosition", "previousCameraPosition", "currentCameraPositionUnshifted",
            "previousCameraPositionUnshifted", "shift"
    };

    private ViewStateCapture() {
    }

    public static <D, P> P createPipeline(java.util.function.Function<D, P> factory, D dimension) {
        Uniforms enclosing = CONSTRUCTING.get();
        Uniforms uniforms = new Uniforms();
        CONSTRUCTING.set(uniforms);
        try {
            ViewScope.restoreLaneTime();
            P pipeline = factory.apply(dimension);
            ShaderCompat.registerPipeline(pipeline, uniforms);
            return pipeline;
        } finally {
            if (enclosing == null) {
                CONSTRUCTING.remove();
            } else {
                CONSTRUCTING.set(enclosing);
            }
        }
    }

    public static void registerTracker(Object tracker) {
        Uniforms uniforms = CONSTRUCTING.get();
        if (uniforms != null) {
            uniforms.trackers.add(tracker);
        }
    }

    public static void registerPrevious(Object previous) {
        Uniforms uniforms = CONSTRUCTING.get();
        if (uniforms != null) {
            uniforms.previous.add(previous);
        }
    }

    public static void releaseView(String view) {
        if (view != null) {
            ShaderCompat.releaseView(view);
        }
    }

    static final class Uniforms {
        private final java.util.List<Object> trackers = new java.util.ArrayList<Object>(1);
        private final java.util.List<Object> previous = new java.util.ArrayList<Object>(3);
        private final java.util.Map<String, SavedView> views = new java.util.HashMap<String, SavedView>();
        private SavedView initial;

        void save(String view) {
            SavedView saved = views.get(view);
            if (saved == null) {
                saved = new SavedView(trackers.size(), previous.size());
                views.put(view, saved);
            }
            transfer(saved, false);
        }

        void restore(String view) {
            SavedView saved = views.get(view);
            if (saved == null) {
                if (initial == null) {
                    initial = new SavedView(trackers.size(), previous.size());
                }
                saved = initial;
            }
            transfer(saved, true);
        }

        void release(String view) {
            views.remove(view);
        }

        private void transfer(SavedView saved, boolean restore) {
            // 1.12 无 Iris：tracker / previous 仅作占位，不触碰任何 GL / 相机状态
            if (trackers.isEmpty() && previous.isEmpty()) {
                return;
            }
            for (int i = 0; i < trackers.size(); i++) {
                Object tracker = trackers.get(i);
                for (int j = 0; j < TRACKER_FIELDS.length; j++) {
                    Object value = ShaderCompat.field(tracker, TRACKER_FIELDS[j]);
                    if (value instanceof org.lwjgl.util.vector.Vector3f) {
                        org.lwjgl.util.vector.Vector3f live = (org.lwjgl.util.vector.Vector3f) value;
                        org.lwjgl.util.vector.Vector3f copy = saved.positions[i * TRACKER_FIELDS.length + j];
                        if (restore) {
                            live.set(copy);
                        } else {
                            copy.set(live);
                        }
                    }
                }
            }
            for (int i = 0; i < previous.size(); i++) {
                Object value = ShaderCompat.field(previous.get(i), "previous");
                if (value instanceof net.minecraft.client.renderer.Matrix4f) {
                    net.minecraft.client.renderer.Matrix4f live = (net.minecraft.client.renderer.Matrix4f) value;
                    net.minecraft.client.renderer.Matrix4f copy = saved.matrices[i];
                    if (restore) {
                        live.load(copy);
                    } else {
                        copy.load(live);
                    }
                }
            }
        }
    }

    private static final class SavedView {
        final org.lwjgl.util.vector.Vector3f[] positions;
        final net.minecraft.client.renderer.Matrix4f[] matrices;

        SavedView(int trackers, int previous) {
            positions = new org.lwjgl.util.vector.Vector3f[trackers * TRACKER_FIELDS.length];
            matrices = new net.minecraft.client.renderer.Matrix4f[previous];
            for (int i = 0; i < positions.length; i++) {
                positions[i] = new org.lwjgl.util.vector.Vector3f();
            }
            for (int i = 0; i < matrices.length; i++) {
                matrices[i] = new net.minecraft.client.renderer.Matrix4f();
            }
        }
    }
}
