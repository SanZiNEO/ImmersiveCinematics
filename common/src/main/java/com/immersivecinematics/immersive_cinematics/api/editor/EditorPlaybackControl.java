package com.immersivecinematics.immersive_cinematics.api.editor;

/**
 * 编辑器播放控制：脚本装载、时间轴定位、播放/暂停/停止、机位直写。
 * 属于编辑器稳定合同（{@code api/editor}），纯 Java 接口，无传输层与游戏依赖。
 *
 * <p>线程契约：所有方法只在主线程（客户端 tick / 渲染线程）调用；实现方无需自建线程切换，
 * 调用方（编辑器消息入口）已保证在主线程。</p>
 *
 * <p>稳定性：方法只增不删；{@link #timeSeconds()} 与 {@link #isPlaying()} 必须与最近一次
 * 成功命令后的实际状态一致，不得返回缓存的历史值。</p>
 *
 * <p>签名变更：{@link #pushScript(String)} 由 {@code void} 改为返回 {@link EditorPushResult}。
 * 这是一次有意的破坏性变更——旧签名无法表达装载失败，编辑器只能永远收到成功回执；
 * 其余方法仍保持只增不删。</p>
 */
public interface EditorPlaybackControl {

    /**
     * 用脚本 JSON 装载编辑器播放实例（不自动开始播放）。
     *
     * @return 装载结果；校验错误 / 解析异常 / 实例启动失败均返回 {@code ok == false}，
     *         且不会替换上一次可用脚本
     */
    EditorPushResult pushScript(String json);

    /** 定位到指定秒数（秒为非负时间轴时间）；暂停状态下也应立即反映到预览帧。 */
    void seek(double seconds);

    /** 继续播放（从当前时间点开始）。 */
    void play();

    /** 暂停播放，保留当前时间点。 */
    void pause();

    /** 停止播放并释放编辑器播放实例。 */
    void stop();

    /** 直接设置当前机位（yaw/pitch/roll 度，fov 度，zoom 倍率），不改变时间轴。 */
    void setCamera(float yaw, float pitch, float roll, float fov, float zoom);

    /** 当前时间轴时间（秒）。 */
    double timeSeconds();

    /** 是否正在播放（已装载、未暂停、未停止）。 */
    boolean isPlaying();
}
