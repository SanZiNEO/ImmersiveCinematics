package com.immersivecinematics.immersive_cinematics.api;

import com.immersivecinematics.immersive_cinematics.script.CinematicScript;
import com.immersivecinematics.immersive_cinematics.script.TimelineTrack;
import com.immersivecinematics.immersive_cinematics.spi.TrackTypeId;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 脚本元信息只读快照（对外稳定面）：{@link PlaybackApi#scripts()} 的返回元素。
 *
 * <p>不可变：{@code trackTypes} 在构造时拷贝并冻结，调用方修改源列表不影响本对象。
 *
 * @param id         脚本 id
 * @param name       脚本名（作者可读名）
 * @param duration   有限内容末端（秒，由片段窗口派生）；{@code infinite = true} 时无意义（{@code -1}）
 * @param infinite   内容是否无限（任一无限片段或宏观循环无限）
 * @param trackTypes 时间轴里出现过的轨道类型（去重、按首次出现顺序）；无轨道时为空列表
 */
public final class ScriptInfo {

    private final String id;
    private final String name;
    private final double duration;
    private final boolean infinite;
    private final List<TrackTypeId> trackTypes;

    public ScriptInfo(String id, String name, double duration, boolean infinite,
                      List<TrackTypeId> trackTypes) {
        this.id = id;
        this.name = name;
        this.duration = duration;
        this.infinite = infinite;
        if (trackTypes == null) {
            this.trackTypes = Collections.emptyList();
        } else {
            List<TrackTypeId> copy = new ArrayList<>(trackTypes.size());
            for (int i = 0; i < trackTypes.size(); i++) {
                TrackTypeId type = trackTypes.get(i);
                if (type == null) {
                    throw new NullPointerException("trackTypes contains null");
                }
                copy.add(type);
            }
            this.trackTypes = Collections.unmodifiableList(copy);
        }
    }

    public String id() {
        return id;
    }

    public String name() {
        return name;
    }

    public double duration() {
        return duration;
    }

    public boolean infinite() {
        return infinite;
    }

    public List<TrackTypeId> trackTypes() {
        return trackTypes;
    }

    /**
     * 由脚本实例提取元信息（内部使用）：轨道类型取时间轴各轨道的 {@link TimelineTrack#getType()}，
     * 去重并保持首次出现顺序。
     *
     * @param script 源脚本，不得为 {@code null}
     */
    public static ScriptInfo of(CinematicScript script) {
        if (script == null) {
            throw new NullPointerException("script");
        }
        List<TimelineTrack> tracks = script.getTimeline().getTracks();
        List<TrackTypeId> types = new ArrayList<>(tracks.size());
        for (int i = 0; i < tracks.size(); i++) {
            TrackTypeId type = tracks.get(i).getType();
            if (type != null && !types.contains(type)) {
                types.add(type);
            }
        }
        return new ScriptInfo(script.getId(), script.getName(),
                script.hasFiniteContentEnd() ? script.contentEnd() : -1.0,
                script.isInfiniteContent(), types);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ScriptInfo)) {
            return false;
        }
        ScriptInfo that = (ScriptInfo) other;
        return Double.compare(duration, that.duration) == 0
                && infinite == that.infinite
                && Objects.equals(id, that.id)
                && Objects.equals(name, that.name)
                && Objects.equals(trackTypes, that.trackTypes);
    }

    @Override
    public int hashCode() {
        int result = Objects.hashCode(id);
        result = 31 * result + Objects.hashCode(name);
        result = 31 * result + Double.hashCode(duration);
        result = 31 * result + (infinite ? 1 : 0);
        result = 31 * result + Objects.hashCode(trackTypes);
        return result;
    }

    @Override
    public String toString() {
        return "ScriptInfo[id=" + id + ", name=" + name + ", duration=" + duration
                + ", infinite=" + infinite + ", trackTypes=" + trackTypes + "]";
    }
}
