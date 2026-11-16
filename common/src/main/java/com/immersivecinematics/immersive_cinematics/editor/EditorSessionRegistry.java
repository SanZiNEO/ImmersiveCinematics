package com.immersivecinematics.immersive_cinematics.editor;

import com.immersivecinematics.immersive_cinematics.api.editor.EditorEndpoint;
import com.immersivecinematics.immersive_cinematics.api.editor.EditorSessionApi;
import com.immersivecinematics.immersive_cinematics.editor.shared.WebEditorApi;
import net.minecraft.client.Minecraft;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 编辑器端点登记表：端点增删的幂等集合 + 消息入口的线程切换点。
 *
 * <p>线程模型：{@link #attach} / {@link #detach} / {@link #clear} 可由传输层网络线程调用；
 * 挂接/注销回调在该调用线程执行，实现方自行保证回调内不阻塞。{@link #handle} 把消息切到主线程，
 * 并在真正执行前复查端点仍登记——已注销端点的在途消息被丢弃。</p>
 *
 * <p>端点集合用并发集：网络线程增删与主线程遍历可同时进行。</p>
 */
public final class EditorSessionRegistry implements EditorSessionApi {

    private final Set<EditorEndpoint> endpoints = ConcurrentHashMap.newKeySet();

    /** 端点首次登记时的回调（默认空操作，由 {@link EditorManager} 在构造器内安装）。 */
    private volatile Consumer<EditorEndpoint> attachHook = e -> {};

    /** 端点成功移除时的回调（默认空操作，由 {@link EditorManager} 在构造器内安装）。 */
    private volatile Consumer<EditorEndpoint> detachHook = e -> {};

    /** 安装挂接/注销回调；两个回调都必须容忍任意线程调用，且不得阻塞。 */
    public void setHooks(Consumer<EditorEndpoint> attach, Consumer<EditorEndpoint> detach) {
        attachHook = attach;
        detachHook = detach;
    }

    @Override
    public void attach(EditorEndpoint endpoint) {
        if (endpoint != null && endpoints.add(endpoint)) attachHook.accept(endpoint);
    }

    @Override
    public void detach(EditorEndpoint endpoint) {
        if (endpoint != null && endpoints.remove(endpoint)) detachHook.accept(endpoint);
    }

    @Override
    public void handle(String message, EditorEndpoint endpoint) {
        if (endpoint == null) return;
        Minecraft.getInstance().execute(() -> {
            if (endpoints.contains(endpoint)) WebEditorApi.handle(message, endpoint);
        });
    }

    /**
     * 清空端点表（编辑器关闭时调用）。
     *
     * <p>不触发注销回调：关闭路径由调用方先行完成流与飞控清理，避免逐端点重复释放。</p>
     */
    public void clear() {
        endpoints.clear();
    }
}
