package com.immersivecinematics.immersive_cinematics.client.lane;

import org.lwjgl.util.vector.Vector4f;

/**
 * 1.12.2 无 Iris / Oculus 光影运行时：阴影颜色清屏逻辑简化为安全 no-op，保留原接口供诊断 / 兼容调用。
 */
final class ShadowColorClear {

    private ShadowColorClear() {
    }

    static boolean clears(Object shadowTargets, int index, Object settings) {
        return false;
    }

    static Vector4f initialColor(Object settings) {
        return ShaderCompat.WHITE;
    }
}
