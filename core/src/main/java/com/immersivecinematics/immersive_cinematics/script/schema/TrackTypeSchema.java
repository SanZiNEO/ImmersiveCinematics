package com.immersivecinematics.immersive_cinematics.script.schema;

import com.immersivecinematics.immersive_cinematics.spi.FieldDef;
import com.immersivecinematics.immersive_cinematics.spi.ObjectDef;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;

/**
 * 单个轨道类型的 schema：对象声明表 + 片段播放控制字段表。
 *
 * <p>两张表只在 schema 导出与注册期自检时使用；运行时按对象路径采样，不读这里。</p>
 *
 * @param objects 对象模型的路径 → 声明；null 归一为空表
 * @param playControl 片段播放控制字段表（七轨共用）；null 归一为空表
 */
public final class TrackTypeSchema {

    /** 空 schema：未登记的轨道类型回落到它。 */
    public static final TrackTypeSchema EMPTY =
            new TrackTypeSchema(Collections.emptyMap(), Collections.emptyMap());

    private final Map<String, ObjectDef> objects;
    private final Map<String, FieldDef> playControl;

    public TrackTypeSchema(Map<String, ObjectDef> objects, Map<String, FieldDef> playControl) {
        this.objects = objects == null ? Collections.emptyMap() : objects;
        this.playControl = playControl == null ? Collections.emptyMap() : playControl;
    }

    public Map<String, ObjectDef> objects() {
        return objects;
    }

    public Map<String, FieldDef> playControl() {
        return playControl;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof TrackTypeSchema)) {
            return false;
        }
        TrackTypeSchema that = (TrackTypeSchema) other;
        return Objects.equals(objects, that.objects) && Objects.equals(playControl, that.playControl);
    }

    @Override
    public int hashCode() {
        return 31 * Objects.hashCode(objects) + Objects.hashCode(playControl);
    }

    @Override
    public String toString() {
        return "TrackTypeSchema[objects=" + objects + ", playControl=" + playControl + "]";
    }
}
