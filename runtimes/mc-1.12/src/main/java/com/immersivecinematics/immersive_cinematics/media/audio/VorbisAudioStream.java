package com.immersivecinematics.immersive_cinematics.media.audio;

import com.jcraft.jogg.Packet;
import com.jcraft.jogg.Page;
import com.jcraft.jogg.StreamState;
import com.jcraft.jogg.SyncState;
import com.jcraft.jorbis.Block;
import com.jcraft.jorbis.Comment;
import com.jcraft.jorbis.DspState;
import com.jcraft.jorbis.Info;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sound.sampled.AudioFormat;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * 把已校验的 Vorbis 文件按需流式解码成 PCM，供 1.12.2 声音链路消费；不整段读入、不整段解成 PCM。
 *
 * <p><b>1.12.2 适配</b>：1.12 没有 1.13+ 的 {@code AudioStream} / {@code JOrbisAudioStream}；这里直接使用
 * Minecraft 1.12.2 自带的 JOrbis（{@code com.jcraft.jogg} / {@code com.jcraft.jorbis}，即原版
 * {@code CodecJOrbis} 使用的同一套 Vorbis 解码库）从 {@link InputStream} 推流解码。输出固定为
 * 16 位有符号小端 PCM（与 1.12 SoundSystem / {@code CodecJOrbis} 的输出布局一致）；声道数与采样率见
 * {@link #getFormat()}。</p>
 *
 * <p>循环不使用 buffered 整段缓存：读到 EOS 时关闭当前解码器，再用同一路径重新打开，
 * 内存只保留当前推流缓冲。文件只在首次 {@link #getFormat()} / {@link #read(int)} 时打开：
 * 调用方可能在流尚未读取时就关闭，此时没有本对象的句柄需要释放。</p>
 *
 * <p>线程边界：{@link #read(int)} 与 {@link #close()} 由声音线程串行调用，方法本身也做了同步保护。</p>
 */
public final class VorbisAudioStream {

    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/VorbisStream");

    /** 打开失败时的占位格式；此时 {@link #read(int)} 返回空缓冲，由调用方结束该声音，不产生伪造音频。 */
    private static final AudioFormat FALLBACK_FORMAT = new AudioFormat(48_000f, 16, 2, true, false);
    private static final ByteBuffer EMPTY = ByteBuffer.allocateDirect(0);

    private final Path path;
    private final boolean loop;

    private Decoder decoder;
    private boolean openAttempted;
    private boolean closed;
    /** 循环重开后仍无可播放帧：停止再次重开，避免 {@link #read(int)} 内死循环。 */
    private boolean loopStalled;

    /**
     * @param path 已由 {@link VorbisAudioAssets} 校验过的 Vorbis 文件
     * @param loop 是否循环（读到头后回到开头继续）
     */
    public VorbisAudioStream(Path path, boolean loop) {
        if (path == null) {
            throw new IllegalArgumentException("Vorbis 路径为空");
        }
        this.path = path;
        this.loop = loop;
    }

    /** 解码输出的 PCM 格式（16 位有符号小端）；首次调用时才打开文件。 */
    public synchronized AudioFormat getFormat() {
        openIfNeeded();
        return decoder == null ? FALLBACK_FORMAT : decoder.format;
    }

    /**
     * 读取最多 {@code size} 字节 PCM。
     *
     * @return 直接缓冲，position 0、limit 为实际字节数（可能小于 {@code size}）；无数据 / 已关闭时返回空缓冲
     */
    public synchronized ByteBuffer read(int size) throws IOException {
        if (closed || size <= 0) {
            return EMPTY;
        }
        openIfNeeded();
        if (decoder == null) {
            return EMPTY;
        }
        try {
            ByteBuffer data = decoder.read(size);
            if (data != null) {
                return data;
            }
            if (!loop || loopStalled) {
                return EMPTY;
            }
            return restartLoop(size);
        } catch (IOException | RuntimeException e) {
            closeQuietly();
            throw e;
        }
    }

    public synchronized void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        Decoder current = decoder;
        decoder = null;
        if (current != null) {
            current.close();
        }
    }

    private void openIfNeeded() {
        if (openAttempted || closed) {
            return;
        }
        openAttempted = true;

        try {
            decoder = new Decoder(path);
        } catch (IOException | RuntimeException e) {
            decoder = null;
            LOGGER.error("Vorbis 流打开失败: {}", path, e);
        }
    }

    /**
     * 到达 EOF 后关闭当前解码器，再用同一路径重新打开。
     *
     * <p>只重开一次并立即尝试读取：文件为空或没有可播放帧时返回空缓冲，交由调用方结束声音，
     * 不会在单次 {@link #read(int)} 中反复重开。</p>
     */
    private ByteBuffer restartLoop(int size) throws IOException {
        Decoder previous = decoder;
        decoder = null;
        if (previous != null) {
            previous.close();
        }

        try {
            decoder = new Decoder(path);
        } catch (IOException | RuntimeException e) {
            decoder = null;
            loopStalled = true;
            LOGGER.error("Vorbis 流循环重开失败: {}", path, e);
            return EMPTY;
        }

        ByteBuffer data = decoder.read(size);
        if (data == null) {
            loopStalled = true;
            return EMPTY;
        }
        return data;
    }

    private void closeQuietly() {
        try {
            close();
        } catch (IOException e) {
            LOGGER.warn("关闭 Vorbis 流失败: {}", path, e);
        }
    }

    /**
     * 单次打开的解码器：独占一个输入流与一套 JOrbis 解码状态；EOS 后由外部丢弃并重新创建。
     */
    private static final class Decoder {

        private static final int OGG_BUFFER_SIZE = 8192;

        private final InputStream input;
        private final SyncState sync = new SyncState();
        private final StreamState stream = new StreamState();
        private final Page page = new Page();
        private final Packet packet = new Packet();
        private final Info info = new Info();
        private final Comment comment = new Comment();
        private final DspState dsp = new DspState();
        private final float[][][] pcmInfo = new float[1][][];
        private final int[] pcmIndex;
        private final AudioFormat format;

        private Block block;
        private byte[] pending = new byte[0];
        private int pendingPos;
        private int pendingLen;
        private boolean inputEof;
        private boolean currentPageEos;
        private boolean streamEos;
        private boolean closed;

        Decoder(Path path) throws IOException {
            input = Files.newInputStream(path);
            boolean ok = false;
            try {
                sync.init();
                info.init();
                comment.init();
                readHeaders();
                int channels = info.channels;
                int rate = info.rate;
                if (channels <= 0 || rate <= 0) {
                    throw new IOException("Vorbis 元数据无效");
                }
                format = new AudioFormat(rate, 16, channels, true, false);
                dsp.synthesis_init(info);
                block = new Block(dsp);
                block.init(dsp);
                pcmIndex = new int[channels];
                ok = true;
            } finally {
                if (!ok) {
                    close();
                }
            }
        }

        private void readHeaders() throws IOException {
            if (!readNextPage()) {
                throw new IOException("不是 Ogg 流");
            }
            stream.init(page.serialno());
            if (stream.pagein(page) < 0) {
                throw new IOException("Ogg 起始页无效");
            }
            currentPageEos = page.eos() != 0;
            if (stream.packetout(packet) != 1 || info.synthesis_headerin(comment, packet) < 0) {
                throw new IOException("不是 Vorbis 音频");
            }
            int headers = 1;
            while (headers < 3) {
                int packetResult = stream.packetout(packet);
                if (packetResult == 0) {
                    if (!readNextPage()) {
                        throw new IOException("Vorbis 头部不完整");
                    }
                    if (stream.pagein(page) < 0) {
                        throw new IOException("Ogg 头部页无效");
                    }
                    currentPageEos = page.eos() != 0;
                    continue;
                }
                if (packetResult < 0) {
                    throw new IOException("Vorbis 头部损坏");
                }
                if (info.synthesis_headerin(comment, packet) < 0) {
                    throw new IOException("Vorbis 头部无效");
                }
                headers++;
            }
        }

        /** 从输入流取下一页；EOF / 无法再同步时返回 {@code false}。 */
        private boolean readNextPage() throws IOException {
            while (true) {
                int result = sync.pageout(page);
                if (result == 1) {
                    return true;
                }
                if (inputEof) {
                    return false;
                }
                int index = sync.buffer(OGG_BUFFER_SIZE);
                byte[] data = sync.data;
                int read = input.read(data, index, OGG_BUFFER_SIZE);
                if (read <= 0) {
                    inputEof = true;
                    return false;
                }
                sync.wrote(read);
            }
        }

        /**
         * 读取最多 {@code size} 字节 PCM；EOF 且无剩余数据时返回 {@code null}。
         */
        ByteBuffer read(int size) throws IOException {
            if (pendingPos >= pendingLen && !decodeMore()) {
                return null;
            }
            ByteBuffer out = ByteBuffer.allocateDirect(size);
            while (out.hasRemaining()) {
                if (pendingPos >= pendingLen && !decodeMore()) {
                    break;
                }
                int available = pendingLen - pendingPos;
                int copy = Math.min(out.remaining(), available);
                out.put(pending, pendingPos, copy);
                pendingPos += copy;
            }
            out.flip();
            return out;
        }

        /** 解出一个或多个 Vorbis 音频块，把 16 位 LE PCM 追加到待读缓冲。 */
        private boolean decodeMore() throws IOException {
            while (pendingPos >= pendingLen) {
                if (streamEos) {
                    return false;
                }
                int packetResult = stream.packetout(packet);
                if (packetResult == 0) {
                    if (currentPageEos) {
                        streamEos = true;
                        return false;
                    }
                    if (!readNextPage()) {
                        streamEos = true;
                        return false;
                    }
                    if (stream.pagein(page) < 0) {
                        currentPageEos = false;
                        continue;
                    }
                    currentPageEos = page.eos() != 0;
                    continue;
                }
                if (packetResult < 0) {
                    // 损坏包：跳过，继续下一个包/页
                    continue;
                }
                if (block.synthesis(packet) == 0) {
                    dsp.synthesis_blockin(block);
                }
                int samples;
                while ((samples = dsp.synthesis_pcmout(pcmInfo, pcmIndex)) > 0) {
                    appendPcm(samples);
                    dsp.synthesis_read(samples);
                }
            }
            return true;
        }

        private void appendPcm(int samples) {
            if (pendingPos > 0) {
                int remaining = pendingLen - pendingPos;
                if (remaining > 0) {
                    System.arraycopy(pending, pendingPos, pending, 0, remaining);
                }
                pendingLen = remaining;
                pendingPos = 0;
            }
            int channels = info.channels;
            int bytes = samples * channels * 2;
            int needed = pendingLen + bytes;
            if (needed > pending.length) {
                int newCapacity = Math.max(needed, pending.length * 2);
                pending = Arrays.copyOf(pending, newCapacity);
            }
            float[][] pcm = pcmInfo[0];
            int offset = pendingLen;
            for (int ch = 0; ch < channels; ch++) {
                float[] channel = pcm[ch];
                int base = offset + ch * 2;
                int idx = pcmIndex[ch];
                for (int s = 0; s < samples; s++) {
                    int value = (int) (channel[idx + s] * 32767.0);
                    if (value > 32767) {
                        value = 32767;
                    } else if (value < -32768) {
                        value = -32768;
                    }
                    pending[base] = (byte) value;
                    pending[base + 1] = (byte) (value >> 8);
                    base += channels * 2;
                }
            }
            pendingLen = offset + bytes;
        }

        void close() {
            if (closed) {
                return;
            }
            closed = true;
            try {
                input.close();
            } catch (IOException ignored) {
                // 关闭失败的清理不应掩盖原始错误
            }
            stream.clear();
            if (block != null) {
                block.clear();
            }
            dsp.clear();
            info.clear();
            sync.clear();
        }
    }
}
