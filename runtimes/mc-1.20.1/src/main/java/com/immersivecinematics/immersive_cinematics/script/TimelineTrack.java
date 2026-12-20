package com.immersivecinematics.immersive_cinematics.script;

import com.immersivecinematics.immersive_cinematics.spi.TrackTypeId;

import java.util.List;

/**
 * 时间轴轨道 —— 同类型的片段数组；片段统一用 {@link Clip} 容器，轨道特有字段在 {@code Clip.data} 中，
 * 结构由轨道 schema（{@code TrackTypeSchema}）定义。
 */
public class TimelineTrack {

    private final TrackTypeId type;
    private final List<Clip> clips;
    private final String id;

    /**
     * @param type  轨道类型
     * @param clips 该轨道的片段列表（按时间轴顺序）
     */
    public TimelineTrack(TrackTypeId type, List<Clip> clips) {
        this(type, clips, null);
    }

    public TimelineTrack(TrackTypeId type, List<Clip> clips, String id) {
        this.type = type;
        this.clips = clips;
        this.id = id;
    }

    /** 轨道类型。 */
    public TrackTypeId getType() { return type; }

    /** 获取通用片段列表。 */
    public List<Clip> getClips() { return clips; }

    /** 可选的脚本轨道 id。 */
    public String getId() { return id; }

    @Override
    public String toString() {
        return String.format("TimelineTrack{type=%s, clips=%d}", type, clips.size());
    }
}
