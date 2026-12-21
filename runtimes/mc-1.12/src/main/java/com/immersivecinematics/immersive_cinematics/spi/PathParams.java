package com.immersivecinematics.immersive_cinematics.spi;

import com.immersivecinematics.immersive_cinematics.math.path.PathPoint;
import com.immersivecinematics.immersive_cinematics.script.schema.PathCurveException;
import net.minecraft.util.math.Vec3d;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 路径曲线参数包：注册表按 {@link PathParamDef} 归一后的只读值表，交给曲线工厂构造
 * {@link com.immersivecinematics.immersive_cinematics.spi.PathSpec}。
 *
 * 只由
 * {@link com.immersivecinematics.immersive_cinematics.script.schema.PathCurveRegistry#create}
 * 构造：进到这里时值已按 kind 校验过，取值方法因此只做
 * 「有 / 无」判定——缺省由调用方给的 fallback 提供，必填缺失由注册表在构造前拦下。
 * 实例与内部集合都不可变（{@code numbers} 返回的数组由调用方只读）。
 */
public final class PathParams {

    /** 曲线定义的 JSON 字段路径（出错时定位用）。 */
    private final String path;
    /** 参数名 → 已归一的值（NUMBER → Double、INTEGER → Integer、POINT → PathPoint、VECTOR → Vec3d …）。 */
    private final Map<String, Object> values;

    /**
     * 由注册表建包：只允许
     * {@link com.immersivecinematics.immersive_cinematics.script.schema.PathCurveRegistry#create}
     * 调用（本类无其它构造入口，第三方只读）。
     */
    public PathParams(String path, Map<String, Object> values) {
        this.path = path;
        this.values = values;
    }

    /** 曲线定义的 JSON 字段路径（出错时定位用）。 */
    public String path() {
        return path;
    }

    /** 有限数字参数；缺失 → {@code fallback}。 */
    public double number(String key, double fallback) {
        Object value = values.get(key);
        return value instanceof Number ? ((Number) value).doubleValue() : fallback;
    }

    /** 必填数字参数；缺失 → {@link PathCurveException}（路径 = {@code path.key}）。 */
    public double requiredNumber(String key) {
        Object value = values.get(key);
        if (!(value instanceof Number)) {
            throw new PathCurveException(path + "." + key, "缺失");
        }
        return ((Number) value).doubleValue();
    }

    /** 整数参数；缺失 → {@code fallback}。 */
    public int integer(String key, int fallback) {
        Object value = values.get(key);
        return value instanceof Number ? ((Number) value).intValue() : fallback;
    }

    /** 布尔参数；缺失 → {@code fallback}。 */
    public boolean flag(String key, boolean fallback) {
        Object value = values.get(key);
        return value instanceof Boolean ? ((Boolean) value).booleanValue() : fallback;
    }

    /** 字符串参数；缺失 → {@code fallback}。 */
    public String text(String key, String fallback) {
        Object value = values.get(key);
        return value instanceof String ? (String) value : fallback;
    }

    /** 单个控制点；缺失 → {@code null}。 */
    public PathPoint point(String key) {
        Object value = values.get(key);
        return value instanceof PathPoint ? (PathPoint) value : null;
    }

    /** 控制点数组；缺失 → 空表（恒非 {@code null}）。 */
    @SuppressWarnings("unchecked")
    public List<PathPoint> points(String key) {
        Object value = values.get(key);
        return value instanceof List ? (List<PathPoint>) value : Collections.<PathPoint>emptyList();
    }

    /** 有限数字数组；缺失 → 空数组（恒非 {@code null}）。 */
    public double[] numbers(String key) {
        Object value = values.get(key);
        return value instanceof double[] ? (double[]) value : new double[0];
    }

    /** 向量参数（仅 {@code {x,y,z}} 绝对形态）；缺失 → {@code fallback}。 */
    public Vec3d vector(String key, Vec3d fallback) {
        Object value = values.get(key);
        return value instanceof Vec3d ? (Vec3d) value : fallback;
    }
}
