package com.immersivecinematics.immersive_cinematics.editor;

import com.immersivecinematics.immersive_cinematics.api.editor.EditorEndpoint;
import com.immersivecinematics.immersive_cinematics.api.editor.EditorSessionApi;
import com.immersivecinematics.immersive_cinematics.editor.shared.WebEditorApi;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 编辑器端点登记表：端点增删的幂等表 + 消息入口的线程切换点。
 *
 * <p>线程模型：{@link #attach} / {@link #detach} / {@link #clear} 可由传输层网络线程调用；
 * 挂接/注销回调在该调用线程执行，实现方自行保证回调内不阻塞。{@link #handle} 把消息切到主线程，
 * 并在真正执行前复查端点仍登记——已注销端点的在途消息被丢弃。</p>
 *
 * <p>端点按 id 存入并发映射：网络线程增删与主线程遍历可同时进行，且 {@code equals} 相同的不同
 * 端点不会互相去重。</p>
 */
public final class EditorSessionRegistry implements EditorSessionApi {

    // WebUiClient 固定先序列化 type 字段，其它信封格式走普通路由。
    private static final String SYNC_TIME_PREFIX = "{\"type\":\"" + WebEditorApi.SYNC_TIME + "\",";
    private final Map<String, EditorEndpoint> endpoints = new ConcurrentHashMap<>();
    /** 每个端点最多保留一个连续时间样本；普通消息切断合并范围。 */
    private final Map<String, PendingTime> pendingTimes = new HashMap<>();

    /** 端点首次登记时的回调（默认空操作，由 {@link EditorManager} 在构造器内安装）。 */
    private volatile Consumer<EditorEndpoint> attachHook = e -> {};

    /** 端点成功移除时的回调（默认空操作，由 {@link EditorManager} 在构造器内安装）。 */
    private volatile Consumer<EditorEndpoint> detachHook = e -> {};

    /** 安装挂接/注销回调；两个回调都必须容忍任意线程调用，且不得阻塞。 */
    public void setHooks(Consumer<EditorEndpoint> attach, Consumer<EditorEndpoint> detach) {
        attachHook = attach;
        detachHook = detach;
    }

    /**
     * 当前登记端点的只读快照，供推送层按同一端点表广播与枚举。
     *
     * <p>线程契约：可在任意线程调用；返回调用时刻的快照，后续挂接/注销不影响本次结果。</p>
     */
    public Collection<EditorEndpoint> endpoints() {
        return Collections.unmodifiableList(new ArrayList<EditorEndpoint>(this.endpoints.values()));
    }

    /**
     * 按端点 id 查找已登记端点；不存在或 {@code endpointId == null} 时返回 {@code null}。
     *
     * <p>线程契约：可在任意线程调用；只返回调用时刻仍登记的端点。</p>
     */
    public EditorEndpoint endpointById(String endpointId) {
        if (endpointId == null) return null;
        return this.endpoints.get(endpointId);
    }

    @Override
    public void attach(EditorEndpoint endpoint) {
        if (endpoint != null && endpoints.putIfAbsent(endpoint.endpointId(), endpoint) == null) {
            attachHook.accept(endpoint);
        }
    }

    @Override
    public void detach(EditorEndpoint endpoint) {
        if (endpoint == null) return;
        String endpointId = endpoint.endpointId();
        EditorEndpoint registered = endpoints.get(endpointId);
        if (registered != endpoint || !endpoints.remove(endpointId, registered)) return;
        sealPendingTime(endpointId);
        detachHook.accept(endpoint);
    }

    @Override
    public void handle(String message, EditorEndpoint endpoint) {
        if (endpoint == null) return;
        if (message != null && message.startsWith(SYNC_TIME_PREFIX)) {
            enqueueTime(message, endpoint);
            return;
        }
        sealPendingTime(endpoint.endpointId());
        Minecraft.getMinecraft().addScheduledTask(() -> handleIfAttached(message, endpoint));
    }

    private void sealPendingTime(String endpointId) {
        synchronized (pendingTimes) {
            pendingTimes.remove(endpointId);
        }
    }

    private void enqueueTime(String message, EditorEndpoint endpoint) {
        String endpointId = endpoint.endpointId();
        PendingTime sample;
        synchronized (pendingTimes) {
            PendingTime pending = pendingTimes.get(endpointId);
            if (pending != null) {
                pending.message = message;
                return;
            }
            sample = new PendingTime(message);
            pendingTimes.put(endpointId, sample);
        }
        Minecraft.getMinecraft().addScheduledTask(() -> {
            String latest;
            synchronized (pendingTimes) {
                pendingTimes.remove(endpointId, sample);
                latest = sample.message;
            }
            handleIfAttached(latest, endpoint);
        });
    }

    private void handleIfAttached(String message, EditorEndpoint endpoint) {
        if (endpoints.get(endpoint.endpointId()) == endpoint) WebEditorApi.handle(message, endpoint);
    }

    /**
     * 清空端点表（编辑器关闭时调用）。
     *
     * <p>不触发注销回调：关闭路径由调用方先行完成流与飞控清理，避免逐端点重复释放。</p>
     */
    public void clear() {
        endpoints.clear();
        synchronized (pendingTimes) {
            pendingTimes.clear();
        }
    }

    private static final class PendingTime {
        private String message;

        private PendingTime(String message) {
            this.message = message;
        }
    }
}
