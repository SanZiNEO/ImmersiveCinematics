package com.immersivecinematics.immersive_cinematics.media.capture;

import com.immersivecinematics.immersive_cinematics.api.editor.EditorFrameSource;

/**
 * 捕获中心的 GPU 出口：把 {@link CaptureHub} 的固定 FBO 纹理以租约形式借给编辑器，不复制纹理、
 * 不做 CPU 读回。
 *
 * <p>线程边界：{@link #acquire()}、{@link EditorFrameSource.Lease#release()} 与所有租约访问器都只允许在渲染线程调用。
 * 捕获中心负责发布纹理；本类只保存最近一帧的元数据，不持有任何 GL 资源，也不删除纹理。</p>
 *
 * <p>租约语义（冻结的 {@link EditorFrameSource} 签名下的实时视图，不是快照）：
 * <ul>
 *   <li>界面在打开时 {@link #acquire()} 一次并持有到关闭；活动租约数就是捕获需求，
 *       关闭后归零，捕获中心恢复按需语义。</li>
 *   <li>访问器每帧反映当前已发布的帧，调用方必须每帧重读，不得缓存 {@code textureId}/{@code width}。</li>
 *   <li>{@code textureId() == 0} 表示暂无画面（首次捕获前、规格重建中、捕获失败）。界面画占位，
 *       不得继续使用旧纹理名。</li>
 *   <li>{@code generation()} 是格式身份代数：捕获目标每次重建加一，用于让消费方废弃缓存；它不是帧号，
 *       帧的新鲜度看 {@code frameNanos()}。</li>
 *   <li>重建时捕获中心先清零已发布纹理、再删旧 FBO/纹理；因此旧租约不会读到已删除的 GL 名，
 *       新帧发布后同一租约自动恢复绘制。</li>
 *   <li>释放幂等，只注销本租约；不删纹理、不关闭捕获中心，其他租约与 WebUI 的 CPU 预览不受影响。</li>
 * </ul>
 *
 * <p>方向与 alpha：FBO 纹理保持 OpenGL 自然方向（行 0 = 画面底部），因此
 * {@link EditorFrameSource.Lease#flipY()} 为 {@code true}，消费方采样时需翻转 v；捕获 blit 已把 alpha
 * 统一为 1，{@link EditorFrameSource.Lease#alphaPremultiplied()} 恒为 {@code false}。</p>
 */
final class GpuFrameSource implements EditorFrameSource {

    /**
     * 只有 GPU 租约时使用的捕获规格。
     *
     * <p>与 WebUI 预览一致取 1080p；存在 CPU 消费者规格时沿用 CPU 规格，GPU 不抢格式协商。</p>
     */
    private static final CaptureHub.CaptureSpec SPEC = new CaptureHub.CaptureSpec(1920, 1080, 60);

    private final CaptureHub hub;

    private int textureId;
    private int width;
    private int height;
    private long generation;
    private long frameNanos;
    private int activeLeases;

    GpuFrameSource(CaptureHub hub) {
        this.hub = hub;
    }

    @Override
    public Lease acquire() {
        if (hub.isClosedForFrames()) return null;
        activeLeases++;
        return new FrameLease();
    }

    /** 捕获需求：有界面持租约才请求帧（渲染线程）。 */
    boolean needsTexture() {
        return activeLeases > 0;
    }

    /** 仅 GPU 消费者时的期望规格；存在 CPU 消费者时代数协商优先用 CPU 的规格。 */
    CaptureHub.CaptureSpec textureSpec() {
        return SPEC;
    }

    /** 规格重建 / 关闭：先让所有旧租约看到无帧，再允许捕获中心删除旧 GL 资源。 */
    void onTextureFormatChanged(int width, int height, long generation) {
        this.textureId = 0;
        this.width = width;
        this.height = height;
        this.generation = generation;
        this.frameNanos = 0;
    }

    /** 本帧主画面已 blit 到捕获纹理：发布纹理名与时间（渲染线程）。 */
    void onTexture(int textureId, int width, int height, long generation, long frameNanos) {
        this.textureId = textureId;
        this.width = width;
        this.height = height;
        this.generation = generation;
        this.frameNanos = frameNanos;
    }

    /** 本帧本应捕获但失败（主 RT 无效 / 规格非法）：清掉已发布纹理，避免冻结上一帧冒充实时。 */
    void onTextureUnavailable() {
        this.textureId = 0;
        this.frameNanos = 0;
    }

    private void clearPublishedFrame() {
        textureId = 0;
        frameNanos = 0;
    }

    /** 单界面的租约；访问器读取帧源实时状态，释放后全部归零。 */
    private final class FrameLease implements Lease {

        private boolean released;

        @Override
        public int textureId() {
            return released ? 0 : textureId;
        }

        @Override
        public int width() {
            return released ? 0 : width;
        }

        @Override
        public int height() {
            return released ? 0 : height;
        }

        @Override
        public long generation() {
            return released ? 0L : generation;
        }

        @Override
        public long frameNanos() {
            return released ? 0L : frameNanos;
        }

        @Override
        public boolean flipY() {
            return !released;
        }

        @Override
        public boolean alphaPremultiplied() {
            return false;
        }

        @Override
        public void release() {
            if (released) return;
            released = true;
            if (activeLeases > 0) activeLeases--;
            if (activeLeases == 0) clearPublishedFrame();
        }
    }
}
