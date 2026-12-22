package com.immersivecinematics.immersive_cinematics.editor.webui;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * 单个 WebSocket 会话的有界发送队列（纯 Java，无 Minecraft 依赖）。
 *
 * <p>设计目标：渲染线程每帧往这里塞一帧，永不阻塞、永不分配大对象；网络发送由会话自己的
 * 单条发送线程通过 {@link #poll()} 串行取走。队列区分三类消息：
 * <ul>
 *   <li>{@link Kind#FRAME}：二进制预览帧，最易丢；丢弃计入 {@link #droppedFrames()}。</li>
 *   <li>{@link Kind#STATE}：可合并状态（playback.state / flight.state / preview.stats），
 *       满时优先丢最旧状态；丢弃计入 {@link #droppedStates()}。</li>
 *   <li>{@link Kind#CRITICAL}：关键文本（回执/错误/flight.exit），永不丢弃；
 *       仅在队列达到 {@code CAPACITY + CRITICAL_RESERVE} 时拒绝新消息并返回 false。</li>
 * </ul>
 *
 * <p>语义边界：
 * <ul>
 *   <li>{@link #enqueueFrame(byte[])}：满 → 丢最旧帧（计数）；若队列里没有帧 → 丢本帧（计数）并返回 false。</li>
 *   <li>{@link #enqueueState(String)}：满 → 先丢最旧状态，无状态再丢最旧帧；都无可丢 → 丢本条（计数）。</li>
 *   <li>{@link #enqueueCritical(String)}：不丢任何已有消息；容量上限 {@code CAPACITY + CRITICAL_RESERVE}。</li>
 *   <li>{@link #poll()}：阻塞到有消息或队列被 {@link #close()}；关闭且空时返回 {@code null}。</li>
 *   <li>{@link #close()}：幂等；置关闭、清空残留消息、唤醒阻塞的 {@code poll()}。</li>
 * </ul>
 *
 * <p>所有方法均 {@code synchronized} 于同一把锁，跨线程直接调用安全。
 */
public final class OutboundQueue {

    /** 队列容量（条消息）：帧/状态的上限，关键消息可额外占用 {@link #CRITICAL_RESERVE} 条余量。 */
    public static final int CAPACITY = 16;

    /** 关键消息储备：关键文本在 {@code CAPACITY} 之外最多可占用的条数。 */
    public static final int CRITICAL_RESERVE = 48;

    /** 出站消息类别。 */
    public enum Kind {
        /** 二进制预览帧流（opcode 0x82）。 */
        FRAME,
        /** 可合并状态文本（opcode 0x81），满时可被丢弃。 */
        STATE,
        /** 关键文本（opcode 0x81），可靠入队、不参与丢弃。 */
        CRITICAL
    }

    /** 一条待发送消息。 */
    public static final class Outbound {
        private final byte[] payload;
        private final Kind kind;

        public Outbound(byte[] payload, Kind kind) {
            this.payload = payload;
            this.kind = kind;
        }

        public byte[] payload() {
            return payload;
        }

        public Kind kind() {
            return kind;
        }
    }

    private final ArrayDeque<Outbound> messages = new ArrayDeque<>(CAPACITY);
    private boolean closed;
    private long sentFrames;
    private long droppedFrames;
    private long droppedStates;

    /**
     * 入队一帧二进制消息。满时丢最旧帧；若队列里没有帧可丢则丢本帧。
     *
     * @return 本帧是否成功入队
     */
    public synchronized boolean enqueueFrame(byte[] payload) {
        if (closed) return false;
        if (messages.size() >= CAPACITY && !dropOldest(Kind.FRAME)) {
            droppedFrames++;
            return false;
        }
        messages.addLast(new Outbound(payload, Kind.FRAME));
        notifyAll();
        return true;
    }

    /** 入队一条可合并状态文本；满时先丢最旧状态，再丢最旧帧，都无可丢则放弃本条（计数）。 */
    public synchronized void enqueueState(String text) {
        if (closed) return;
        if (messages.size() >= CAPACITY + CRITICAL_RESERVE) {
            droppedStates++;
            return;
        }
        if (messages.size() >= CAPACITY) {
            if (!dropOldest(Kind.STATE)) {
                if (!dropOldest(Kind.FRAME)) {
                    droppedStates++;
                    return;
                }
            }
        }
        messages.addLast(new Outbound(text.getBytes(StandardCharsets.UTF_8), Kind.STATE));
        notifyAll();
    }

    /**
     * 入队一条关键文本；不丢任何已有消息。
     *
     * @return 是否成功入队（会话已关闭或队列达到硬上限时为 false）
     */
    public synchronized boolean enqueueCritical(String text) {
        if (closed) return false;
        if (messages.size() >= CAPACITY + CRITICAL_RESERVE) return false;
        messages.addLast(new Outbound(text.getBytes(StandardCharsets.UTF_8), Kind.CRITICAL));
        notifyAll();
        return true;
    }

    /**
     * 取一条待发送消息，队列空且未关闭时阻塞等待。
     *
     * @return 队头消息；队列已关闭且清空后返回 {@code null}（发送线程据此退出）
     */
    public synchronized Outbound poll() {
        while (messages.isEmpty() && !closed) {
            try {
                wait();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            }
        }
        Outbound message = messages.pollFirst();
        if (message == null) return null;
        if (message.kind() == Kind.FRAME) sentFrames++;
        return message;
    }

    /** 关闭队列：置关闭、清空残留消息、唤醒阻塞的发送线程。幂等。 */
    public synchronized void close() {
        if (closed) return;
        closed = true;
        messages.clear();
        notifyAll();
    }

    /** 已出队（准备写出）的帧数。 */
    public synchronized long sentFrames() {
        return sentFrames;
    }

    /** 因队列满而丢弃的帧数（含被顶掉的旧帧与被拒的新帧）。 */
    public synchronized long droppedFrames() {
        return droppedFrames;
    }

    /** 因队列满而被丢弃的状态消息数（含被顶掉的旧状态与被放弃的新状态）。 */
    public synchronized long droppedStates() {
        return droppedStates;
    }

    /** 队列是否已关闭。 */
    public synchronized boolean isClosed() {
        return closed;
    }

    /** 从队头找第一条指定类别的消息移除并计数；队列里没有该类别时返回 false。调用方须持锁。 */
    private boolean dropOldest(Kind kind) {
        for (Iterator<Outbound> it = messages.iterator(); it.hasNext(); ) {
            Outbound message = it.next();
            if (message.kind() != kind) continue;
            it.remove();
            if (kind == Kind.FRAME) {
                droppedFrames++;
            } else if (kind == Kind.STATE) {
                droppedStates++;
            }
            return true;
        }
        return false;
    }
}
