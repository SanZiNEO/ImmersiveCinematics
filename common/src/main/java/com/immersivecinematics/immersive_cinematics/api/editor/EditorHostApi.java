package com.immersivecinematics.immersive_cinematics.api.editor;

import java.util.Set;

/**
 * 编辑器宿主门面：开关、模式、会话、推送、帧源、播放与飞控的唯一入口。
 * 属于编辑器稳定合同（{@code api/editor}），纯 Java 接口，无传输层与游戏依赖。
 *
 * <p>唯一开关判定：所有门控点都调用 {@link #isEnabled()}，不得另读配置项形成第二套判定。</p>
 *
 * <p>线程契约：{@link #isEnabled()}、{@link #modes()}、{@link #capabilities()}、{@link #schemaHash()}
 * 可在任意线程调用；{@link #playback()} 与 {@link #flight()} 的方法只在主线程调用。</p>
 */
public interface EditorHostApi {

    /** 编辑器总开关：关闭时编辑器按键、本地服务、画面捕获与消息处理全部不加载。 */
    boolean isEnabled();

    /**
     * 当前可用的编辑器形态集合。
     *
     * <p>开关关闭 = 空集；本轮开关开启时 = {@code {WEBUI}}。返回值不要求可变。</p>
     */
    Set<EditorMode> modes();

    /** 会话登记与消息入口。 */
    EditorSessionApi sessions();

    /** 推送通道（广播 / 定向关键文本 / 定向状态）。 */
    EditorPush push();

    /** 预览帧源；本轮恒 {@code null}（不实现）。 */
    EditorFrameSource frames();

    /** 播放控制。 */
    EditorPlaybackControl playback();

    /** 飞控控制。 */
    EditorFlightControl flight();

    /** 脚本 schema 哈希：模组侧导出全部 schema 后的 SHA-256 小写 hex（64 位）；计算失败返回 {@code ""}。 */
    String schemaHash();

    /** 能力集（如 {@code preview.rgba}、{@code preview.h264}、{@code resource.all}、{@code script.graph}、{@code flight}）。 */
    Set<String> capabilities();
}
