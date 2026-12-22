package com.immersivecinematics.immersive_cinematics.media.video;

import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import paulscode.sound.ICodec;
import paulscode.sound.SoundBuffer;

import javax.sound.sampled.AudioFormat;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 视频音轨的 PCM 流：外部 ffmpeg 解码为 {@code s16le / 48kHz / 立体声}，经 stdout 管道按需读取。
 *
 * <p>1.12.2 适配：原版 1.12.2 没有 1.20+ 的 {@code AudioStream} / SoundEngine 自定义流接口，
 * 本类不再实现 {@code AudioStream}，改为供原版 Paulscode {@code SoundSystem} 的流式源使用：
 * {@link PcmCodec}（{@link ICodec}）从本类按块取 PCM，由 {@code SoundSystem} 的 StreamThread 喂给 OpenAL。
 * 读取线程在后台把 ffmpeg stdout 读入有界队列，{@link PcmCodec#read()} 非阻塞取块，不阻塞原版流线程。</p>
 *
 * 线程边界：
 * <ul>
 *   <li>构造与 {@link #close()} 在渲染线程调用；</li>
 *   <li>后台读取线程（daemon）把 ffmpeg stdout 读入有界队列；stderr 排空线程（daemon）只读不写；</li>
 *   <li>{@link PcmCodec} 的方法由原版 SoundSystem 的命令/流线程调用。</li>
 * </ul>
 *
 * 启动失败（<gameDir>/ffmpeg/ 无 ffmpeg / 进程起不来）不抛异常：流进入已关闭/EOF 状态，
 * 取块一律为空，原版声音系统据此直接结束该声音，画面播放不受影响。
 */
public final class ProcessPcmStream {

    private static final int SAMPLE_RATE = 48_000;
    private static final int CHANNELS = 2;
    private static final int BITS = 16;
    /** 每个 PCM 块字节数（48kHz 立体声 16bit 约 85ms；小于 Paulscode 默认 streamingBufferSize 131072）。 */
    private static final int CHUNK_SIZE = 16384;
    /** 一个 PCM 帧字节数（立体声 16bit = 4 字节）；OpenAL 的每个 buffer 必须帧对齐。 */
    private static final int PCM_FRAME_BYTES = CHANNELS * (BITS / 8);
    /** 后台读取队列容量：8 块约 0.68s，形成有界背压，ffmpeg 不会无界吃内存。 */
    private static final int QUEUE_CAPACITY = 8;
    private static final int STDERR_TAIL_LINES = 4;
    private static final long LOG_INTERVAL_MS = 60_000L;

    /** 48kHz / 16bit / 立体声 / 有符号 / 小端（ffmpeg s16le）。 */
    private static final AudioFormat FORMAT = new AudioFormat((float) SAMPLE_RATE, BITS, CHANNELS, true, false);

    /** 流式源 URL 路径前缀：{@code file:/icvideo/<key>}。 */
    private static final String URL_PREFIX = "/icvideo/";

    /** 活跃流注册表：SoundSystem 的 codec 只收到 URL，通过路径中的 key 找到对应流。 */
    private static final ConcurrentHashMap<String, ProcessPcmStream> ACTIVE =
            new ConcurrentHashMap<String, ProcessPcmStream>();

    private final Path path;
    private final Process process;
    private final InputStream stdout;
    private final Thread stderrThread;
    private final Thread readerThread;
    private final BlockingQueue<byte[]> queue = new ArrayBlockingQueue<byte[]>(QUEUE_CAPACITY);

    private volatile boolean closed;
    private volatile boolean eof;

    /**
     * 启动 ffmpeg 并从 {@code startSeconds} 起解码音轨。
     *
     * @param path         视频文件路径（原样传给 ffmpeg）
     * @param startSeconds 起播位置（秒，负数按 0 处理；&gt; 0.001 时才加 {@code -ss}）
     */
    public ProcessPcmStream(Path path, double startSeconds) {
        this.path = path;
        double seconds = Double.isFinite(startSeconds) ? Math.max(0.0, startSeconds) : 0.0;

        Process started = null;
        InputStream pipe = null;
        Thread drain = null;
        Thread reader = null;

        Path executable = Ffmpeg.ffmpeg();
        if (executable == null) {
            closed = true;
            eof = true;
            ErrorLog.warnRateLimited("VideoAudio", "pcm-ffmpeg-missing", LOG_INTERVAL_MS,
                    "未在 <gameDir>/ffmpeg/ 中找到 ffmpeg，视频音轨不可用：" + path);
        } else {
            Process launched = null;
            try {
                launched = new ProcessBuilder(buildCommand(executable, path, seconds)).start();
                final Process handle = launched;
                pipe = handle.getInputStream();
                Thread stderrDrain = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        drainStderr(handle);
                    }
                }, "IC-VideoAudio-stderr-" + fileName(path));
                stderrDrain.setDaemon(true);
                stderrDrain.start();
                drain = stderrDrain;
                final InputStream readPipe = pipe;
                Thread streamReader = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        readLoop(readPipe);
                    }
                }, "IC-VideoAudio-read-" + fileName(path));
                streamReader.setDaemon(true);
                streamReader.start();
                reader = streamReader;
                started = handle;
            } catch (IOException e) {
                if (launched != null) {
                    launched.destroy();
                }
                started = null;
                pipe = null;
                drain = null;
                reader = null;
                closed = true;
                eof = true;
                ErrorLog.warnRateLimited("VideoAudio", "pcm-start:" + path, LOG_INTERVAL_MS,
                        "启动 ffmpeg 音轨解码失败：" + path + " — " + e);
            }
        }

        this.process = started;
        this.stdout = pipe;
        this.stderrThread = drain;
        this.readerThread = reader;
    }

    /** 音频格式：48kHz / 16bit / 立体声 / 有符号 / 小端。 */
    public AudioFormat getFormat() {
        return FORMAT;
    }

    /** 非阻塞取一块 PCM（最多 {@link #CHUNK_SIZE} 字节）；暂无数据返回 {@code null}。 */
    public byte[] pollChunk() {
        return queue.poll();
    }

    /** 流是否已结束（后台读取线程退出或启动失败/已关闭）且缓冲队列已取空。 */
    public boolean isEndOfStream() {
        return eof && queue.isEmpty();
    }

    /**
     * 阻塞读完剩余全部 PCM（供 {@link ICodec#readAll()} 使用；流式播放不走此路径）。
     *
     * @return 剩余 PCM 字节；已关闭/无数据时可能为空数组
     */
    byte[] readAllBlocking() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (true) {
            byte[] chunk;
            try {
                chunk = queue.poll(100L, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            if (chunk != null) {
                out.write(chunk, 0, chunk.length);
                continue;
            }
            if (eof || closed) {
                break;
            }
        }
        return out.toByteArray();
    }

    /**
     * 幂等关闭：先 {@code destroy()}，仍存活则立即 {@code destroyForcibly()}；
     * 关闭 stdout 让阻塞中的读取线程退出，并清空队列。重复调用无副作用；构造失败时也安全。
     */
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        eof = true;
        queue.clear();

        Process running = process;
        if (running != null) {
            try {
                InputStream pipe = stdout;
                if (pipe != null) {
                    pipe.close();
                }
            } catch (IOException ignored) {
                // 进程已退出或管道已关闭
            }
            running.destroy();
            // 不等待进程退出：close 可能在渲染线程调用，等待会冻结界面。
            // 先 destroy，未退出则立即 destroyForcibly；读取/错误线程是 daemon，自行收尾。
            if (running.isAlive()) {
                running.destroyForcibly();
            }
        }

        Thread drain = stderrThread;
        if (drain != null) {
            drain.interrupt();
        }
        Thread reader = readerThread;
        if (reader != null) {
            reader.interrupt();
        }
    }

    /** 后台读取线程：把 ffmpeg stdout 按整块读满后入队（队列满时阻塞，形成背压）。 */
    private void readLoop(InputStream pipe) {
        if (pipe == null) {
            eof = true;
            return;
        }
        byte[] buffer = new byte[CHUNK_SIZE];
        int filled = 0;
        try {
            while (!closed) {
                int read = pipe.read(buffer, filled, buffer.length - filled);
                if (read < 0) {
                    enqueueTail(buffer, filled);
                    return;
                }
                if (read == 0) {
                    // 管道非阻塞返回 0 属异常路径，避免忙等
                    enqueueTail(buffer, filled);
                    return;
                }
                filled += read;
                if (filled == buffer.length) {
                    byte[] chunk = new byte[filled];
                    System.arraycopy(buffer, 0, chunk, 0, filled);
                    filled = 0;
                    if (!enqueue(chunk)) {
                        return;
                    }
                }
            }
        } catch (IOException e) {
            if (!closed) {
                ErrorLog.warnRateLimited("VideoAudio", "pcm-io:" + path, LOG_INTERVAL_MS,
                        "读取 ffmpeg 音轨数据失败：" + path + " — " + e);
            }
        } finally {
            eof = true;
        }
    }

    /** 把 EOF 前不足一整块的尾段按 PCM 帧对齐后入队（丢弃不足一帧的残留字节）。 */
    private void enqueueTail(byte[] buffer, int filled) {
        int aligned = filled - (filled % PCM_FRAME_BYTES);
        if (aligned <= 0) {
            return;
        }
        byte[] chunk = new byte[aligned];
        System.arraycopy(buffer, 0, chunk, 0, aligned);
        enqueue(chunk);
    }

    /** 入队一块 PCM；流关闭时返回 false（调用方据此结束读取线程）。 */
    private boolean enqueue(byte[] chunk) {
        while (!closed) {
            try {
                if (queue.offer(chunk, 100L, TimeUnit.MILLISECONDS)) {
                    return true;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return false;
    }

    /** 逐参数构造命令：ffmpeg -v error -nostdin [-ss t] -i path -vn -f s16le -ac 2 -ar 48000 pipe:1 */
    private static List<String> buildCommand(Path executable, Path path, double seconds) {
        List<String> command = new ArrayList<String>(16);
        command.add(executable.toString());
        command.add("-v");
        command.add("error");
        command.add("-nostdin");
        if (seconds > 0.001) {
            command.add("-ss");
            command.add(String.format(Locale.ROOT, "%.6f", seconds));
        }
        command.add("-i");
        command.add(path == null ? "" : path.toAbsolutePath().toString());
        command.add("-vn");
        command.add("-f");
        command.add("s16le");
        command.add("-ac");
        command.add("2");
        command.add("-ar");
        command.add("48000");
        command.add("pipe:1");
        return command;
    }

    /**
     * stderr 排空线程：必须读空，否则 ffmpeg 写满 stderr 管道后会阻塞。
     * 内容默认丢弃，仅保留尾部若干行用于非零退出码诊断。
     */
    private void drainStderr(Process running) {
        ArrayDeque<String> tail = new ArrayDeque<String>(STDERR_TAIL_LINES + 1);
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(running.getErrorStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                tail.addLast(line);
                while (tail.size() > STDERR_TAIL_LINES) {
                    tail.removeFirst();
                }
            }
        } catch (IOException ignored) {
            // 进程被销毁时读流中断，属正常关闭路径
        }
        if (closed) {
            return;
        }
        int exitCode;
        try {
            exitCode = running.exitValue();
        } catch (IllegalThreadStateException e) {
            return;
        }
        if (exitCode != 0) {
            ErrorLog.warnRateLimited("VideoAudio", "pcm-exit:" + path, LOG_INTERVAL_MS,
                    "ffmpeg 音轨解码退出码 " + exitCode + "：" + path + " — " + String.join(" | ", tail));
        }
    }

    private static String fileName(Path path) {
        if (path == null || path.getFileName() == null) {
            return "video";
        }
        return path.getFileName().toString();
    }

    // ===== 与原版 Paulscode SoundSystem 的流式源对接 =====

    /** 注册一个流到静态表（key 同时用于构造流式源 URL）。 */
    public static void register(String key, ProcessPcmStream stream) {
        if (key != null && stream != null) {
            ACTIVE.put(key, stream);
        }
    }

    /** 注销一个流（不关闭流；关闭由调用方负责）。 */
    public static void unregister(String key) {
        if (key != null) {
            ACTIVE.remove(key);
        }
    }

    /** 流式源 URL 的路径：{@code /icvideo/<key>}。 */
    public static String urlPath(String key) {
        return URL_PREFIX + key;
    }

    /**
     * 视频音轨 PCM 解码器（Paulscode {@link ICodec}）：从 {@code SoundSystem} 的流式源按块取 PCM。
     *
     * <p>由 {@code SoundSystemConfig.setCodec("pcm", PcmCodec.class)} 注册；实例通过反射无参构造，
     * 必须保持 public 与 public 无参构造。{@link #initialize(URL)} 从 URL 路径解析出注册 key，
     * 找到对应的 {@link ProcessPcmStream}；{@link #read()} 非阻塞取块，不阻塞原版流线程。</p>
     */
    public static final class PcmCodec implements ICodec {

        private ProcessPcmStream stream;
        private String key;
        private boolean initialized;
        private boolean endOfStream;
        private boolean reverse;

        public PcmCodec() {
        }

        @Override
        public void reverseByteOrder(boolean reverse) {
            this.reverse = reverse;
        }

        @Override
        public boolean initialize(URL url) {
            String urlPath = url == null ? null : url.getPath();
            if (urlPath == null || !urlPath.startsWith(URL_PREFIX)) {
                return false;
            }
            String lookup = urlPath.substring(URL_PREFIX.length());
            ProcessPcmStream found = ACTIVE.get(lookup);
            if (found == null) {
                return false;
            }
            this.stream = found;
            this.key = lookup;
            this.initialized = true;
            this.endOfStream = false;
            return true;
        }

        @Override
        public boolean initialized() {
            return initialized;
        }

        @Override
        public SoundBuffer read() {
            ProcessPcmStream current = stream;
            if (!initialized || current == null) {
                return null;
            }
            byte[] chunk = current.pollChunk();
            if (chunk == null) {
                if (current.isEndOfStream()) {
                    endOfStream = true;
                }
                return null;
            }
            if (reverse) {
                reverseBytes(chunk);
            }
            return new SoundBuffer(chunk, FORMAT);
        }

        @Override
        public SoundBuffer readAll() {
            ProcessPcmStream current = stream;
            if (!initialized || current == null) {
                return null;
            }
            byte[] all = current.readAllBlocking();
            if (current.isEndOfStream()) {
                endOfStream = true;
            }
            if (all == null || all.length == 0) {
                return null;
            }
            if (reverse) {
                reverseBytes(all);
            }
            return new SoundBuffer(all, FORMAT);
        }

        @Override
        public boolean endOfStream() {
            return endOfStream;
        }

        @Override
        public void cleanup() {
            ProcessPcmStream current = stream;
            String currentKey = key;
            stream = null;
            key = null;
            initialized = false;
            endOfStream = true;
            if (current != null) {
                if (currentKey != null) {
                    ACTIVE.remove(currentKey, current);
                }
                current.close();
            }
        }

        @Override
        public AudioFormat getAudioFormat() {
            return FORMAT;
        }

        /** 16bit 样本字节序反转（仅在 SoundSystemConfig 要求大端时启用）。 */
        private static void reverseBytes(byte[] data) {
            for (int i = 0; i + 1 < data.length; i += 2) {
                byte tmp = data[i];
                data[i] = data[i + 1];
                data[i + 1] = tmp;
            }
        }
    }
}
