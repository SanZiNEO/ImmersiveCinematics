package com.immersivecinematics.immersive_cinematics.client.lane;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.shader.Framebuffer;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.IntBuffer;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * 调试钩子：按相机 id 把每帧的 lane 画面读回写盘（PNG），供离屏分析。
 *
 * 每轮三类产出（lane 数量任意）：raw = lane 离屏 FBO 原始 RGBA（lane 级调色之前，附 alpha 灰度图）；
 * composited = 该相机贴进主画面之后的主 framebuffer，按 {@code dest} 裁剪；
 * 窗口终帧 = 整帧渲染结束后的主画面（alpha 强制 255）。
 * 文件名 = {@code <id>-raw} / {@code <id>-composited} / {@code frame} + {@code -r{k}} 轮次后缀。
 * id 由 {@code ScriptLaneDriver} 注册 lane 时给出（缺省 {@code lane<序号>}），文件名安全化后使用。
 * raw / composited 按保真 alpha 读回（不强制 255）：合成层已忽略 lane alpha，但 FBO 里的 alpha 仍是
 * 「未覆盖区 / 星星 / mipmap 边缘」的判据，保留它才能分析这些边界。
 * 与手动 F2 截图不同：{@code ScreenShotHelper} 走 {@code downloadTexture(0, true)}，那个 true 把 alpha 强制写成 255。
 *
 * 开关 = {@code -Dicinematics.capture} / 环境变量 {@code ICINEMATICS_CAPTURE}（与诊断会话开关独立），
 * 关闭时本开关路径第一行返回（零差异）；节奏 = 首帧一轮、此后每 {@link #INTERVAL_FRAMES} 帧一轮、最多 {@link #MAX_ROUNDS} 轮。
 * 线程：读回必须在渲染线程，PNG 编码与写盘交给后台 IO 线程。
 *
 * 1.12.2 适配：{@code RenderTarget/NativeImage} 换成 {@code Framebuffer} + ARGB int 像素数组；
 * 读回沿用原版截图的 {@code glGetTexImage + TextureUtil.processPixelValues} 口径，PNG 由 {@code ImageIO} 写盘。
 */
public final class LaneDebugCapture {

    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/LaneDebugCapture");

    /** 开关：{@code -Dicinematics.capture} / 环境变量 {@code ICINEMATICS_CAPTURE}。 */
    private static final boolean ENABLED = parseEnabled();

    /** 每 N 帧抓一轮（首帧必抓）。 */
    private static final int INTERVAL_FRAMES = 200;
    /** 最多抓几轮（防刷屏；一轮 = 全部 lane + 一张窗口终帧）。 */
    private static final int MAX_ROUNDS = 5;
    /** 产出目录名（相对游戏目录）。 */
    private static final String DIR_NAME = "lane-captures";

    /** PNG 编码与写盘线程（单线程守护，避免与渲染线程争用）。 */
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "IC-Lane-Capture-IO");
            thread.setDaemon(true);
            return thread;
        }
    });

    private static int frames;
    private static int rounds;
    private static boolean captureThisFrame;
    /** 帧内异常后的关闭标志（幂等）：只关掉 ICINEMATICS_CAPTURE 这条捕获路径，诊断会话的图片钩子不受影响。 */
    private static volatile boolean disabled;

    private LaneDebugCapture() {
    }

    /** 本钩子是否开启（开关外零差异的判据；异常关闭后返回 {@code false}）。 */
    public static boolean isEnabled() {
        return ENABLED && !disabled;
    }

    /**
     * 关闭本次调试捕获（幂等）：帧尾读回抛异常后由边界调用，避免每帧重试同一失败（读回 / PNG 分配）。
     * 只影响 {@code ICINEMATICS_CAPTURE} 这条通道；F5 诊断会话的检查点图片由 {@link LaneDiagnostics} 自己管。
     */
    public static void disable() {
        if (disabled) {
            return;
        }
        disabled = true;
        captureThisFrame = false;
        LOGGER.warn("[lane-capture] 调试捕获因帧内异常关闭：本会话不再读回 lane 画面（{}）", DIR_NAME);
    }

    /**
     * 本帧开始、lane 渲染之前调用一次（{@code LaneRenderer.render} 的 lane 循环之前）：推进帧计数并判定
     * 本帧是否捕获。只在本帧确实有 lane 可渲染时被调用，故「窗口终帧」标志由 {@link #onFrameEnd} 消费一次，
     * 不会在没有 lane 的帧上重复出图。关闭时零差异。
     */
    public static void beginFrame() {
        if (!ENABLED || disabled) {
            return;
        }
        frames++;
        captureThisFrame = (frames == 1 || frames % INTERVAL_FRAMES == 0) && rounds < MAX_ROUNDS;
        if (captureThisFrame) {
            rounds++;
        }
    }

    /**
     * 每相机 raw：一条 lane 渲染完、lane 级调色之前调用（{@code LaneRenderer.renderLane} 内），读 lane 离屏
     * FBO 的原始结果（不含调色 / 合成），保真 alpha；关闭 / 非捕获帧时第一行返回。
     *
     * @param cameraId 该 lane 的相机 id（{@code null} / 空 = 由调用方给出的回退名）
     * @param target   lane 的离屏缓冲
     */
    public static void onLaneRendered(String cameraId, Framebuffer target) {
        // 诊断会话（独立开关）：按检查点与 lane 选择写有限 raw 图；未启用时 isEnabled 第一行返回。
        if (LaneDiagnostics.isEnabled() && target != null && target.framebufferWidth > 0 && target.framebufferHeight > 0
                && LaneDiagnostics.shouldCaptureLaneImage(cameraId)) {
            CaptureImage diagnostic = download(target, false);   // 保真 alpha
            if (diagnostic != null) {
                writeDiagnostic(diagnostic, LaneDiagnostics.laneImageName(cameraId, "raw"),
                        "相机 " + cameraId + " raw");
            }
        }
        if (!ENABLED || disabled || !captureThisFrame || target == null
                || target.framebufferWidth <= 0 || target.framebufferHeight <= 0) {
            return;
        }
        CaptureImage image = download(target, false);   // false = 保留原始 alpha
        if (image != null) {
            writePair(image, safe(cameraId) + "-raw" + suffix(rounds), "相机 " + cameraId + " raw");
        }
    }

    /**
     * 每相机 composited：该相机合成进主画面之后调用（{@code ScriptLaneDriver.compose} 内，紧随
     * {@link LaneCompositor#compose}）；读回主 framebuffer 的保真 alpha 并裁剪到该相机的 {@code dest} 矩形，
     * {@code dest} 退化（宽或高为 0）时跳过；关闭 / 非捕获帧时第一行返回。
     *
     * @param cameraId 该 lane 的相机 id（{@code null} / 空 = 由调用方给出的回退名）
     * @param dest     该相机的屏幕归一化目标矩形（原点左上，与 {@link LaneCompositor.Rect} 同口径）
     */
    public static void onLaneComposited(String cameraId, LaneCompositor.Rect dest) {
        // 诊断会话：raw 判定成功时，紧随合成读回主 framebuffer 并按 dest 裁切
        if (LaneDiagnostics.isEnabled() && dest != null && LaneDiagnostics.shouldCaptureCompositeImage(cameraId)) {
            Framebuffer diagnosticMain = Minecraft.getMinecraft().getFramebuffer();
            if (diagnosticMain != null && diagnosticMain.framebufferWidth > 0 && diagnosticMain.framebufferHeight > 0) {
                CaptureImage full = download(diagnosticMain, false);
                if (full != null) {
                    CaptureImage diagnostic = crop(full, dest, diagnosticMain.framebufferWidth,
                            diagnosticMain.framebufferHeight);
                    if (diagnostic != null) {
                        writeDiagnostic(diagnostic, LaneDiagnostics.laneImageName(cameraId, "composited"),
                                "相机 " + cameraId + " composited");
                    }
                }
            }
        }
        if (!ENABLED || disabled || !captureThisFrame || dest == null) {
            return;
        }
        Framebuffer main = Minecraft.getMinecraft().getFramebuffer();
        if (main == null || main.framebufferWidth <= 0 || main.framebufferHeight <= 0) {
            return;
        }
        CaptureImage full = download(main, false);   // 保真 alpha：合成层不写主画面 alpha，这里量的是真实值
        if (full == null) {
            return;
        }
        CaptureImage crop = crop(full, dest, main.framebufferWidth, main.framebufferHeight);
        if (crop == null) {
            return;   // dest 退化（宽或高为 0）：没有可裁的区域
        }
        writePair(crop, safe(cameraId) + "-composited" + suffix(rounds), "相机 " + cameraId + " composited");
    }

    /**
     * 窗口终帧：整帧渲染结束（GUI 之后）调用 —— {@code EntityRenderer.updateCameraAndRender} 返回后的帧尾；
     * 读回主 framebuffer，alpha 强制 255（与原版截图同口径），内容 = 玩家看到的窗口画面（原版 blit 在
     * render 返回后才把主画面拷到窗口，不改变内容）。本方法消费本帧捕获标志：一帧最多一张终帧，没有 lane 的帧
     * 不会重复出图；关闭 / 非捕获帧 / 未进世界时第一行返回。
     */
    public static void onFrameEnd(Minecraft mc) {
        // 诊断会话：检查点窗口终帧（本帧没有可渲染 lane 也写窗口图；raw / composited 由 lane 钩子负责）
        if (LaneDiagnostics.isEnabled() && mc != null && mc.world != null
                && LaneDiagnostics.shouldCaptureWindowImage()) {
            Framebuffer diagnosticMain = mc.getFramebuffer();
            if (diagnosticMain != null && diagnosticMain.framebufferWidth > 0 && diagnosticMain.framebufferHeight > 0) {
                CaptureImage diagnostic = download(diagnosticMain, true);
                if (diagnostic != null) {
                    writeDiagnostic(diagnostic, LaneDiagnostics.windowImageName(), "窗口终帧");
                }
            }
        }
        if (!ENABLED || disabled || !captureThisFrame) {
            return;
        }
        captureThisFrame = false;
        if (mc == null || mc.world == null) {
            return;
        }
        Framebuffer main = mc.getFramebuffer();
        if (main == null || main.framebufferWidth <= 0 || main.framebufferHeight <= 0) {
            return;
        }
        CaptureImage image = download(main, true);   // true = alpha 强制 255（与截图同口径）
        if (image != null) {
            writeSingle(image, "frame" + suffix(rounds), "窗口终帧");
        }
    }

    // ===== 读回 =====

    /**
     * 读回一个 framebuffer 的颜色纹理（渲染线程）：{@code forceAlpha=true} 时 alpha 强制 255（与原版截图同口径）。
     * 只动两处状态并还原：当前活动纹理单元与 2D 纹理绑定；像素打包对齐读完恢复。
     */
    private static CaptureImage download(Framebuffer target, boolean forceAlpha) {
        if (target == null || target.framebufferTexture <= 0
                || target.framebufferWidth <= 0 || target.framebufferHeight <= 0) {
            return null;
        }
        int width = target.framebufferWidth;
        int height = target.framebufferHeight;
        int count = width * height;
        IntBuffer buffer = BufferUtils.createIntBuffer(count);
        int prevActive = GlStateManager.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        int prevTexture = GlStateManager.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int prevPackAlignment = GlStateManager.glGetInteger(3333);   // GL_PACK_ALIGNMENT
        int prevPackRowLength = GlStateManager.glGetInteger(3334);   // GL_PACK_ROW_LENGTH
        try {
            GlStateManager.setActiveTexture(GL13.GL_TEXTURE0);
            GlStateManager.bindTexture(target.framebufferTexture);
            GlStateManager.glPixelStorei(3333, 1);
            GlStateManager.glPixelStorei(3334, 0);
            GlStateManager.glGetTexImage(GL11.GL_TEXTURE_2D, 0, 32993, 33639, buffer);   // BGRA + UNSIGNED_INT_8_8_8_8_REV
        } finally {
            GlStateManager.setActiveTexture(GL13.GL_TEXTURE0);
            GlStateManager.glPixelStorei(3333, prevPackAlignment);
            GlStateManager.glPixelStorei(3334, prevPackRowLength);
            GlStateManager.bindTexture(prevTexture);
            GlStateManager.setActiveTexture(prevActive);
        }
        int[] pixels = new int[count];
        buffer.get(pixels);
        TextureUtil.processPixelValues(pixels, width, height);   // 行序翻转：glGetTexImage 自下而上
        if (forceAlpha) {
            for (int i = 0; i < pixels.length; i++) {
                pixels[i] |= 0xFF000000;
            }
        }
        return new CaptureImage(width, height, pixels);
    }

    /**
     * 按 {@code dest}（屏幕归一化矩形、原点左上）从整帧里裁出该相机所占的那块。
     * 矩形按像素取整并夹到画面内；宽或高为 0 时返回 {@code null}。
     */
    private static CaptureImage crop(CaptureImage src, LaneCompositor.Rect dest, int width, int height) {
        int x0 = clamp(Math.round(dest.x() * width), 0, width);
        int y0 = clamp(Math.round(dest.y() * height), 0, height);
        int x1 = clamp(Math.round((dest.x() + dest.w()) * width), 0, width);
        int y1 = clamp(Math.round((dest.y() + dest.h()) * height), 0, height);
        int cropWidth = x1 - x0;
        int cropHeight = y1 - y0;
        if (cropWidth <= 0 || cropHeight <= 0) {
            return null;
        }
        int[] out = new int[cropWidth * cropHeight];
        for (int y = 0; y < cropHeight; y++) {
            System.arraycopy(src.pixels, (y0 + y) * src.width + x0, out, y * cropWidth, cropWidth);
        }
        return new CaptureImage(cropWidth, cropHeight, out);
    }

    private static int clamp(int value, int min, int max) {
        return value < min ? min : Math.min(value, max);
    }

    // ===== 写盘 =====

    /** 原始图 + alpha 灰度图（raw / composited 用；编码写盘交给 IO 线程）。 */
    private static void writePair(final CaptureImage image, final String name, String what) {
        final File dir = captureDir();
        final String alphaReport = alphaReport(image);
        LOGGER.info("[lane-capture] {} 第 {} 轮：{}x{} → {}/{}.png（alpha 统计：{}）",
                what, rounds, image.width, image.height, dir.getAbsolutePath(), name, alphaReport);
        IO.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    dir.mkdirs();
                    writePng(image, new File(dir, name + ".png"));
                    CaptureImage alphaView = alphaView(image);
                    writePng(alphaView, new File(dir, name + "-alpha.png"));
                } catch (IOException e) {
                    LOGGER.warn("[lane-capture] 写盘失败：{}", e.toString());
                }
            }
        });
    }

    /** 单张图（窗口终帧用；alpha 已强制 255，不需要灰度可视化）。 */
    private static void writeSingle(final CaptureImage image, final String name, String what) {
        final File dir = captureDir();
        LOGGER.info("[lane-capture] {} 第 {} 轮：{}x{} → {}/{}.png",
                what, rounds, image.width, image.height, dir.getAbsolutePath(), name);
        IO.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    dir.mkdirs();
                    writePng(image, new File(dir, name + ".png"));
                } catch (IOException e) {
                    LOGGER.warn("[lane-capture] 写盘失败：{}", e.toString());
                }
            }
        });
    }

    /**
     * 诊断会话图片：写进会话目录的 {@code images/}（见 {@link LaneDiagnostics#imageDirectory()}），
     * 不写 alpha 灰度图；编码与写盘交给 IO 线程，目录不可用时丢弃。
     */
    private static void writeDiagnostic(final CaptureImage image, final String name, String what) {
        final File dir = LaneDiagnostics.imageDirectory();
        if (dir == null) {
            return;
        }
        LOGGER.info("[diagnostics] {}：{}x{} → {}/{}",
                what, image.width, image.height, dir.getAbsolutePath(), name);
        IO.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    dir.mkdirs();
                    writePng(image, new File(dir, name));
                } catch (IOException e) {
                    LOGGER.warn("[diagnostics] 图片写盘失败：{}", e.toString());
                }
            }
        });
    }

    private static void writePng(CaptureImage image, File file) throws IOException {
        BufferedImage buffered = new BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_ARGB);
        buffered.setRGB(0, 0, image.width, image.height, image.pixels, 0, image.width);
        ImageIO.write(buffered, "png", file);
    }

    /** 产出目录：{@code <gameDirectory>/lane-captures/}。 */
    private static File captureDir() {
        return new File(Minecraft.getMinecraft().gameDir, DIR_NAME);
    }

    // ===== 工具 =====

    /** 文件名安全化：{@code [A-Za-z0-9_.-]} 之外的字符一律换成 {@code _}。 */
    private static String safe(String cameraId) {
        String id = cameraId == null || cameraId.isEmpty() ? "lane" : cameraId;
        StringBuilder out = new StringBuilder(id.length());
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            boolean allowed = c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z' || c >= '0' && c <= '9'
                    || c == '_' || c == '.' || c == '-';
            out.append(allowed ? c : '_');
        }
        return out.toString();
    }

    /** 第 2 轮起的文件名后缀（第 1 轮无后缀，不覆盖）。 */
    private static String suffix(int round) {
        return round <= 1 ? "" : "-r" + round;
    }

    /** alpha 通道灰度可视化：灰度 = alpha，alpha 本身写 255（PNG 查看器的透明背景不再干扰判断）。 */
    private static CaptureImage alphaView(CaptureImage src) {
        int width = src.width;
        int height = src.height;
        int[] out = new int[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int alpha = src.pixels[y * width + x] >>> 24 & 0xFF;
                out[y * width + x] = 0xFF000000 | alpha << 16 | alpha << 8 | alpha;
            }
        }
        return new CaptureImage(width, height, out);
    }

    /**
     * alpha 统计（写进日志）：整体 0/255/中间值占比 + 自上而下 10 条横带的 {@code alpha=0} 占比
     * （10 个数即「内容到第几条带为止」的分界线）。
     */
    private static String alphaReport(CaptureImage image) {
        int width = image.width;
        int height = image.height;
        int bands = 10;
        long zero = 0L;
        long full = 0L;
        long mid = 0L;
        int[] bandZero = new int[bands];
        int[] bandTotal = new int[bands];
        for (int y = 0; y < height; y++) {
            int band = Math.min(bands - 1, y * bands / height);
            for (int x = 0; x < width; x++) {
                int alpha = image.pixels[y * width + x] >>> 24 & 0xFF;
                if (alpha == 0) {
                    zero++;
                    bandZero[band]++;
                } else if (alpha == 255) {
                    full++;
                } else {
                    mid++;
                }
                bandTotal[band]++;
            }
        }
        long total = (long) width * height;
        StringBuilder bandsText = new StringBuilder();
        for (int b = 0; b < bands; b++) {
            if (b > 0) {
                bandsText.append(' ');
            }
            bandsText.append(String.format(Locale.ROOT, "%.0f", bandTotal[b] == 0 ? 0.0F : 100.0F * bandZero[b] / bandTotal[b]));
        }
        return String.format(Locale.ROOT, "a=0 %.1f%% / a=255 %.1f%% / 中间 %.1f%%；横带(上→下) a=0 占比[%s]%%",
                100.0F * zero / total, 100.0F * full / total, 100.0F * mid / total, bandsText);
    }

    /**
     * 开关解析：系统属性 {@code icinematics.capture} 优先，其次环境变量 {@code ICINEMATICS_CAPTURE}；
     * {@code 1} / {@code true} 等即开，非法值按开处理。
     */
    private static boolean parseEnabled() {
        String value = System.getProperty("icinematics.capture");
        if (value == null || value.isEmpty()) {
            value = System.getenv("ICINEMATICS_CAPTURE");
        }
        if (value == null || value.isEmpty() || "false".equalsIgnoreCase(value)) {
            return false;
        }
        if ("true".equalsIgnoreCase(value)) {
            return true;
        }
        try {
            return Integer.parseInt(value.trim()) > 0;
        } catch (NumberFormatException e) {
            return true;
        }
    }

    /** 读回 / 裁切后的 ARGB 像素快照（无 GL 资源，可在 IO 线程安全使用）。 */
    private static final class CaptureImage {
        final int width;
        final int height;
        final int[] pixels;

        CaptureImage(int width, int height, int[] pixels) {
            this.width = width;
            this.height = height;
            this.pixels = pixels;
        }
    }
}
