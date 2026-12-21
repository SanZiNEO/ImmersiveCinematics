package com.immersivecinematics.immersive_cinematics.script.object;

/**
 * 单个属性的关键帧：片段局部时间 + 该属性在这一帧的值。
 *
 * <p>关键帧只属于一个属性，不再携带全字段快照。{@code time} 相对片段起点；
 * 有限性、单调递增、范围内过滤由 {@link SampledProperty} 在构造与编译期负责。</p>
 *
 * @param time 片段局部时间（秒）
 * @param value 该属性的值；{@code nullable_float} 允许 {@code null}
 */
public final class ObjectKeyframe {

    private final float time;
    private final Object value;

    public ObjectKeyframe(float time, Object value) {
        this.time = time;
        this.value = value;
    }

    public float time() {
        return time;
    }

    public Object value() {
        return value;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ObjectKeyframe)) {
            return false;
        }
        ObjectKeyframe that = (ObjectKeyframe) other;
        return Float.compare(time, that.time) == 0 && java.util.Objects.equals(value, that.value);
    }

    @Override
    public int hashCode() {
        return 31 * Float.hashCode(time) + java.util.Objects.hashCode(value);
    }

    @Override
    public String toString() {
        return "ObjectKeyframe[time=" + time + ", value=" + value + "]";
    }
}
