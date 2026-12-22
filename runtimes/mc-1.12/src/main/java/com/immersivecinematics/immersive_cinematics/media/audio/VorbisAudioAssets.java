package com.immersivecinematics.immersive_cinematics.media.audio;

import com.immersivecinematics.immersive_cinematics.media.video.Ffmpeg;
import com.jcraft.jogg.Packet;
import com.jcraft.jogg.Page;
import com.jcraft.jogg.StreamState;
import com.jcraft.jogg.SyncState;
import com.jcraft.jorbis.Comment;
import com.jcraft.jorbis.Info;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * Vorbis 素材准备：把 AUDIO 文件源变成「可直接流式读取的 Vorbis」。
 *
 * <ul>
 *   <li>源文件本身是有效 Vorbis（单/双声道）：直接返回源路径，不复制、不转码。</li>
 *   <li>多声道 Vorbis、WAV / MP3 / AAC / FLAC / M4A / Opus / WMA / 非 Vorbis Ogg：用
 *       {@code <gameDir>/ffmpeg/ffmpeg} 转成 2 声道 Vorbis 并缓存；缺少 ffmpeg 或缺少 Vorbis 编码器时
 *       以 {@link AudioAssetException} 异常完成，不返回可用/降级结果。</li>
 *   <li>缓存只按源绝对路径身份 + 文件长度 + 修改时间失效，不读取文件内容做摘要；缓存条目另有
 *       元数据文件记录完整源路径，命中时先校验元数据，再校验完整 Ogg 页链与结束页。</li>
 * </ul>
 *
 * <p>线程边界：{@link #prepare(Path)} 立即返回 future，所有文件读写、Vorbis 头部/页链校验与
 * FFmpeg 进程都在 daemon 工作线程执行；本类不接触渲染线程，除读取游戏目录用于缓存定位外
 * 不访问 Minecraft 客户端状态。失败只通过 future 的异常交给渲染线程侧展示。</p>
 *
 * <p>1.12.2 适配：没有 LWJGL3 STB Vorbis，也没有 1.13+ 资源管理器接口；头部校验改用 1.12.2 自带的
 * JOrbis（{@code com.jcraft.jogg} / {@code com.jcraft.jorbis}，与 {@link VorbisAudioStream} 同一套
 * 解码库），时长与完整页链由本类的 Ogg 页扫描（{@link FileChannel}）给出。</p>
 */
public final class VorbisAudioAssets {

    /** 可直接流式读取的 Vorbis 素材；{@code durationSeconds} 不可知时为 {@link Double#NaN}。 */
    public static final class Prepared {

        private final Path path;
        private final double durationSeconds;

        public Prepared(Path path, double durationSeconds) {
            this.path = path;
            this.durationSeconds = durationSeconds;
        }

        public Path path() {
            return path;
        }

        public double durationSeconds() {
            return durationSeconds;
        }
    }

    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/VorbisAssets");

    private static final int STDERR_TAIL_LINES = 6;
    private static final int MAX_BASE_NAME = 48;
    private static final int MAX_OPENAL_CHANNELS = 2;
    private static final int OGG_BUFFER_SIZE = 8192;
    private static final String CACHE_META_HEADER = "ic-audio-cache=1";
    private static final String SUPPORTED_FORMATS = "ogg/wav/mp3/aac/flac/m4a/opus/wma/oga/ogx";
    private static final char[] HEX = "0123456789abcdef".toCharArray();
    private static final File DEV_NULL = new File(
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win") ? "NUL" : "/dev/null");

    /** 只接受这些扩展名，避免把任意二进制资源送进 ffmpeg（内容仍需通过 Vorbis 校验）。 */
    private static final Set<String> SUPPORTED_EXTENSIONS = new HashSet<>(Arrays.asList(
            "ogg", "wav", "mp3", "aac", "flac", "m4a", "opus", "wma", "oga", "ogx"));

    /** 准备线程：ffmpeg 进程与磁盘 IO 都在这两个 daemon 线程上排队，不占用渲染线程。 */
    private static final ExecutorService WORKER = Executors.newFixedThreadPool(2, daemonFactory("IC-VorbisPrepare"));

    private VorbisAudioAssets() {
    }

    /**
     * 异步准备素材：立即返回 future，结果只可能是可直接流式读取的 Vorbis。
     *
     * @param source 文件音源（可为相对路径；内部按绝对路径归一化）
     * @return 成功 = Vorbis 路径与可知的实际时长；失败 = {@link AudioAssetException} 异常完成
     */
    public static CompletableFuture<Prepared> prepare(Path source) {
        CompletableFuture<Prepared> future = new CompletableFuture<>();
        try {
            WORKER.execute(() -> {
                try {
                    future.complete(prepareNow(source));
                } catch (Throwable t) {
                    AudioAssetException error = t instanceof AudioAssetException
                            ? (AudioAssetException) t
                            : new AudioAssetException(source, describe(t), t);
                    // 失败只通过异常交给渲染线程侧；不在这里产生第二条可见错误。
                    future.completeExceptionally(error);
                }
            });
        } catch (RuntimeException e) {
            future.completeExceptionally(new AudioAssetException(
                    source, "无法提交 Vorbis 准备任务：" + describe(e), e));
        }
        return future;
    }

    private static Prepared prepareNow(Path source) {
        if (source == null) {
            throw new AudioAssetException(null, "音频源路径为空");
        }
        Path file = source.toAbsolutePath().normalize();
        if (!Files.isRegularFile(file)) {
            throw new AudioAssetException(file, "音频文件不存在");
        }
        String extension = extensionOf(file);
        if (!SUPPORTED_EXTENSIONS.contains(extension)) {
            throw new AudioAssetException(file, "不支持的音频格式（支持 " + SUPPORTED_FORMATS + "）");
        }

        // 源元数据只取一次快照；缓存命名、缓存元数据与生成后的返回检查都使用同一份快照。
        // 若准备期间源文件发生变化，重试一次；仍变化则不返回任何已过期结果。
        SourceChangedException lastChange = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            SourceSnapshot snapshot;
            try {
                snapshot = SourceSnapshot.capture(file);
            } catch (IOException e) {
                throw new AudioAssetException(file, "读取素材元数据失败：" + describe(e), e);
            }
            try {
                return prepareSnapshot(snapshot);
            } catch (SourceChangedException e) {
                lastChange = e;
            }
        }
        throw new AudioAssetException(file,
                "源文件在准备期间持续变化，无法得到一致的 Vorbis 素材", lastChange);
    }

    private static Prepared prepareSnapshot(SourceSnapshot snapshot) {
        Path file = snapshot.file();
        AudioAssetException directFailure;
        if (isOggContainerExtension(extensionOf(file))) {
            try {
                ProbeResult probe = probeVorbis(file, false);
                if (probe.channels() <= MAX_OPENAL_CHANNELS) {
                    ensureUnchanged(snapshot);
                    return new Prepared(file, probe.durationSeconds());
                }
                directFailure = new AudioAssetException(file,
                        "Vorbis 为 " + probe.channels() + " 声道，Minecraft 仅支持单/双声道");
            } catch (AudioAssetException e) {
                directFailure = e;
            }
        } else {
            directFailure = new AudioAssetException(file,
                    "源格式 ." + extensionOf(file) + " 不能直接作为 Vorbis 流播放");
        }

        // 缓存定位不依赖 ffmpeg：即使 ffmpeg 已被移除，已有有效缓存仍可直接使用。
        CacheFiles cache = cacheFiles(snapshot);
        Double cachedDuration = readCache(cache, snapshot);
        if (cachedDuration != null) {
            ensureUnchanged(snapshot);
            LOGGER.debug("vorbis cache hit: source={} cache={} duration={}",
                    file, cache.audio(), cachedDuration);
            return new Prepared(cache.audio(), cachedDuration);
        }

        Path ffmpeg = Ffmpeg.ffmpeg();
        if (ffmpeg == null) {
            throw new AudioAssetException(file, directFailure.reason()
                    + "；缺少可用的 ffmpeg（<游戏目录>/ffmpeg/），无法转换为 Vorbis");
        }
        return transcode(snapshot, ffmpeg, cache);
    }

    /**
     * 用 JOrbis 校验 Vorbis 头部并读取声道数，再扫描 Ogg 页链得到时长。
     *
     * @param requireComplete 缓存/转码产物必须能确定完整时长，并且完整 Ogg 页链以结束页收尾；
     *                        用户源允许未知时长（返回 {@link Double#NaN}）
     */
    private static ProbeResult probeVorbis(Path file, boolean requireComplete) {
        VorbisHeader header = probeVorbisHeader(file);
        int sampleRate = header.sampleRate;
        int channels = header.channels;
        if (sampleRate <= 0 || channels <= 0 || channels > 8) {
            throw new AudioAssetException(file,
                    "Vorbis 元数据无效（采样率 " + sampleRate + "，声道 " + channels + "）");
        }

        long samples = scanOggSamples(file, requireComplete);
        if (samples <= 0) {
            if (requireComplete) {
                throw new AudioAssetException(file, "Vorbis 缺少完整时长信息（缓存可能残缺）");
            }
            return new ProbeResult(Double.NaN, channels);
        }
        return new ProbeResult((double) samples / (double) sampleRate, channels);
    }

    /** 用 JOrbis 读取并校验 Vorbis 标识头 + 注释头 + 建立头；失败抛带原因的素材异常。 */
    private static VorbisHeader probeVorbisHeader(Path file) {
        InputStream input = null;
        SyncState sync = new SyncState();
        StreamState stream = new StreamState();
        Page page = new Page();
        Packet packet = new Packet();
        Info info = new Info();
        Comment comment = new Comment();
        try {
            input = Files.newInputStream(file);
            sync.init();
            info.init();
            comment.init();

            if (!readOggPage(sync, input, page)) {
                throw new AudioAssetException(file, "不是 Ogg 流");
            }
            stream.init(page.serialno());
            if (stream.pagein(page) < 0) {
                throw new AudioAssetException(file, "Ogg 起始页无效");
            }
            if (stream.packetout(packet) != 1 || info.synthesis_headerin(comment, packet) < 0) {
                throw new AudioAssetException(file, "不是 Vorbis 音频（可能为 Opus/FLAC 等 Ogg 流）");
            }
            int headers = 1;
            while (headers < 3) {
                int packetResult = stream.packetout(packet);
                if (packetResult == 0) {
                    if (!readOggPage(sync, input, page)) {
                        throw new AudioAssetException(file, "Vorbis 头部不完整（文件可能被截断）");
                    }
                    if (stream.pagein(page) < 0) {
                        throw new AudioAssetException(file, "Ogg 头部页无效");
                    }
                    continue;
                }
                if (packetResult < 0) {
                    throw new AudioAssetException(file, "Vorbis 头部无效");
                }
                if (info.synthesis_headerin(comment, packet) < 0) {
                    throw new AudioAssetException(file, "Vorbis 头部无效");
                }
                headers++;
            }
            return new VorbisHeader(info.channels, info.rate);
        } catch (IOException e) {
            throw new AudioAssetException(file, "读取 Vorbis 头部失败：" + describe(e), e);
        } finally {
            if (input != null) {
                try {
                    input.close();
                } catch (IOException ignored) {
                    // 关闭失败不掩盖原始错误
                }
            }
            stream.clear();
            info.clear();
            sync.clear();
        }
    }

    private static boolean readOggPage(SyncState sync, InputStream input, Page page) throws IOException {
        while (true) {
            int result = sync.pageout(page);
            if (result == 1) {
                return true;
            }
            int index = sync.buffer(OGG_BUFFER_SIZE);
            byte[] data = sync.data;
            int read = input.read(data, index, OGG_BUFFER_SIZE);
            if (read <= 0) {
                return false;
            }
            sync.wrote(read);
        }
    }

    /**
     * 命中缓存只在元数据与源快照一致、且完整 Vorbis 校验通过后成立。
     *
     * <p>旧条目无效时只当作 miss，由后续成功转码原子替换共享目标；不删除缓存目标，
     * 避免删掉另一准备线程刚原子替换成功的有效产物。各自的临时文件仍由创建者清理。</p>
     */
    private static Double readCache(CacheFiles cache, SourceSnapshot snapshot) {
        if (!Files.isRegularFile(cache.audio()) || !Files.isRegularFile(cache.metadata())) {
            return null;
        }

        CacheMetadata metadata = readMetadata(cache.metadata());
        if (metadata == null || !metadata.matches(snapshot)) {
            LOGGER.warn("忽略与源不匹配的 Vorbis 缓存 {}（元数据缺失或已过期，按 miss 重建）", cache.audio());
            return null;
        }

        try {
            ProbeResult probe = probeVorbis(cache.audio(), true);
            if (probe.channels() > MAX_OPENAL_CHANNELS) {
                throw new AudioAssetException(cache.audio(),
                        "缓存 Vorbis 为 " + probe.channels() + " 声道，无法直接播放");
            }
            return probe.durationSeconds();
        } catch (AudioAssetException e) {
            LOGGER.warn("忽略无效 Vorbis 缓存 {}：{}（按 miss 重建）", cache.audio(), e.reason());
            return null;
        }
    }

    private static Prepared transcode(SourceSnapshot snapshot, Path ffmpeg, CacheFiles cache) {
        Path tempAudio = null;
        Path tempMetadata = null;
        Path directory = cache.audio().getParent();
        try {
            Files.createDirectories(directory);
            tempAudio = Files.createTempFile(directory, ".vorbis-", ".tmp");
            try {
                encode(ffmpeg, snapshot.file(), tempAudio);
            } catch (AudioAssetException e) {
                // 源在转码期间变化时优先按“过期”重试，而不是把它当成素材本身损坏。
                ensureUnchanged(snapshot);
                throw e;
            }
            ensureUnchanged(snapshot);

            double duration;
            try {
                ProbeResult probe = probeVorbis(tempAudio, true);
                if (probe.channels() > MAX_OPENAL_CHANNELS) {
                    throw new AudioAssetException(snapshot.file(),
                            "FFmpeg 输出的 Vorbis 声道数异常：" + probe.channels());
                }
                duration = probe.durationSeconds();
            } catch (AudioAssetException e) {
                ensureUnchanged(snapshot);
                throw new AudioAssetException(snapshot.file(),
                        "FFmpeg 输出的 Vorbis 不可用：" + e.reason());
            }

            // 转码可能持续数秒：写缓存前确认源仍是同一份内容。
            ensureUnchanged(snapshot);

            tempMetadata = Files.createTempFile(directory, ".vorbis-meta-", ".tmp");
            writeMetadata(tempMetadata, snapshot);

            // 元数据先落位、音频后落位：读者最多看到「新元数据 + 旧音频」，两者的缓存名都绑定同一份
            // 源快照；不会因为配对暂缺而误删另一线程刚写好的文件。
            moveAtomically(tempMetadata, cache.metadata());
            tempMetadata = null;
            moveAtomically(tempAudio, cache.audio());
            tempAudio = null;

            // 移动后再确认一次；已过期结果不返回（缓存名绑定旧 mtime/length，不会被新源命中）。
            ensureUnchanged(snapshot);
            LOGGER.debug("vorbis cache built: source={} cache={} duration={}",
                    snapshot.file(), cache.audio(), duration);
            return new Prepared(cache.audio(), duration);
        } catch (SourceChangedException e) {
            throw e;
        } catch (IOException e) {
            // 并发准备可能已经写出同一份有效缓存；写入失败时再按完整校验读一次，仍无效才报错。
            Double concurrent = readCache(cache, snapshot);
            if (concurrent != null) {
                ensureUnchanged(snapshot);
                return new Prepared(cache.audio(), concurrent);
            }
            throw new AudioAssetException(snapshot.file(),
                    "写入 Vorbis 缓存失败：" + describe(e), e);
        } finally {
            deleteQuietly(tempAudio);
            deleteQuietly(tempMetadata);
        }
    }

    private static void encode(Path ffmpeg, Path source, Path output) {
        ProcessResult primary = runFfmpeg(ffmpeg, source, output, "libvorbis", false);
        if (primary.exitCode() == 0) {
            return;
        }
        if (!isMissingEncoder(primary.stderr(), "libvorbis")) {
            // 普通转换失败（源无效 / 参数不支持 / 磁盘错误等）不能误报成缺编码器。
            throw ffmpegFailure(source, primary);
        }

        // 没有 libvorbis 时退到 FFmpeg 自带 vorbis 编码器（实验性）；两者都没有 = 明确报错。
        deleteOutput(source, output);
        ProcessResult fallback = runFfmpeg(ffmpeg, source, output, "vorbis", true);
        if (fallback.exitCode() == 0) {
            return;
        }
        if (isMissingEncoder(fallback.stderr(), "vorbis")) {
            throw new AudioAssetException(source,
                    "FFmpeg 缺少支持 Vorbis 编码的编码器（libvorbis / vorbis 均不可用）："
                            + fallback.stderr());
        }
        throw ffmpegFailure(source, fallback, "libvorbis 不可用，回退到原生 vorbis 仍失败");
    }

    private static ProcessResult runFfmpeg(Path ffmpeg, Path source, Path output,
                                           String encoder, boolean experimental) {
        List<String> command = new ArrayList<>(24);
        command.add(ffmpeg.toString());
        command.add("-v");
        command.add("error");
        command.add("-nostdin");
        command.add("-y");
        command.add("-i");
        command.add(source.toString());
        command.add("-map");
        command.add("0:a:0");
        command.add("-vn");
        command.add("-sn");
        command.add("-dn");
        command.add("-ac");
        command.add("2");
        command.add("-ar");
        command.add("48000");
        command.add("-c:a");
        command.add(encoder);
        if (experimental) {
            // 原生 vorbis 编码器只作为无 libvorbis 时的兜底；不追加它未必支持的量化选项。
            command.add("-strict");
            command.add("-2");
        } else {
            command.add("-q:a");
            command.add("5");
        }
        command.add("-f");
        command.add("ogg");
        command.add(output.toString());

        Process process = null;
        try {
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.redirectOutput(ProcessBuilder.Redirect.to(DEV_NULL));
            process = builder.start();

            ArrayDeque<String> tail = new ArrayDeque<>(STDERR_TAIL_LINES + 1);
            Process running = process;
            Thread stderrThread = new Thread(() -> drainStderr(running, tail),
                    "IC-VorbisFFmpeg-stderr");
            stderrThread.setDaemon(true);
            stderrThread.start();

            int exitCode = process.waitFor();
            joinQuietly(stderrThread, 500L);
            return new ProcessResult(exitCode, tailText(tail));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            destroy(process);
            throw new AudioAssetException(source, "FFmpeg 转换被中断", e);
        } catch (IOException e) {
            destroy(process);
            throw new AudioAssetException(source, "无法启动 ffmpeg 转换：" + describe(e), e);
        }
    }

    private static AudioAssetException ffmpegFailure(Path source, ProcessResult result) {
        return new AudioAssetException(source,
                "FFmpeg 转换失败（退出码 " + result.exitCode() + "）：" + result.stderr());
    }

    private static AudioAssetException ffmpegFailure(Path source, ProcessResult result, String prefix) {
        return new AudioAssetException(source,
                prefix + "（退出码 " + result.exitCode() + "）：" + result.stderr());
    }

    /** 只把「FFmpeg 不认识该编码器」判为缺失，普通转换错误继续按原样上报。 */
    private static boolean isMissingEncoder(String stderr, String encoder) {
        String lower = stderr.toLowerCase(Locale.ROOT);
        String name = encoder.toLowerCase(Locale.ROOT);
        return lower.contains("unknown encoder '" + name + "'")
                || lower.contains("unknown encoder " + name)
                || lower.contains("encoder (codec " + name + ") not found")
                || lower.contains("encoder '" + name + "' not found")
                || lower.contains("encoder " + name + " not found");
    }

    private static void deleteOutput(Path source, Path output) {
        try {
            Files.deleteIfExists(output);
        } catch (IOException e) {
            throw new AudioAssetException(source, "清理失败的转换产物时出错：" + describe(e), e);
        }
    }

    private static void drainStderr(Process process, ArrayDeque<String> tail) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                synchronized (tail) {
                    if (tail.size() == STDERR_TAIL_LINES) {
                        tail.removeFirst();
                    }
                    tail.addLast(line);
                }
            }
        } catch (IOException ignored) {
            // 进程被销毁时读取失败属正常收尾
        }
    }

    private static String tailText(ArrayDeque<String> tail) {
        synchronized (tail) {
            if (tail.isEmpty()) {
                return "<无 stderr 输出>";
            }
            return String.join(" | ", tail);
        }
    }

    private static void joinQuietly(Thread thread, long millis) {
        try {
            thread.join(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void destroy(Process process) {
        if (process == null) {
            return;
        }
        process.destroy();
        try {
            if (!process.waitFor(500L, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
    }

    /**
     * 缓存目标：{@code <gameDir>/immersive_cinematics/cache/audio/<name>-<pathDigest>-<mtime>-<length>.ogg}
     * 与同名 {@code .meta}。路径摘要只用于存放位置，不读取文件内容；{@code .meta} 记录完整源路径，
     * 命中时按绝对路径 + 文件长度 + 修改时间校验，避免同名/同长/同 mtime 的不同素材互相串用。
     */
    private static CacheFiles cacheFiles(SourceSnapshot snapshot) {
        Path gameDir = gameDirectory();
        if (gameDir == null) {
            throw new AudioAssetException(snapshot.file(), "无法定位游戏目录，不能缓存 Vorbis 素材");
        }

        String base = sanitizeBaseName(fileNameOf(snapshot.file()));
        String stem = base + "-" + pathDigest(snapshot.identity())
                + "-" + snapshot.modified() + "-" + snapshot.length();
        Path directory = gameDir.resolve("immersive_cinematics")
                .resolve("cache")
                .resolve("audio");
        return new CacheFiles(directory.resolve(stem + ".ogg"), directory.resolve(stem + ".meta"));
    }

    private static Path gameDirectory() {
        try {
            Minecraft minecraft = Minecraft.getMinecraft();
            if (minecraft == null) {
                return null;
            }
            File directory = minecraft.gameDir;
            return directory == null ? null : directory.toPath().toAbsolutePath().normalize();
        } catch (Throwable t) {
            // 专用服务器 / 极早期初始化：没有客户端目录，缓存不可用。
            return null;
        }
    }

    /**
     * 完整源路径的 128 位摘要，仅用于缓存文件名的存放位置；不读取源文件内容。
     * 真正的无歧义判定由 {@code .meta} 中的完整路径承担。
     */
    private static String pathDigest(String identity) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(identity.getBytes(StandardCharsets.UTF_8));
            char[] out = new char[32];
            for (int i = 0; i < 16; i++) {
                int value = digest[i] & 0xFF;
                out[i * 2] = HEX[value >>> 4];
                out[i * 2 + 1] = HEX[value & 0x0F];
            }
            return new String(out);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private static CacheMetadata readMetadata(Path metadataPath) {
        try {
            List<String> lines = Files.readAllLines(metadataPath, StandardCharsets.UTF_8);
            if (lines.isEmpty() || !CACHE_META_HEADER.equals(lines.get(0).trim())) {
                return null;
            }
            String source = null;
            long length = -1;
            long modified = -1;
            for (int i = 1; i < lines.size(); i++) {
                String line = lines.get(i);
                int equals = line.indexOf('=');
                if (equals < 0) {
                    continue;
                }
                String key = line.substring(0, equals).trim();
                String value = line.substring(equals + 1).trim();
                switch (key) {
                    case "source64":
                        source = new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8);
                        break;
                    case "length":
                        length = Long.parseLong(value);
                        break;
                    case "modified":
                        modified = Long.parseLong(value);
                        break;
                    default:
                        // 未知字段忽略，便于以后扩展
                        break;
                }
            }
            return source == null ? null : new CacheMetadata(source, length, modified);
        } catch (IOException | IllegalArgumentException e) {
            return null;
        }
    }

    private static void writeMetadata(Path metadataPath, SourceSnapshot snapshot) throws IOException {
        String encodedPath = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(snapshot.identity().getBytes(StandardCharsets.UTF_8));
        String text = CACHE_META_HEADER + "\n"
                + "source64=" + encodedPath + "\n"
                + "length=" + snapshot.length() + "\n"
                + "modified=" + snapshot.modified() + "\n";
        Files.write(metadataPath, text.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 扫描 Ogg 页链并累计结束页的 granule position（总采样数）。
     *
     * <p>{@code requireComplete} 为 true 时校验完整页链（每个逻辑流序号连续、有起始页、最后所有流都以
     * EOS 结束页收尾），任何结构问题都抛 {@link AudioAssetException}；为 false 时结构不完整/截断只返回
     * {@code -1}（调用方按未知时长处理），不拒绝用户源。</p>
     */
    private static long scanOggSamples(Path file, boolean requireComplete) {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            // 每页都用同一文件句柄的当前长度作为 body 的绝对上界；不依赖 InputStream.skip 跨越 EOF 的语义。
            ByteBuffer header = ByteBuffer.allocate(27);
            ByteBuffer table = ByteBuffer.allocate(255);
            Map<Integer, Long> sequences = new HashMap<>();
            Set<Integer> ended = new HashSet<>();
            Map<Integer, Long> lastGranule = new HashMap<>();
            boolean anyPage = false;

            while (true) {
                header.clear();
                int read = readFully(channel, header);
                if (read == 0) {
                    break;
                }
                if (read < header.capacity()) {
                    if (requireComplete) {
                        throw new AudioAssetException(file, "Ogg 页头不完整（文件可能被截断）");
                    }
                    return -1L;
                }
                byte[] headerBytes = header.array();
                if (headerBytes[0] != 'O' || headerBytes[1] != 'g'
                        || headerBytes[2] != 'g' || headerBytes[3] != 'S') {
                    if (requireComplete) {
                        throw new AudioAssetException(file, "Ogg 页链损坏（缺少页起始标记）");
                    }
                    return -1L;
                }
                if (headerBytes[4] != 0) {
                    if (requireComplete) {
                        throw new AudioAssetException(file, "不支持的 Ogg 版本：" + headerBytes[4]);
                    }
                    return -1L;
                }

                int flags = headerBytes[5] & 0xFF;
                long granule = readLongLE(headerBytes, 6);
                int serial = readIntLE(headerBytes, 14);
                long sequence = Integer.toUnsignedLong(readIntLE(headerBytes, 18));
                int segments = headerBytes[26] & 0xFF;
                table.clear();
                table.limit(segments);
                int tableRead = readFully(channel, table);
                if (tableRead < segments) {
                    if (requireComplete) {
                        throw new AudioAssetException(file, "Ogg 段表不完整（文件可能被截断）");
                    }
                    return -1L;
                }
                byte[] tableBytes = table.array();

                Long previous = sequences.get(serial);
                if (previous == null) {
                    if ((flags & 0x02) == 0) {
                        if (requireComplete) {
                            throw new AudioAssetException(file, "Ogg 逻辑流缺少起始页");
                        }
                        return -1L;
                    }
                } else {
                    if (ended.contains(serial)) {
                        if (requireComplete) {
                            throw new AudioAssetException(file, "Ogg 结束页之后仍有数据");
                        }
                        return -1L;
                    }
                    if (sequence != previous + 1L) {
                        if (requireComplete) {
                            throw new AudioAssetException(file,
                                    "Ogg 页链不连续（序号 " + previous + " → " + sequence + "）");
                        }
                        return -1L;
                    }
                }
                sequences.put(serial, sequence);
                if (granule >= 0L) {
                    lastGranule.put(serial, granule);
                }
                if ((flags & 0x04) != 0) {
                    ended.add(serial);
                }

                long bodyLength = 0L;
                for (int i = 0; i < segments; i++) {
                    bodyLength += tableBytes[i] & 0xFF;
                }
                long bodyStart = channel.position();
                long size = channel.size();
                if (bodyLength > size - bodyStart) {
                    if (requireComplete) {
                        throw new AudioAssetException(file, "Ogg 页数据不完整（文件可能被截断）");
                    }
                    return -1L;
                }
                channel.position(bodyStart + bodyLength);
                anyPage = true;
            }

            if (!anyPage) {
                if (requireComplete) {
                    throw new AudioAssetException(file, "Ogg 文件为空");
                }
                return -1L;
            }
            if (ended.size() != sequences.size()) {
                if (requireComplete) {
                    throw new AudioAssetException(file, "Ogg 缺少结束页（文件可能被截断）");
                }
                return -1L;
            }
            long samples = 0L;
            for (Integer streamSerial : ended) {
                Long granule = lastGranule.get(streamSerial);
                if (granule == null || granule < 0L) {
                    return -1L;
                }
                samples += granule;
            }
            return samples;
        } catch (IOException e) {
            throw new AudioAssetException(file, "读取 Ogg 页链失败：" + describe(e), e);
        }
    }

    /** 读到缓冲区填满或 EOF；返回实际字节数。EOF 之前不足一页时由调用方判为截断。 */
    private static int readFully(FileChannel channel, ByteBuffer buffer) throws IOException {
        int total = 0;
        while (buffer.hasRemaining()) {
            int read = channel.read(buffer);
            if (read <= 0) {
                break;
            }
            total += read;
        }
        return total;
    }

    private static int readIntLE(byte[] bytes, int offset) {
        return (bytes[offset] & 0xFF)
                | ((bytes[offset + 1] & 0xFF) << 8)
                | ((bytes[offset + 2] & 0xFF) << 16)
                | ((bytes[offset + 3] & 0xFF) << 24);
    }

    private static long readLongLE(byte[] bytes, int offset) {
        return ((long) bytes[offset] & 0xFFL)
                | (((long) bytes[offset + 1] & 0xFFL) << 8)
                | (((long) bytes[offset + 2] & 0xFFL) << 16)
                | (((long) bytes[offset + 3] & 0xFFL) << 24)
                | (((long) bytes[offset + 4] & 0xFFL) << 32)
                | (((long) bytes[offset + 5] & 0xFFL) << 40)
                | (((long) bytes[offset + 6] & 0xFFL) << 48)
                | (((long) bytes[offset + 7] & 0xFFL) << 56);
    }

    private static void ensureUnchanged(SourceSnapshot snapshot) {
        if (!snapshot.stillCurrent()) {
            throw new SourceChangedException(snapshot.file());
        }
    }

    private static void deleteQuietly(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            LOGGER.warn("删除缓存文件失败: {}", file, e);
        }
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target,
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static String extensionOf(Path file) {
        String name = fileNameOf(file);
        int dot = name.lastIndexOf('.');
        return dot < 0 || dot == name.length() - 1
                ? ""
                : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    /** 可能承载 Vorbis 的 Ogg 容器扩展名；其它扩展名直接走 FFmpeg，避免 JOrbis 误报“打不开”。 */
    private static boolean isOggContainerExtension(String extension) {
        return extension.equals("ogg") || extension.equals("oga") || extension.equals("ogx");
    }

    private static String fileNameOf(Path file) {
        Path name = file.getFileName();
        return name == null ? "audio" : name.toString();
    }

    private static String sanitizeBaseName(String name) {
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        StringBuilder out = new StringBuilder(Math.min(base.length(), MAX_BASE_NAME));
        for (int i = 0; i < base.length() && out.length() < MAX_BASE_NAME; i++) {
            char c = base.charAt(i);
            boolean safe = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-';
            out.append(safe ? c : '_');
        }
        return out.length() == 0 ? "audio" : out.toString();
    }

    private static String describe(Throwable t) {
        String message = t.getMessage();
        return message == null || message.isEmpty() ? t.getClass().getSimpleName() : message;
    }

    private static ThreadFactory daemonFactory(String name) {
        return runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        };
    }

    private static final class VorbisHeader {

        private final int channels;
        private final int sampleRate;

        private VorbisHeader(int channels, int sampleRate) {
            this.channels = channels;
            this.sampleRate = sampleRate;
        }
    }

    private static final class ProbeResult {

        private final double durationSeconds;
        private final int channels;

        private ProbeResult(double durationSeconds, int channels) {
            this.durationSeconds = durationSeconds;
            this.channels = channels;
        }

        double durationSeconds() {
            return durationSeconds;
        }

        int channels() {
            return channels;
        }
    }

    private static final class SourceSnapshot {

        private final Path file;
        private final String identity;
        private final long length;
        private final long modified;

        private SourceSnapshot(Path file, String identity, long length, long modified) {
            this.file = file;
            this.identity = identity;
            this.length = length;
            this.modified = modified;
        }

        static SourceSnapshot capture(Path file) throws IOException {
            BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
            if (!attributes.isRegularFile()) {
                throw new IOException("不是普通文件");
            }
            return new SourceSnapshot(file, file.toString(),
                    attributes.size(), attributes.lastModifiedTime().toMillis());
        }

        Path file() {
            return file;
        }

        String identity() {
            return identity;
        }

        long length() {
            return length;
        }

        long modified() {
            return modified;
        }

        boolean stillCurrent() {
            try {
                SourceSnapshot now = capture(file);
                return now.length == length
                        && now.modified == modified
                        && now.identity.equals(identity);
            } catch (IOException e) {
                return false;
            }
        }
    }

    private static final class CacheFiles {

        private final Path audio;
        private final Path metadata;

        private CacheFiles(Path audio, Path metadata) {
            this.audio = audio;
            this.metadata = metadata;
        }

        Path audio() {
            return audio;
        }

        Path metadata() {
            return metadata;
        }
    }

    private static final class CacheMetadata {

        private final String source;
        private final long length;
        private final long modified;

        private CacheMetadata(String source, long length, long modified) {
            this.source = source;
            this.length = length;
            this.modified = modified;
        }

        boolean matches(SourceSnapshot snapshot) {
            return length == snapshot.length()
                    && modified == snapshot.modified()
                    && source.equals(snapshot.identity());
        }
    }

    private static final class SourceChangedException extends RuntimeException {

        private SourceChangedException(Path source) {
            super("源文件在准备期间发生变化: " + source);
        }
    }

    private static final class ProcessResult {

        private final int exitCode;
        private final String stderr;

        private ProcessResult(int exitCode, String stderr) {
            this.exitCode = exitCode;
            this.stderr = stderr;
        }

        int exitCode() {
            return exitCode;
        }

        String stderr() {
            return stderr;
        }
    }
}
