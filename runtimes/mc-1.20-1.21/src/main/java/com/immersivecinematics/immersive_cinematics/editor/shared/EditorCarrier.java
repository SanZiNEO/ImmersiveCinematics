package com.immersivecinematics.immersive_cinematics.editor.shared;

import com.immersivecinematics.immersive_cinematics.api.editor.EditorHostApi;

/**
 * 编辑器载体：单键入口可打开的一种编辑器界面。
 *
 * <p>载体只回答四个问题：当前环境下能不能用（{@link #isAvailable()}）、现在是否已经打开
 * （{@link #isOpen()}）、打开（{@link #open(EditorHostApi)}）与关闭（{@link #close()}）。
 * 它不知道也不应该知道其它载体的界面类型；互斥、回退与切换次序由 {@link EditorEntry} 负责。</p>
 *
 * <p>主模组内置 WEBUI 载体，不对外注册；附属模组通过
 * {@link EditorEntry#registerInGame(EditorCarrier)} 注册唯一的 INGAME 载体。载体类型不进入
 * {@code api/editor} 的界面合同：主模组只看到“一个可以打开的东西”。</p>
 *
 * <p>线程契约：注册与全部动作（{@link #open(EditorHostApi)}、{@link #close()}）只允许在客户端线程调用；
 * {@link #isAvailable()} 与 {@link #isOpen()} 是只读查询。其中 {@link #isAvailable()} 可能被宿主
 * 模式列表查询从任意线程调用，必须无阻塞、无副作用、结果只读，且不得回调
 * {@link EditorHostApi#modes()}（避免与模式查询互相重入）。</p>
 */
public interface EditorCarrier {

    /** 当前环境下本载体是否可用；不可用时入口回退到另一个载体。 */
    boolean isAvailable();

    /** 本载体的界面现在是否已经打开；必须按真实界面状态回答，不缓存。 */
    boolean isOpen();

    /**
     * 打开本载体。
     *
     * @param host 宿主门面；载体只能通过它读取开关/模式等稳定合同，不另行持有宿主实现
     * @return {@code true} 表示界面已打开；{@code false} 表示本次打开被拒绝
     */
    boolean open(EditorHostApi host);

    /**
     * 关闭本载体并释放自己拥有的资源；幂等，重复调用无副作用。
     *
     * <p>关闭是同步的：本方法返回后 {@link #isOpen()} 必须为 {@code false}。入口在切换载体时
     * 依赖这一点判断“先关后开”确实完成，不会在旧界面仍打开时启动第二个界面。</p>
     */
    void close();
}
