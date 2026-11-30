package com.immersivecinematics.immersive_cinematics.client.lane;

import org.joml.Matrix4f;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Associates constructor captures with the pipeline factory call that owns them. */
public final class ViewStateCapture {

    private static final ThreadLocal<Uniforms> CONSTRUCTING = new ThreadLocal<>();
    private static final String[] TRACKER_FIELDS = {
            "currentCameraPosition", "previousCameraPosition", "currentCameraPositionUnshifted",
            "previousCameraPositionUnshifted", "shift"
    };

    private ViewStateCapture() {
    }

    public static <D, P> P createPipeline(Function<D, P> factory, D dimension) {
        Uniforms enclosing = CONSTRUCTING.get();
        Uniforms uniforms = new Uniforms();
        CONSTRUCTING.set(uniforms);
        try {
            // PipelineManager resets the clock before invoking this factory for a new dimension.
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
        private final List<Object> trackers = new ArrayList<>(1);
        private final List<Object> previous = new ArrayList<>(3);
        private final Map<String, SavedView> views = new HashMap<>();
        private SavedView initial;

        void save(String view) {
            transfer(views.computeIfAbsent(view, key -> new SavedView(trackers.size(), previous.size())), false);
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
            for (int i = 0; i < trackers.size(); i++) {
                Object tracker = trackers.get(i);
                for (int j = 0; j < TRACKER_FIELDS.length; j++) {
                    if (ShaderCompat.field(tracker, TRACKER_FIELDS[j]) instanceof Vector3d live) {
                        Vector3d copy = saved.positions[i * TRACKER_FIELDS.length + j];
                        // shift is final in Iris. Keep the object and restore its coordinates.
                        if (restore) {
                            live.set(copy);
                        } else {
                            copy.set(live);
                        }
                    }
                }
            }
            for (int i = 0; i < previous.size(); i++) {
                if (ShaderCompat.field(previous.get(i), "previous") instanceof Matrix4f live) {
                    Matrix4f copy = saved.matrices[i];
                    if (restore) {
                        live.set(copy);
                    } else {
                        copy.set(live);
                    }
                }
            }
        }
    }

    private static final class SavedView {
        final Vector3d[] positions;
        final Matrix4f[] matrices;

        SavedView(int trackers, int previous) {
            positions = new Vector3d[trackers * TRACKER_FIELDS.length];
            matrices = new Matrix4f[previous];
            for (int i = 0; i < positions.length; i++) {
                positions[i] = new Vector3d();
            }
            for (int i = 0; i < matrices.length; i++) {
                matrices[i] = new Matrix4f();
            }
        }
    }
}
