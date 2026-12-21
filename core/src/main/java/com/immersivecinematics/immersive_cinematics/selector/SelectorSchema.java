package com.immersivecinematics.immersive_cinematics.selector;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 选择器字段与取值的单一定义点：锚点取值集、择一取值集。
 *
 * 脚本校验（{@code ScriptValidator}）与运行时服务（{@link EntitySelectorService}）共用本类，
 * 双方不可能不同步；取值集的顺序 = 校验报错文案顺序（{@code " / "} 连接），增删一律只改本类。
 * 锚点与择一的取值语义见各自常量。
 */
public final class SelectorSchema {

    /** 锚点取值：调用方传入的相机位置（缺省，旧行为）。 */
    public static final String ANCHOR_CAMERA = "camera";
    /** 锚点取值：玩家脚底（渲染帧插值）。 */
    public static final String ANCHOR_PLAYER = "player";
    /** 锚点取值：本调用点已解析锁的实体脚底，尚未解析到目标时回落 {@link #ANCHOR_CAMERA}。 */
    public static final String ANCHOR_TARGET = "target";
    /** 锚点取值：{@code position_origin} 点源坐标，不可解析回落 {@link #ANCHOR_CAMERA}。 */
    public static final String ANCHOR_ORIGIN = "origin";

    /**
     * 锚点取值集（顺序 = 校验报错文案顺序）：就近排序（{@code sort=nearest}）的参考点，
     * 也是服务端解析请求的原点。坐标空间 = 世界空间方块坐标，脚底口径。
     */
    public static final List<String> ANCHORS = Collections.unmodifiableList(
            Arrays.asList(ANCHOR_CAMERA, ANCHOR_PLAYER, ANCHOR_TARGET, ANCHOR_ORIGIN));

    /** 择一取值：候选返回序首个可用（缺省，旧行为）。 */
    public static final String PICK_FIRST = "first";
    /** 择一取值：客户端可用候选内取距锚点最近者（平方距离比较，不开平方）。 */
    public static final String PICK_NEAREST = "nearest";
    /** 择一取值：候选返回序首个存活者，不比距离。 */
    public static final String PICK_ALIVE = "alive";

    /** 择一取值集（顺序 = 校验报错文案顺序）：从候选（本地扫描命中 / 服务端回传 UUID 列表）取定目标的规则。 */
    public static final List<String> PICKS = Collections.unmodifiableList(
            Arrays.asList(PICK_FIRST, PICK_NEAREST, PICK_ALIVE));

    /** 取值是否属锚点取值集；未知值（未过校验的脚本）按缺省 {@link #ANCHOR_CAMERA} 处理。 */
    public static boolean isAnchor(String value) {
        return value != null && ANCHORS.contains(value);
    }

    /** 取值是否属择一取值集；未知值（未过校验的脚本）按缺省 {@link #PICK_FIRST} 处理。 */
    public static boolean isPick(String value) {
        return value != null && PICKS.contains(value);
    }

    private SelectorSchema() {}
}
