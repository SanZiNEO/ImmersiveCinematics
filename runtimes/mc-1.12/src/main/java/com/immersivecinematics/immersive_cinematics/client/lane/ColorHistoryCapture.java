package com.immersivecinematics.immersive_cinematics.client.lane;

/**
 * 一条光影管线独占的 GPU 颜色历史（colortex / shadowcolor / center depth 快照）。
 *
 * <p>1.12.2 适配：1.12 没有 Iris 光影运行时，也没有 colortex / shadowcolor 多帧历史需要保存与恢复。
 * 保留 {@code ShaderCompat} 调用的同名接口，全部为安全 no-op：不分配纹理、不建 FBO、不改任何 GL 状态；
 * {@link #restoreMain} 恒返回 {@code false}（没有历史被恢复）。</p>
 */
final class ColorHistoryCapture {

    /** 无光影历史可保存：no-op。 */
    void save(ShaderCompat.PipelineState state, String view) {
    }

    /** 无光影历史可恢复：no-op。 */
    void restoreBeforeClears(ShaderCompat.PipelineState state, String view, boolean fullShadowClear) {
    }

    /** 无光影阴影历史可恢复：no-op。 */
    void restoreAfterFullShadowClear(ShaderCompat.PipelineState state, String view) {
    }

    /** 无光影颜色历史可恢复：no-op。 */
    void restoreAfterColorClear(ShaderCompat.PipelineState state, String view, boolean fullClear) {
    }

    /**
     * 无光影历史：没有主画面历史可恢复，恒返回 {@code false}。
     *
     * @return 恒为 {@code false}
     */
    boolean restoreMain(ShaderCompat.PipelineState state) {
        return false;
    }

    /** 释放某视角的历史：无光影历史，no-op。 */
    void release(String view) {
    }

    /** 释放全部历史：无光影历史，no-op。 */
    void close() {
    }

    /** 删除共享暂存 FBO：无光影 FBO，no-op。 */
    static void deleteFramebuffers() {
    }
}
