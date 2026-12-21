package com.immersivecinematics.immersive_cinematics.media.audio;

import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.JOrbisAudioStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sound.sampled.AudioFormat;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 把已校验的 Vorbis 文件按需流式解码成 PCM，喂给原版 SoundEngine；不整段读入、不整段解成 PCM。
 *
 * <p>打开交给 Minecraft 原版 {@link JOrbisAudioStream}（Vorbis 推流解码、单/双声道格式转换、native 句柄释放
 * 都由原版实现）。循环不使用原版 {@code LoopingAudioStream}：它对输入流 {@code mark(Integer.MAX_VALUE)}，
 * 第一次循环会把整段压缩文件留在 {@code BufferedInputStream} 中；这里在读到 EOF 时关闭当前解码器，
 * 再用同一路径重新打开 {@link JOrbisAudioStream}，内存只保留当前推流缓冲。文件只在首次 {@link #getFormat()} /
 * {@link #read(int)} 时打开：原版可能在 stream 尚未附加时就停止声道，此时没有本对象的句柄需要释放。</p>
 *
 * <p>{@link #read(int)} 与 {@link #close()} 由原版声音执行线程串行调用，方法本身也做了同步保护。</p>
 */
public final class VorbisAudioStream implements AudioStream {

    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/VorbisStream");

    /** 打开失败时的占位格式；此时 {@link #read(int)} 返回空缓冲，由原版结束该声音，不产生伪造音频。 */
    private static final AudioFormat FALLBACK_FORMAT = new AudioFormat(48_000f, 16, 2, true, false);
    private static final ByteBuffer EMPTY = ByteBuffer.allocateDirect(0);

    private final Path path;
    private final boolean loop;

    private AudioStream delegate;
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

    @Override
    public synchronized AudioFormat getFormat() {
        openIfNeeded();
        return delegate == null ? FALLBACK_FORMAT : delegate.getFormat();
    }

    @Override
    public synchronized ByteBuffer read(int size) throws IOException {
        if (closed || size <= 0) {
            return EMPTY;
        }
        openIfNeeded();
        if (delegate == null) {
            return EMPTY;
        }
        try {
            ByteBuffer data = delegate.read(size);
            if (!loop || (data != null && data.hasRemaining())) {
                return data == null ? EMPTY : data;
            }
            if (loopStalled) {
                return EMPTY;
            }
            return restartLoop(size);
        } catch (IOException | RuntimeException e) {
            closeQuietly();
            throw e;
        }
    }

    @Override
    public synchronized void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        AudioStream current = delegate;
        delegate = null;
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
            delegate = openDelegate();
        } catch (IOException | RuntimeException e) {
            delegate = null;
            LOGGER.error("Vorbis 流打开失败: {}", path, e);
        }
    }

    /**
     * 到达 EOF 后关闭当前解码器，再用同一路径重新打开一个 {@link JOrbisAudioStream}。
     *
     * <p>只重开一次并立即尝试读取：文件为空或没有可播放帧时返回空缓冲，交由原版结束声音，
     * 不会在单次 {@link #read(int)} 中反复重开。</p>
     */
    private ByteBuffer restartLoop(int size) throws IOException {
        AudioStream previous = delegate;
        delegate = null;
        previous.close();

        try {
            delegate = openDelegate();
        } catch (IOException | RuntimeException e) {
            delegate = null;
            loopStalled = true;
            LOGGER.error("Vorbis 流循环重开失败: {}", path, e);
            return EMPTY;
        }

        ByteBuffer data = delegate.read(size);
        if (data == null || !data.hasRemaining()) {
            loopStalled = true;
            return EMPTY;
        }
        return data;
    }

    /** 每次打开都独占一个新的文件流；成功时所有权交给 {@link JOrbisAudioStream}，失败时在此关闭。 */
    private AudioStream openDelegate() throws IOException {
        InputStream input = Files.newInputStream(path);
        try {
            JOrbisAudioStream stream = new JOrbisAudioStream(input);
            input = null; // 所有权已交给 stream
            return stream;
        } finally {
            closeQuietly(input);
        }
    }

    private void closeQuietly() {
        try {
            close();
        } catch (IOException e) {
            LOGGER.warn("关闭 Vorbis 流失败: {}", path, e);
        }
    }

    private static void closeQuietly(InputStream input) {
        if (input == null) {
            return;
        }
        try {
            input.close();
        } catch (IOException ignored) {
            // 打开失败的清理不应掩盖原始错误
        }
    }
}
