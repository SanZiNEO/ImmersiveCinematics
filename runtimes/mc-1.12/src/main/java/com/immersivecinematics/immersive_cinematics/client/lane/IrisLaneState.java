package com.immersivecinematics.immersive_cinematics.client.lane;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderGlobal;

/**
 * Iris 在 RETURN 时复位的光影状态；lane 渲染即使异常退出也必须还原。
 *
 * <p>1.12.2 适配：1.12 没有 Iris 光影运行时，{@link #capture} 恒返回 {@code null}（调用方据此判定
 * 「本环境无光影状态需要捕获 / 还原」），其余方法保留原接口并做安全 no-op，不读写任何反射字段与 GL 状态。</p>
 */
final class IrisLaneState {

    private IrisLaneState() {
    }

    /**
     * 1.12.2 无 Iris：恒返回 {@code null}，表示没有可捕获 / 还原的光影管线状态。
     *
     * @param renderer 1.12 的世界渲染器（{@code LevelRenderer} 对应物 {@link RenderGlobal}）
     * @param mc       客户端实例
     * @return 恒为 {@code null}
     */
    static IrisLaneState capture(RenderGlobal renderer, Minecraft mc) {
        return null;
    }

    /** 无光影管线：no-op。 */
    void bindPipeline(Object bound) {
    }

    /** 无光影计时器：no-op。 */
    void restoreTime() {
    }

    /** 无光影云时间：no-op。 */
    void restoreCloudTime() {
    }

    /** 无光影状态：no-op。 */
    void restore(boolean rendered) {
    }

    /** 1.12.2 无光影世界渲染设置单例：保留类型与 capture / restore 接口的安全 no-op。 */
    static final class Settings {

        void capture() {
        }

        void restore() {
        }
    }
}
