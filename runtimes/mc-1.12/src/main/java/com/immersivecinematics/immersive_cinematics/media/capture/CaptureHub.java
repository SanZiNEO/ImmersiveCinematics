package com.immersivecinematics.immersive_cinematics.media.capture;

import com.immersivecinematics.immersive_cinematics.api.editor.EditorFrameSource;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.shader.Framebuffer;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * 唯一捕获入口：主 Framebuffer → 固定规格 FBO（GL_LINEAR 缩放、alpha 强制 1）→ 按需三缓冲 PBO 异步读回。
 *
 * <p>线程边界：{@link #register}、{@link #unregister}、{@link #onHudRendered}、{@link #close} 以及
 * {@link Consumer} 的全部回调都<b>必须</b>在渲染线程调用（内部直接发 GL 调用）。</p>
 *
 * <p>按需捕获：每帧先问所有消费者 {@link Consumer#needsFrame}，无人需要时零 GL 调用、零分配。
 * 规格取第一个非 null 的 {@link Consumer#captureSpec}（有 GPU 租约且没有 CPU 规格时用
 * {@link #editorFrames()} 的规格）；
 * 规格变化时重建 FBO / PBO / 缓冲池并通知所有消费者 {@link Consumer#onCaptureFormatChanged}。</p>
 *
 * <p>GPU 出口：捕获中心仍拥有 FBO 纹理。每次 blit 到捕获目标后，先向
 * {@link #editorFrames()} 发布纹理元数据，再判断是否要 CPU 读回；只有 GPU 租约时
 * 不建 PBO、不分配读回缓冲、不读像素。规格重建时纹理代数加一，已发布纹理先清成
 * {@code textureId=0} 再删旧 GL 资源（见 {@link GpuFrameSource}）。</p>
 *
 * <p>读回延迟：PBO 环有 3 个槽。第 N 帧把像素写进 {@code pbo[write]}，同时映射并交付
 * {@code pbo[(write + 1) % 3]}（即两帧之前写入的那份）；因此首两帧只写不读，稳态下每帧交付
 * 两帧前的画面。{@link CapturedFrame#ptsNanos()} 取该帧写入 PBO 的时刻。</p>
 *
 * <p>缓冲池：{@value #POOL_SIZE} 个 {@code width * height * 4} 字节数组，随 {@link CapturedFrame}
 * 交出去，引用计数归零时自动归还。池空表示下游跟不上，本帧直接丢弃并计入
 * {@link #droppedFrames()}——不阻塞渲染线程、不额外分配。</p>
 *
 * <p>异常隔离：{@link #onHudRendered} 整体兜底，任何异常只记录限频日志，绝不打断渲染帧；
 * GL 绑定状态在 finally 中恢复。</p>
 *
 * <p>1.12.2 适配：主画面取 {@link Minecraft#getFramebuffer()}（{@link Framebuffer}，取
 * {@code framebufferWidth/Height} 与 {@code framebufferObject}）；FBO 创建 / 绑定 / 删除走
 * {@link OpenGlHelper}（兼容 GL30 / ARB / EXT 回退），blit 用 LWJGL2 {@link GL30#glBlitFramebuffer}；
 * 纹理对象走 {@link GlStateManager} 以保持 1.12 渲染状态缓存一致。</p>
 */
public final class CaptureHub {

    /** 全局唯一实例。 */
    public static final CaptureHub INSTANCE = new CaptureHub();

    /**
     * 编辑器 GPU 帧源：借出捕获中心的固定纹理，不转移所有权。
     *
     * <p>返回进程内单例；调用方只在渲染线程 {@link EditorFrameSource#acquire()} / 租约
     * {@code release()}。捕获中心的开关、纹理与 {@link #close()} 仍只由主模组决定。</p>
     */
    public static EditorFrameSource editorFrames() {
        return INSTANCE.gpuFrames;
    }

    /** PBO 环槽数。 */
    private static final int PBO_COUNT = 3;

    /** 读回缓冲池容量：覆盖「两帧在 PBO 环里 + 一帧在消费者手里 + 抖动余量」。 */
    private static final int POOL_SIZE = 6;

    /** 捕获尺寸下限（像素）。 */
    private static final int MIN_SIZE = 2;

    /** 捕获尺寸上限（像素）。 */
    private static final int MAX_SIZE = 4096;

    /** 帧率上限（仅作规格参数校验）。 */
    private static final int MAX_FPS = 1000;

    /** 异常 / 非法规格日志的限频间隔。 */
    private static final long LOG_INTERVAL_MS = 5000L;

    /**
     * 捕获规格。
     *
     * @param width  宽度（像素，偶数，2..4096）
     * @param height 高度（像素，偶数，2..4096）
     * @param fps    帧率（&gt; 0）
     */
    public static final class CaptureSpec {

        private final int width;
        private final int height;
        private final int fps;

        public CaptureSpec(int width, int height, int fps) {
            this.width = width;
            this.height = height;
            this.fps = fps;
        }

        public int width() {
            return width;
        }

        public int height() {
            return height;
        }

        public int fps() {
            return fps;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof CaptureSpec)) {
                return false;
            }
            CaptureSpec other = (CaptureSpec) o;
            return width == other.width && height == other.height && fps == other.fps;
        }

        @Override
        public int hashCode() {
            int result = width;
            result = 31 * result + height;
            result = 31 * result + fps;
            return result;
        }

        @Override
        public String toString() {
            return "CaptureSpec(" + width + "x" + height + "@" + fps + ")";
        }
    }

    /** 捕获消费者。全部回调都在渲染线程执行，不得阻塞。 */
    public interface Consumer {

        /**
         * 本帧是否需要一帧画面。禁止阻塞、禁止分配。
         *
         * @param nowNanos {@link System#nanoTime()}
         */
        boolean needsFrame(long nowNanos);

        /**
         * 收到一帧。渲染线程调用，禁止阻塞。
         *
         * <p>{@code frame} 的这一份引用归消费者所有，必须 {@link CapturedFrame#release()}；
         * 需要跨线程持有时先 {@link CapturedFrame#retain()}。</p>
         *
         * @param frame 帧数据（RGBA8，行序自顶向下）
         */
        void onFrame(CapturedFrame frame);

        /** 捕获规格已重建。 */
        default void onCaptureFormatChanged(int width, int height, int fps) {
        }

        /** 本消费者期望的捕获规格；{@code null} 表示不表态。 */
        default CaptureSpec captureSpec(Minecraft mc) {
            return null;
        }

    }

    /** 消费者表：只在渲染线程增删与遍历。 */
    private final List<Consumer> consumers = new ArrayList<>();

    /** 空闲读回缓冲；归还可能来自持有帧的其他线程，故用并发容器。 */
    private final ConcurrentLinkedDeque<byte[]> pool = new ConcurrentLinkedDeque<>();

    /** PBO 名；-1 = 未创建。 */
    private final int[] pboIds = new int[PBO_COUNT];

    /** 每个 PBO 槽写入时刻（{@link System#nanoTime()}）。 */
    private final long[] slotNanos = new long[PBO_COUNT];

    /** 每个 PBO 槽是否已写入过有效数据。 */
    private final boolean[] slotValid = new boolean[PBO_COUNT];

    /** 池空导致的丢帧数（渲染线程递增，统计线程读）。 */
    private volatile long droppedFrames;

    /** 池内缓冲的期望字节数；-1 = 池正在重建，拒绝一切归还。 */
    private volatile int poolBytes = -1;

    /** 是否已 {@link #close()}。 */
    private volatile boolean closed;

    private int fboId = -1;
    private int texId = -1;

    /**
     * 捕获目标创建失败后的重试时刻（{@link System#nanoTime()}；0 = 无退避）。
     *
     * <p>失败时保持 {@code fboId = -1} 并把内部规格清 0；退避窗口内不再重建，
     * 避免逐帧创建失败、逐帧增代与逐帧通知。</p>
     */
    private long fboRetryAfterNanos;

    /** 纹理格式代数：捕获目标每次重建（含首次创建）加一；租约据此判断格式身份。 */
    private long textureGeneration;

    private int captureWidth;
    private int captureHeight;
    private int captureFps;

    /** 下一次 {@code glReadPixels} 落地的 PBO 槽。 */
    private int pboWriteIndex;

    /** 下一帧的序号；每次成功交付后自增。 */
    private long nextFrameId;

    /** 编辑器 GPU 帧源；生命周期与捕获中心相同。 */
    private final GpuFrameSource gpuFrames;

    /** 渲染线程专用的 GL 查询暂存缓冲（避免每帧分配）。 */
    private final ByteBuffer colorMaskBuffer = BufferUtils.createByteBuffer(4);
    // LWJGL BufferChecks 要求 glGetFloat 缓冲至少 16 个元素（即使只取 RGBA 4 个分量）
    private final FloatBuffer clearColorBuffer = BufferUtils.createFloatBuffer(16);

    private CaptureHub() {
        Arrays.fill(pboIds, -1);
        gpuFrames = new GpuFrameSource(this);
    }

    /** 注册消费者；重复注册忽略。 */
    public void register(Consumer consumer) {
        if (consumer == null || closed) return;
        if (!consumers.contains(consumer)) {
            consumers.add(consumer);
        }
    }

    /** 注销消费者；未注册时无操作。 */
    public void unregister(Consumer consumer) {
        if (consumer == null) return;
        consumers.remove(consumer);
    }

    /**
     * 每帧捕获入口：在 HUD 渲染完成之后调用（主 framebuffer 即最终画面）。
     *
     * <p>无人需要帧时零开销返回；其余路径的异常只记录限频日志，不打断渲染帧。</p>
     */
    public void onHudRendered(Minecraft mc) {
        if (closed) return;
        try {
            if (consumers.isEmpty() && !gpuFrames.needsTexture()) return;

            long now = System.nanoTime();

            boolean gpuNeed = gpuFrames.needsTexture();
            boolean cpuNeed = false;
            for (int i = 0; i < consumers.size(); i++) {
                Consumer c = consumers.get(i);
                try {
                    cpuNeed |= c.needsFrame(now);
                } catch (Exception e) {
                    ErrorLog.logRateLimited("Capture", "capture-needs-frame", LOG_INTERVAL_MS,
                            "消费者 needsFrame 回调异常（已跳过）：" + c.getClass().getName(), e);
                }
            }
            if (!gpuNeed && !cpuNeed) return;
            if (mc == null) {
                if (gpuNeed) gpuFrames.onTextureUnavailable();
                return;
            }

            CaptureSpec spec = null;
            {
                for (int i = 0; i < consumers.size(); i++) {
                    Consumer c = consumers.get(i);
                    CaptureSpec s;
                    try {
                        s = c.captureSpec(mc);
                    } catch (Exception e) {
                        ErrorLog.logRateLimited("Capture", "capture-spec-query", LOG_INTERVAL_MS,
                                "消费者 captureSpec 回调异常（已跳过）：" + c.getClass().getName(), e);
                        continue;
                    }
                    if (s != null) {
                        spec = s;
                        break;
                    }
                }
            }
            if (spec == null && gpuNeed) spec = gpuFrames.textureSpec();
            if (spec == null) {
                if (gpuNeed) gpuFrames.onTextureUnavailable();
                return;
            }

            int w = spec.width();
            int h = spec.height();
            int fps = spec.fps();
            if (w < MIN_SIZE || w > MAX_SIZE || h < MIN_SIZE || h > MAX_SIZE
                    || (w & 1) != 0 || (h & 1) != 0 || fps <= 0 || fps > MAX_FPS) {
                ErrorLog.logRateLimited("Capture", "capture-spec", LOG_INTERVAL_MS,
                        "非法捕获规格 " + w + "x" + h + "@" + fps + "（要求偶数尺寸 " + MIN_SIZE
                                + ".." + MAX_SIZE + "、fps 1.." + MAX_FPS + "）：本帧跳过");
                if (gpuNeed) gpuFrames.onTextureUnavailable();
                return;
            }

            if (fboId <= 0 || w != captureWidth || h != captureHeight || fps != captureFps) {
                if (fboId <= 0 && fboRetryAfterNanos != 0L && now - fboRetryAfterNanos < 0L) {
                    // 上次创建捕获目标失败后的退避窗口：不重复创建 / 增代 / 通知。
                    if (gpuNeed) gpuFrames.onTextureUnavailable();
                    return;
                }
                if (!rebuild(w, h, fps, cpuNeed)) {
                    fboRetryAfterNanos = now + LOG_INTERVAL_MS * 1_000_000L;
                    if (gpuNeed) gpuFrames.onTextureUnavailable();
                    return;
                }
            }

            captureFrame(mc, now, w, h, cpuNeed, gpuNeed);
        } catch (Exception e) {
            ErrorLog.logRateLimited("Capture", "capture-hub", LOG_INTERVAL_MS,
                    "捕获异常（本帧跳过，下一帧重试）", e);
        }
    }

    /** 当前捕获宽度；尚未捕获过时为 0。 */
    public int width() {
        return captureWidth;
    }

    /** 当前捕获高度；尚未捕获过时为 0。 */
    public int height() {
        return captureHeight;
    }

    /** 当前捕获帧率；尚未捕获过时为 0。 */
    public int fps() {
        return captureFps;
    }

    /** 因缓冲池被下游占满而丢弃的帧数。 */
    public long droppedFrames() {
        return droppedFrames;
    }

    /** 已交付给 CPU 消费者的帧总数（等于最近一帧的 frameId + 1）；渲染线程读。 */
    public long capturedFrames() {
        return nextFrameId;
    }

    /** 是否已 {@link #close()}（同包帧源据此拒绝新租约）。 */
    boolean isClosedForFrames() {
        return closed;
    }

    /** 释放 FBO / PBO / 缓冲池；幂等，可在渲染线程重复调用。 */
    public void close() {
        if (closed) return;
        closed = true;
        // 先让所有租约看到“无帧”，再删 GL 资源；租约不 pin 纹理，删除时不可能仍在绘制旧名。
        long generation = ++textureGeneration;
        gpuFrames.onTextureFormatChanged(0, 0, generation);
        poolBytes = -1;
        pool.clear();
        consumers.clear();
        deleteFbo();
        deletePbos();
        Arrays.fill(slotValid, false);
        pboWriteIndex = 0;
        captureWidth = 0;
        captureHeight = 0;
        captureFps = 0;
    }

    // ===== 捕获 =====

    /** blit → 发布 GPU 纹理 → （只有 CPU 需要时）PBO 读回并交付两帧前的那份。 */
    private void captureFrame(Minecraft mc, long now, int w, int h, boolean cpuNeed, boolean gpuNeed) {
        Framebuffer main = mc.getFramebuffer();
        if (main == null || main.framebufferWidth <= 0 || main.framebufferHeight <= 0) {
            if (gpuNeed) gpuFrames.onTextureUnavailable();
            return;
        }

        int prevReadFbo = 0;
        int prevPackBuffer = 0;
        boolean readbackStateSaved = false;
        boolean delivered = false;
        byte[] buffer = null;
        try {
            if (cpuNeed && !gpuNeed) {
                // 纯 CPU 路径保持原行为：先拿缓冲，池空则连 blit 都省掉。
                ensureReadback(w, h);
                buffer = pollBuffer(w, h);
                if (buffer == null) return;
            }

            if (!blitToFbo(main, w, h)) {
                // 目标被 blitToFbo 判废时立刻进入退避重建窗口，避免逐帧增代 / 通知。
                if (fboId <= 0) fboRetryAfterNanos = now + LOG_INTERVAL_MS * 1_000_000L;
                if (gpuNeed) gpuFrames.onTextureUnavailable();
                return;
            }

            // 先把这一帧的纹理交给 GPU 租约；CPU 读回是否存在不影响它。
            if (gpuNeed) gpuFrames.onTexture(texId, w, h, textureGeneration, now);

            if (!cpuNeed) return;

            if (buffer == null) {
                // GPU 与 CPU 同时需要：blit / 发布在先，读回资源与缓冲在后。
                ensureReadback(w, h);
                buffer = pollBuffer(w, h);
                if (buffer == null) return;
            }

            int write = pboWriteIndex;
            if (pboIds[write] <= 0 || fboId <= 0) {
                // blitToFbo 已在同一帧校验过目标完整（READ/DRAW 绑定指向同一个 FBO 对象），
                // 这里只需拒绝无效名字，不再多做完整性查询；本帧不写槽、不交付。
                ErrorLog.logRateLimited("Capture", "capture-readback", LOG_INTERVAL_MS,
                        "读回资源无效（PBO=" + pboIds[write] + "，FBO=" + fboId + "）："
                                + w + "x" + h + "@" + captureFps + " 本帧跳过");
                return;
            }

            prevReadFbo = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
            prevPackBuffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
            readbackStateSaved = true;

            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pboIds[write]);
            OpenGlHelper.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, fboId);
            GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
            GL11.glReadPixels(0, 0, w, h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, 0L);
            OpenGlHelper.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevReadFbo);

            slotNanos[write] = now;
            slotValid[write] = true;

            // 两帧前写入的槽：首两帧尚未写入，只写不读。
            int read = (write + 1) % PBO_COUNT;
            if (slotValid[read]) {
                delivered = deliver(buffer, read, w, h);
            }
            pboWriteIndex = read;
        } finally {
            if (readbackStateSaved) {
                OpenGlHelper.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevReadFbo);
                GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, prevPackBuffer);
            }
            if (!delivered) {
                // 未交付（首两帧 / 映射失败 / 异常 / 无 CPU 需求）：不留悬空缓冲。
                recycle(buffer);
            }
        }
    }

    /** 从池取一个本规格缓冲；池空或旧规格残留返回 {@code null} 并计入丢帧。 */
    private byte[] pollBuffer(int w, int h) {
        byte[] buffer = pool.pollFirst();
        if (buffer == null) {
            droppedFrames++;
            return null;
        }
        if (buffer.length != w * h * 4) {
            // 旧规格残留（理论上回收端已按 poolBytes 拦下）：本帧丢弃，不还池。
            droppedFrames++;
            return null;
        }
        return buffer;
    }

    /**
     * 主 Framebuffer → 固定规格 FBO，并把 alpha 统一刷成 1。
     *
     * <p>绑定后先校验源与目标 FBO 的完整性：任一侧不完整就跳过本帧的 blit 与 alpha clear，
     * 不制造额外 GL 错误。源（主 Framebuffer）不完整只跳过本帧；自己的目标损坏则同帧删除（ids 归 -1），
     * 交给重建路径带退避地重建。结束后恢复 READ/DRAW、color mask、clear color。</p>
     *
     * @return {@code false} 表示本帧没有可发布的画面
     */
    private boolean blitToFbo(Framebuffer main, int w, int h) {
        if (fboId <= 0 || texId <= 0 || main.framebufferObject < 0) {
            ErrorLog.logRateLimited("Capture", "capture-blit", LOG_INTERVAL_MS,
                    "捕获 blit 跳过：目标资源无效（FBO=" + fboId + "，纹理=" + texId
                            + "，主 FBO=" + main.framebufferObject + "）");
            return false;
        }

        int prevReadFbo = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int prevDrawFbo = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);

        colorMaskBuffer.clear();
        GL11.glGetBoolean(GL11.GL_COLOR_WRITEMASK, colorMaskBuffer);
        boolean prevRed = colorMaskBuffer.get(0) != 0;
        boolean prevGreen = colorMaskBuffer.get(1) != 0;
        boolean prevBlue = colorMaskBuffer.get(2) != 0;
        boolean prevAlpha = colorMaskBuffer.get(3) != 0;

        clearColorBuffer.clear();
        GL11.glGetFloat(GL11.GL_COLOR_CLEAR_VALUE, clearColorBuffer);
        float prevClearR = clearColorBuffer.get(0);
        float prevClearG = clearColorBuffer.get(1);
        float prevClearB = clearColorBuffer.get(2);
        float prevClearA = clearColorBuffer.get(3);

        try {
            OpenGlHelper.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, main.framebufferObject);
            int readStatus = OpenGlHelper.glCheckFramebufferStatus(GL30.GL_READ_FRAMEBUFFER);
            OpenGlHelper.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, fboId);
            int drawStatus = OpenGlHelper.glCheckFramebufferStatus(GL30.GL_DRAW_FRAMEBUFFER);
            if (readStatus != GL30.GL_FRAMEBUFFER_COMPLETE
                    || drawStatus != GL30.GL_FRAMEBUFFER_COMPLETE) {
                ErrorLog.logRateLimited("Capture", "capture-blit", LOG_INTERVAL_MS,
                        "捕获 blit 跳过：源 FBO 状态=0x" + Integer.toHexString(readStatus)
                                + "，目标 FBO 状态=0x" + Integer.toHexString(drawStatus)
                                + "（" + w + "x" + h + "@" + captureFps + "）");
                if (drawStatus != GL30.GL_FRAMEBUFFER_COMPLETE) {
                    // 自己的目标损坏：先让所有 GPU 租约丢掉这个纹理名与代数，再删除 GL 目标，
                    // 与 rebuild / close 的“先失效后释放”一致；否则删除后仍发布已删除的 textureId。
                    long generation = ++textureGeneration;
                    gpuFrames.onTextureFormatChanged(0, 0, generation);
                    OpenGlHelper.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDrawFbo);
                    deleteFbo();
                }
                return false;
            }

            GL30.glBlitFramebuffer(0, 0, main.framebufferWidth, main.framebufferHeight,
                    0, 0, w, h,
                    GL11.GL_COLOR_BUFFER_BIT, GL11.GL_LINEAR);

            // 只写 alpha：不透明画面统一 alpha=1，避免下游整帧透明。
            GlStateManager.colorMask(false, false, false, true);
            GlStateManager.clearColor(0f, 0f, 0f, 1f);
            GlStateManager.clear(GL11.GL_COLOR_BUFFER_BIT);
            return true;
        } finally {
            OpenGlHelper.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevReadFbo);
            OpenGlHelper.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDrawFbo);
            GlStateManager.colorMask(prevRed, prevGreen, prevBlue, prevAlpha);
            GlStateManager.clearColor(prevClearR, prevClearG, prevClearB, prevClearA);
        }
    }

    /**
     * 映射 {@code pbo[read]} 并交付给所有消费者。
     *
     * @return {@code true} 表示缓冲所有权已转移给 {@link CapturedFrame}（由引用计数归还）；
     *         {@code false} 表示未交付，调用方负责 {@link #recycle(byte[])}
     */
    private boolean deliver(byte[] buffer, int read, int w, int h) {
        if (pboIds[read] <= 0) {
            // 名字无效时 glMapBuffer 会生成 GL_INVALID_OPERATION 并留到下一帧的入口检测，
            // 直接按“未交付”处理，调用方负责回收缓冲。
            return false;
        }
        int prevPackBuffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pboIds[read]);
        ByteBuffer mapped = null;
        try {
            mapped = GL15.glMapBuffer(GL21.GL_PIXEL_PACK_BUFFER, GL15.GL_READ_ONLY, null);
            if (mapped == null) {
                return false;
            }
            mapped.position(0);
            mapped.get(buffer, 0, buffer.length);

            // OpenGL 读回自底向上，翻成自顶向下后消费者直接按屏幕行序使用。
            flipRows(buffer, w, h);

            CapturedFrame frame = CapturedFrame.of(buffer, w, h, slotNanos[read], nextFrameId++,
                    () -> recycle(buffer));
            try {
                for (int i = 0; i < consumers.size(); i++) {
                    Consumer c = consumers.get(i);
                    frame.retain();
                    try {
                        c.onFrame(frame);
                    } catch (Exception e) {
                        frame.release();
                        ErrorLog.logRateLimited("Capture", "capture-consumer", LOG_INTERVAL_MS,
                                "消费者 onFrame 回调异常（本帧跳过该消费者）：" + c.getClass().getName(), e);
                    }
                }
            } finally {
                frame.release();
            }
            return true;
        } finally {
            if (mapped != null) {
                GL15.glUnmapBuffer(GL21.GL_PIXEL_PACK_BUFFER);
            }
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, prevPackBuffer);
        }
    }

    /** 原地翻转行序（自底向上 ↔ 自顶向下）。纯函数：只依赖入参。 */
    private static void flipRows(byte[] rgba, int width, int height) {
        if (rgba == null) {
            throw new IllegalArgumentException("rgba must not be null");
        }
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("invalid frame size: " + width + "x" + height);
        }
        int stride = width * 4;
        if (rgba.length != stride * height) {
            throw new IllegalArgumentException(
                    "rgba length mismatch: expected " + (stride * height) + " but got " + rgba.length);
        }
        if (height < 2) return;

        byte[] row = new byte[stride];
        for (int y = 0; y < height / 2; y++) {
            int top = y * stride;
            int bottom = (height - 1 - y) * stride;
            System.arraycopy(rgba, top, row, 0, stride);
            System.arraycopy(rgba, bottom, rgba, top, stride);
            System.arraycopy(row, 0, rgba, bottom, stride);
        }
    }

    /**
     * 规格重建：代数加一、旧纹理先失效，再删旧 FBO/PBO、建新、按需建读回资源并通知消费者。
     *
     * <p>新目标创建失败时返回 {@code false}：不发布新尺寸、不建读回资源、不通知消费者，
     * 并把内部规格清 0 让下一帧（带退避）重建。</p>
     *
     * @param cpuReadback 本帧是否有 CPU 消费者需要帧；{@code false} 时不建 PBO / 缓冲池
     * @return {@code true} 表示新 FBO 已就绪并完成通知
     */
    private boolean rebuild(int w, int h, int fps, boolean cpuReadback) {
        // 代数与“无帧”必须先于 deleteFbo 生效：渲染线程上的旧租约从这一刻起只读到 0，
        // 不会拿即将删除的纹理名继续画。
        long generation = ++textureGeneration;
        gpuFrames.onTextureFormatChanged(0, 0, generation);

        deleteFbo();
        deletePbos();

        // 先封锁回收，避免旧尺寸缓冲在重建窗口里混进新池。
        poolBytes = -1;
        pool.clear();

        if (!initFbo(w, h, fps)) {
            // 失败态原子化：不发布新规格、不建读回、不通知消费者。
            captureWidth = 0;
            captureHeight = 0;
            captureFps = 0;
            Arrays.fill(slotValid, false);
            pboWriteIndex = 0;
            return false;
        }

        captureWidth = w;
        captureHeight = h;
        captureFps = fps;
        gpuFrames.onTextureFormatChanged(w, h, generation);
        fboRetryAfterNanos = 0L;

        if (cpuReadback) {
            initReadback(w, h);
        } else {
            Arrays.fill(slotValid, false);
            pboWriteIndex = 0;
        }

        for (int i = 0; i < consumers.size(); i++) {
            Consumer c = consumers.get(i);
            try {
                c.onCaptureFormatChanged(w, h, fps);
            } catch (Exception e) {
                ErrorLog.logRateLimited("Capture", "capture-format-changed", LOG_INTERVAL_MS,
                        "消费者 onCaptureFormatChanged 回调异常：" + c.getClass().getName(), e);
            }
        }
        return true;
    }

    /** 建 PBO 环与 {@value #POOL_SIZE} 个本规格读回缓冲；只在有 CPU 需求时调用。 */
    private void initReadback(int w, int h) {
        initPbos(w, h);
        int bytes = w * h * 4;
        for (int i = 0; i < POOL_SIZE; i++) {
            pool.addLast(new byte[bytes]);
        }
        poolBytes = bytes;
        Arrays.fill(slotValid, false);
        pboWriteIndex = 0;
    }

    /**
     * 确保读回资源与当前 FBO 规格一致。
     *
     * <p>纯 GPU 期间不建 PBO / 缓冲；CPU 消费者首次要帧（或规格已变）时在此补建，
     * 不改变 WebUI 的首帧延迟与 PBO 环语义。尺寸一致时零操作。</p>
     */
    private void ensureReadback(int w, int h) {
        if (pboIds[0] != -1 && poolBytes == w * h * 4) return;
        deletePbos();
        poolBytes = -1;
        pool.clear();
        initReadback(w, h);
    }

    // ===== GL 资源 =====

    /**
     * 建固定规格的 RGBA8 FBO 与颜色附件纹理（GL_LINEAR 缩放）。
     *
     * <p>只绑 DRAW 一侧，不碰 READ；被改变的 DRAW 绑定、纹理绑定与 clear color 在 finally 中
     * 恢复（含失败与异常路径）。attach 后先校验 DRAW 完整性，仅完整时才 clear。</p>
     *
     * @return {@code false} 表示创建失败：已删除部分创建的资源（ids 归 -1）且没有执行 clear；
     *         调用方不得发布新规格，也不得按新规格建读回资源
     */
    private boolean initFbo(int w, int h, int fps) {
        int prevDrawFbo = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int prevTex = GlStateManager.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);

        clearColorBuffer.clear();
        GL11.glGetFloat(GL11.GL_COLOR_CLEAR_VALUE, clearColorBuffer);
        float prevClearR = clearColorBuffer.get(0);
        float prevClearG = clearColorBuffer.get(1);
        float prevClearB = clearColorBuffer.get(2);
        float prevClearA = clearColorBuffer.get(3);

        try {
            int tex = GlStateManager.generateTexture();
            if (tex <= 0) {
                ErrorLog.logRateLimited("Capture", "capture-fbo-incomplete", LOG_INTERVAL_MS,
                        "捕获目标纹理创建失败（glGenTextures 返回 " + tex + "）：" + w + "x" + h + "@" + fps
                                + "，本帧跳过");
                return false;
            }
            texId = tex;
            GlStateManager.bindTexture(texId);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, w, h, 0,
                    GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);

            int fbo = OpenGlHelper.glGenFramebuffers();
            if (fbo <= 0) {
                ErrorLog.logRateLimited("Capture", "capture-fbo-incomplete", LOG_INTERVAL_MS,
                        "捕获目标 FBO 创建失败（glGenFramebuffers 返回 " + fbo + "）：" + w + "x" + h + "@" + fps
                                + "，本帧跳过");
                deleteFbo();
                return false;
            }
            fboId = fbo;
            OpenGlHelper.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, fboId);
            OpenGlHelper.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                    GL11.GL_TEXTURE_2D, texId, 0);

            int status = OpenGlHelper.glCheckFramebufferStatus(GL30.GL_DRAW_FRAMEBUFFER);
            if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
                ErrorLog.logRateLimited("Capture", "capture-fbo-incomplete", LOG_INTERVAL_MS,
                        "捕获目标 FBO 不完整（glCheckFramebufferStatus=0x"
                                + Integer.toHexString(status) + "）：" + w + "x" + h + "@" + fps
                                + "，本帧跳过");
                OpenGlHelper.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDrawFbo);
                deleteFbo();
                return false;
            }

            GlStateManager.clearColor(0f, 0f, 0f, 1f);
            GlStateManager.clear(GL11.GL_COLOR_BUFFER_BIT);
            return true;
        } finally {
            OpenGlHelper.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDrawFbo);
            GlStateManager.bindTexture(prevTex);
            GlStateManager.clearColor(prevClearR, prevClearG, prevClearB, prevClearA);
        }
    }

    /** 建 {@value #PBO_COUNT} 个 {@code w * h * 4} 的 {@code GL_STREAM_READ} PBO；结束后恢复绑定。 */
    private void initPbos(int w, int h) {
        int prevPackBuffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        long bytes = (long) w * h * 4L;
        for (int i = 0; i < PBO_COUNT; i++) {
            pboIds[i] = GL15.glGenBuffers();
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pboIds[i]);
            GL15.glBufferData(GL21.GL_PIXEL_PACK_BUFFER, bytes, GL15.GL_STREAM_READ);
        }
        GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, prevPackBuffer);
    }

    private void deleteFbo() {
        if (fboId > 0) {
            OpenGlHelper.glDeleteFramebuffers(fboId);
            fboId = -1;
        }
        if (texId > 0) {
            GlStateManager.deleteTexture(texId);
            texId = -1;
        }
    }

    private void deletePbos() {
        for (int i = 0; i < PBO_COUNT; i++) {
            if (pboIds[i] != -1) {
                GL15.glDeleteBuffers(pboIds[i]);
                pboIds[i] = -1;
            }
        }
    }

    /**
     * 归还缓冲：已 close、池已满或尺寸与当前规格不符时交给 GC。
     *
     * <p>调用线程不固定（持有帧的消费者可能跨线程释放）；{@code size()} 与 {@code addLast}
     * 之间的竞态最多让缓冲晚一点回池，不会超出总数。</p>
     */
    private void recycle(byte[] buffer) {
        if (buffer == null || closed) return;
        if (buffer.length != poolBytes) return;
        if (pool.size() < POOL_SIZE) {
            pool.addLast(buffer);
        }
    }
}
