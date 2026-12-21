package com.immersivecinematics.immersive_cinematics.util;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.util.ResourceLocation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.stream.ImageInputStream;
import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 从 {@link ResourcePath} 目录加载 PNG / GIF 纹理到 Minecraft 纹理系统。
 *
 * 静态图注册为 DynamicTexture；GIF 拆帧后由 {@link GifAnimation} 持有帧序列，
 * 渲染时按全局时间轮播并只上传当前帧。纹理、原始像素尺寸与 GIF 帧序列按文件名缓存。
 *
 * 1.12.2 适配：静态图用 {@code ImageIO} + {@code BufferedImage} / {@code DynamicTexture(BufferedImage)}；
 * GIF 用 JDK {@link ImageReader} 逐帧解码并按 GIF 的 ImageDescriptor / GraphicControlExtension
 * 合并到逻辑屏幕画布（原版 1.21 走 STB 整帧解码），延迟取 {@code delayTime * 10} 毫秒；
 * 纹理注册走 1.12 的 {@code TextureManager#loadTexture}。
 */
public final class TextureLoader {

    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/TextureLoader");
    private static final Map<String, ResourceLocation> textureCache = new HashMap<>();
    /** 纹理原始像素尺寸缓存（fileName → {width, height}），供 OVERLAY 按原图比例渲染 */
    private static final Map<String, int[]> sizeCache = new HashMap<>();
    /** GIF 帧序列缓存（fileName → GifAnimation） */
    private static final Map<String, GifAnimation> gifCache = new HashMap<>();
    /**
     * 已上报过「文件不存在」的文件（绝对路径字符串）。
     *
     * <p>缺失路径不进 {@link #textureCache}，每次渲染都会重试 → 不加限频会逐帧刷屏；
     * 这里做「每文件一次」告警，{@link #clearCache()} 时一并清空（重载资源后可再次上报）。
     */
    private static final Set<String> MISSING_REPORTED = new HashSet<>();

    private static final int MAX_GIF_FRAMES = 256;
    private static final int MAX_GIF_DIMENSION = 1024;
    /** 1.12 ResourceLocation 不校验路径；这里按 1.21 的合法路径字符集补校验。 */
    private static final Pattern VALID_TEXTURE_PATH = Pattern.compile("[a-z0-9/._-]+");

    private TextureLoader() {}

    /**
     * 从 resource/ 目录加载图片文件，返回可用的 ResourceLocation。
     * {@code .gif} 走拆帧 + 轮播路径；其余格式走 BufferedImage 静态图路径。
     *
     * @param fileName 文件名（如 {@code "overlay.png"} 或 {@code "flame.gif"}）
     * @return 渲染用 ResourceLocation；加载失败返回 null
     */
    public static ResourceLocation loadTexture(String fileName) {
        if (fileName == null || fileName.isEmpty()) return null;

        ResourceLocation cached = textureCache.get(fileName);
        if (cached != null) return cached;

        Path filePath = ResourcePath.resolve(fileName);
        if (!Files.exists(filePath)) {
            if (MISSING_REPORTED.add(filePath.toString())) {
                LOGGER.warn("Texture file not found: {}（该图层/图片将按缺失处理）", filePath);
            }
            return null;
        }

        if (isGif(fileName)) {
            return loadGif(fileName, filePath);
        }
        return loadStatic(fileName, filePath);
    }

    private static ResourceLocation loadStatic(String fileName, Path filePath) {
        try {
            BufferedImage image = ImageIO.read(filePath.toFile());
            if (image == null) {
                LOGGER.warn("Failed to decode image: {}", filePath);
                return null;
            }
            ResourceLocation loc = buildLocation(fileName);
            if (loc == null) return null;
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null) return null;
            DynamicTexture texture = new DynamicTexture(image);
            mc.getTextureManager().loadTexture(loc, texture);
            textureCache.put(fileName, loc);
            sizeCache.put(fileName, new int[]{image.getWidth(), image.getHeight()});
            LOGGER.debug("Loaded texture: {} -> {} ({}x{})", fileName, loc, image.getWidth(), image.getHeight());
            return loc;
        } catch (Exception e) {
            LOGGER.warn("Failed to load texture: {}", filePath, e);
            return null;
        }
    }

    private static ResourceLocation loadGif(String fileName, Path filePath) {
        ImageInputStream input = null;
        ImageReader reader = null;
        try {
            input = ImageIO.createImageInputStream(filePath.toFile());
            if (input == null) {
                LOGGER.error("Failed to open GIF stream: {}", fileName);
                return null;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName("gif");
            if (!readers.hasNext()) {
                LOGGER.error("No GIF decoder available: {}", fileName);
                return null;
            }
            reader = readers.next();
            reader.setInput(input, false, false);

            int width = reader.getWidth(0);
            int height = reader.getHeight(0);
            IIOMetadata streamMetadata = reader.getStreamMetadata();
            if (streamMetadata != null) {
                Node root = streamMetadata.getAsTree("javax_imageio_gif_stream_1.0");
                for (Node node = root.getFirstChild(); node != null; node = node.getNextSibling()) {
                    if (node.getNodeType() == Node.ELEMENT_NODE
                            && "LogicalScreenDescriptor".equals(node.getNodeName())) {
                        width = getIntAttribute(node, "logicalScreenWidth", width);
                        height = getIntAttribute(node, "logicalScreenHeight", height);
                    }
                }
            }
            int frameCount = reader.getNumImages(true);
            if (frameCount <= 0 || frameCount > MAX_GIF_FRAMES || width <= 0 || height <= 0
                    || width > MAX_GIF_DIMENSION || height > MAX_GIF_DIMENSION) {
                LOGGER.error("GIF over limit or invalid: {} frames={} size={}x{}", fileName, frameCount, width, height);
                return null;
            }

            int[] delays = new int[frameCount];
            List<int[]> frames = new ArrayList<>(frameCount);
            BufferedImage canvas = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            int[] previousCanvas = null;
            for (int f = 0; f < frameCount; f++) {
                BufferedImage raw = reader.read(f);
                if (raw == null) {
                    LOGGER.error("GIF frame decode failed: {} frame={}", fileName, f);
                    return null;
                }
                int[] meta = readGifFrameMetadata(reader, f);
                delays[f] = Math.max(1, meta[0]);
                if (meta[3] == 3) {
                    previousCanvas = readRgb(canvas);
                }
                Graphics2D g = canvas.createGraphics();
                try {
                    g.drawImage(raw, meta[1], meta[2], null);
                } finally {
                    g.dispose();
                }
                frames.add(readRgb(canvas));
                if (meta[3] == 2) {
                    Graphics2D clear = canvas.createGraphics();
                    try {
                        clear.setComposite(AlphaComposite.Clear);
                        clear.fillRect(meta[1], meta[2], raw.getWidth(), raw.getHeight());
                    } finally {
                        clear.dispose();
                    }
                } else if (meta[3] == 3 && previousCanvas != null) {
                    setRgb(canvas, previousCanvas);
                }
            }

            ResourceLocation loc = buildLocation(fileName);
            if (loc == null) return null;
            Minecraft mc = Minecraft.getMinecraft();
            if (mc == null) return null;

            int[] firstFrame = frames.get(0);
            DynamicTexture texture = new DynamicTexture(width, height);
            System.arraycopy(firstFrame, 0, texture.getTextureData(), 0, firstFrame.length);
            texture.updateDynamicTexture();
            mc.getTextureManager().loadTexture(loc, texture);
            textureCache.put(fileName, loc);
            sizeCache.put(fileName, new int[]{width, height});
            gifCache.put(fileName, new GifAnimation(frames, delays, width, height, texture));
            LOGGER.debug("Loaded GIF: {} -> {} ({}x{} frames={})", fileName, loc, width, height, frameCount);
            return loc;
        } catch (Exception e) {
            LOGGER.warn("Failed to load GIF: {}", filePath, e);
            return null;
        } finally {
            if (reader != null) reader.dispose();
            if (input != null) {
                try {
                    input.close();
                } catch (IOException ignored) {
                    // 关闭失败不影响加载结果
                }
            }
        }
    }

    /**
     * 读取单帧的 GIF 元数据。
     *
     * @return {@code {delayMs, left, top, disposal}}；disposal：2=restoreToBackgroundColor，3=restoreToPrevious，其余 0
     */
    private static int[] readGifFrameMetadata(ImageReader reader, int frame) throws Exception {
        int delayMs = 0;
        int left = 0;
        int top = 0;
        int disposal = 0;
        IIOMetadata metadata = reader.getImageMetadata(frame);
        if (metadata != null) {
            Node root = metadata.getAsTree("javax_imageio_gif_image_1.0");
            for (Node node = root.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (node.getNodeType() != Node.ELEMENT_NODE) continue;
                if ("ImageDescriptor".equals(node.getNodeName())) {
                    left = getIntAttribute(node, "imageLeftPosition", 0);
                    top = getIntAttribute(node, "imageTopPosition", 0);
                } else if ("GraphicControlExtension".equals(node.getNodeName())) {
                    // delayTime 单位为 1/100 秒
                    delayMs = getIntAttribute(node, "delayTime", 0) * 10;
                    String method = getAttribute(node, "disposalMethod");
                    if ("restoreToBackgroundColor".equals(method)) {
                        disposal = 2;
                    } else if ("restoreToPrevious".equals(method)) {
                        disposal = 3;
                    }
                }
            }
        }
        return new int[]{delayMs, left, top, disposal};
    }

    private static String getAttribute(Node node, String name) {
        NamedNodeMap attributes = node.getAttributes();
        if (attributes == null) return null;
        Node attribute = attributes.getNamedItem(name);
        return attribute != null ? attribute.getNodeValue() : null;
    }

    private static int getIntAttribute(Node node, String name, int fallback) {
        String value = getAttribute(node, name);
        if (value == null) return fallback;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static int[] readRgb(BufferedImage image) {
        int width = image.getWidth();
        int height = image.getHeight();
        return image.getRGB(0, 0, width, height, null, 0, width);
    }

    private static void setRgb(BufferedImage image, int[] pixels) {
        int width = image.getWidth();
        image.setRGB(0, 0, width, image.getHeight(), pixels, 0, width);
    }

    private static boolean isGif(String fileName) {
        return fileName.toLowerCase(Locale.ROOT).endsWith(".gif");
    }

    private static ResourceLocation buildLocation(String fileName) {
        String texId = fileName.contains(".")
                ? fileName.substring(0, fileName.lastIndexOf('.'))
                : fileName;
        if (texId.isEmpty() || !VALID_TEXTURE_PATH.matcher(texId).matches()) {
            LOGGER.error("Invalid texture ID from filename: {}", fileName);
            return null;
        }
        return new ResourceLocation("immersive_cinematics", texId);
    }

    /**
     * 查询已加载纹理的原始像素尺寸（{width, height}）；未加载/失败返回 null。
     * 供 OVERLAY 层按原图分辨率 × scale 百分比乘数渲染。
     */
    public static int[] getTextureSize(String fileName) {
        return sizeCache.get(fileName);
    }

    /** 获取 GIF 动图数据；非 GIF/未加载返回 null */
    public static GifAnimation getGif(String fileName) {
        return gifCache.get(fileName);
    }

    /** 清空纹理缓存（在资源重载时调用） */
    public static void clearCache() {
        for (GifAnimation gif : gifCache.values()) {
            gif.close();
        }
        gifCache.clear();
        textureCache.clear();
        sizeCache.clear();
        MISSING_REPORTED.clear();
    }
}
