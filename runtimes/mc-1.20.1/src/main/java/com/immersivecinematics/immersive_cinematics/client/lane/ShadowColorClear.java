package com.immersivecinematics.immersive_cinematics.client.lane;

import org.joml.Vector4f;

import java.util.Collection;

/** Per-attachment shadow clear rules. Iris performs the scheduled clears, and a new view uses the same defaults. */
final class ShadowColorClear {

    private ShadowColorClear() {
    }

    static boolean clears(Object shadowTargets, int index, Object settings) {
        Object declared = ShaderCompat.invoke(settings, "getClear");
        if (declared instanceof Boolean clear) {
            return clear;
        }
        Object buffers = ShaderCompat.invoke(shadowTargets, "getBuffersToBeCleared");
        return buffers instanceof Collection<?> collection && collection.contains(index);
    }

    static Vector4f initialColor(Object settings) {
        Object declared = ShaderCompat.invoke(settings, "getClearColor");
        return declared instanceof Vector4f color ? color : ShaderCompat.WHITE;
    }
}
