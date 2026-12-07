package com.immersivecinematics.immersive_cinematics.api.editor;

/**
 * 编辑器飞控（自由机位）：进入/退出、状态查询与所有者判定。属于编辑器稳定合同
 * （{@code api/editor}），纯 Java 接口，无传输层与游戏依赖。
 *
 * <p>所有者模型：同一时刻只允许一个 owner。{@code ownerEndpointId == null} 表示「无 owner」
 * 或「本地键盘飞控」（由游戏内预览屏发起）；本地飞控不发 {@code flight.state} /
 * {@code flight.exit}，其 HUD 由屏幕自绘。</p>
 *
 * <p>线程契约：所有方法只在主线程调用；{@link #state()} 返回瞬时快照。</p>
 */
public interface EditorFlightControl {

    /**
     * 进入飞控。{@code endpointId == null} 表示本地键盘飞控。
     *
     * <p>坐标/角度参数为 {@code null} 时按当前机位逐字段回落；{@code absolute} 决定坐标是绝对世界坐标
     * 还是相对当前机位的偏移。已有飞控（无论 owner 是谁）时返回 {@code false}。</p>
     */
    boolean enter(String endpointId, Double x, Double y, Double z,
                  Float yaw, Float pitch, Float roll, Float fov, Float zoom, boolean absolute);

    /**
     * 退出飞控：只有 owner 可退出；本地飞控传 {@code null}。
     *
     * <p>{@code record=true} 时向 owner 定向发送最终状态（{@code flight.exit}），{@code false} 时取消。
     * 非 owner 或飞控未激活返回 {@code false}，且不改变任何状态。</p>
     */
    boolean exit(String endpointId, boolean record);

    /** 飞控是否激活。 */
    boolean isActive();

    /** 当前 owner 端点 id；{@code null} = 无 owner 或本地键盘飞控。 */
    String ownerEndpointId();

    /** 当前飞控状态快照；未激活返回 {@code null}。 */
    FlightState state();

    /**
     * 客户端每帧驱动：飞控激活时推进移动/光学，并按约 10Hz 向 owner 定向推送
     * {@code flight.state}。
     *
     * <p>本地键盘飞控（{@code ownerEndpointId == null}）只推进、不推送；未激活为空操作。
     * 宿主界面（WebUI 预览屏或宿主 AUI）每帧调用一次即可，禁止同一帧重复调用，否则飞控速度
     * 与状态推送频率会翻倍。默认空实现保持接口向后兼容。</p>
     */
    default void tickFrame() {
    }

    /**
     * 飞控状态快照（坐标、姿态、光学参数与参考系）。
     *
     * <p>纯数据记录；序列化由调用方负责，本类型不带传输语义。</p>
     */
    record FlightState(double x, double y, double z,
                       float yaw, float pitch, float roll, float fov, float zoom, boolean absolute) {
    }
}
