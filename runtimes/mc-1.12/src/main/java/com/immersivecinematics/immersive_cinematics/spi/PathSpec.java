package com.immersivecinematics.immersive_cinematics.spi;

import com.immersivecinematics.immersive_cinematics.math.path.AxisConstraint;
import com.immersivecinematics.immersive_cinematics.math.path.PathAnchor;
import com.immersivecinematics.immersive_cinematics.math.path.PathDomain;
import com.immersivecinematics.immersive_cinematics.math.path.PathExpression;
import net.minecraft.util.math.Vec3d;

/**
 * 路径定义：解析期不可变数据（类型、定义域、锚点），可被多个调用点共享。
 * {@link #bind(Vec3d, Vec3d)} 在每个调用点实例化表达式；对 FREE / START 锚点 {@code to} 被忽略。
 */
public interface PathSpec {

    /** 曲线类型标识。 */
    String type();

    /** u 的定义域。 */
    PathDomain domain();

    /** 端点如何参与曲线定义。 */
    PathAnchor anchor();

    /** 用调用点端点实例化表达式；FREE / START 类型的 {@code to} 被忽略。 */
    PathExpression bind(Vec3d from, Vec3d to);

    /** 是否声明某项能力；缺省不声明。 */
    default boolean supports(PathCapability capability) {
        return false;
    }
}
