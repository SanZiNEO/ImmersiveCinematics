package com.immersivecinematics.immersive_cinematics.editor.shared;

import com.immersivecinematics.immersive_cinematics.api.editor.EditorHostApi;

/**
 * 编辑器运行时桥：宿主门面与预览帧请求入口的静态装配点。
 *
 * <p>装配由 {@code EditorManager} 在构造期调用 {@link #install(EditorHostApi, Runnable)} 完成；
 * 服务层（本包）只读取已装配的引用，不反向依赖传输层或编辑器根包。</p>
 *
 * <p>线程契约：{@link #install} 只允许在主线程初始化期调用；{@link #host()} 与
 * {@link #requestPreviewFrame()} 可在任意线程调用（字段为 {@code volatile}）。</p>
 */
public final class EditorRuntime {

    private static volatile EditorHostApi host;
    private static volatile Runnable frameRequester;

    private EditorRuntime() {
    }

    /** 装配宿主门面与预览帧请求器；重复调用覆盖旧值。 */
    public static void install(EditorHostApi value, Runnable requester) {
        host = value;
        frameRequester = requester;
    }

    /** 当前宿主门面；未装配时为 {@code null}。 */
    public static EditorHostApi host() {
        return host;
    }

    /** 请求渲染一帧预览（暂停状态下拖动播放头/直写机位时使用）；未装配帧请求器时为空操作。 */
    public static void requestPreviewFrame() {
        Runnable r = frameRequester;
        if (r != null) r.run();
    }
}
