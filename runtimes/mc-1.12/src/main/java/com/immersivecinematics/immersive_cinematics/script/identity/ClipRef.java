package com.immersivecinematics.immersive_cinematics.script.identity;

import com.immersivecinematics.immersive_cinematics.script.Clip;

import java.util.Objects;

/**
 * 一条「片段使用」引用：被引用的片段 + 引用它的 id 字符串 + 入口局部时间。
 *
 * <p>{@code id} = 引用点写下的片段 id（未命名的轨道放置为 {@code null}，此时只能按
 * {@link #clip()} 的对象身份识别）；{@code entryLocalTime} = 从该片段执行内部的哪一秒进入，
 * 缺省 {@code 0}（从片段起点进入）。</p>
 */
public final class ClipRef {

    private final Clip clip;
    private final String id;
    private final double entryLocalTime;

    public ClipRef(Clip clip, String id, double entryLocalTime) {
        if (clip == null) {
            throw new NullPointerException("clip 不能为 null");
        }
        if (!Double.isFinite(entryLocalTime) || entryLocalTime < 0) {
            throw new IllegalArgumentException("entryLocalTime 必须是非负有限秒数，实际: " + entryLocalTime);
        }
        this.clip = clip;
        this.id = id;
        this.entryLocalTime = entryLocalTime;
    }

    public Clip clip() {
        return clip;
    }

    public String id() {
        return id;
    }

    public double entryLocalTime() {
        return entryLocalTime;
    }

    /** 从片段起点进入的引用。 */
    public static ClipRef of(Clip clip) {
        return of(clip, 0.0);
    }

    /** 指定入口局部时间的引用。 */
    public static ClipRef of(Clip clip, double entryLocalTime) {
        return new ClipRef(clip, clip == null ? null : clip.scriptClipId(), entryLocalTime);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ClipRef)) {
            return false;
        }
        ClipRef that = (ClipRef) other;
        return Double.compare(entryLocalTime, that.entryLocalTime) == 0
                && Objects.equals(clip, that.clip)
                && Objects.equals(id, that.id);
    }

    @Override
    public int hashCode() {
        int result = Objects.hashCode(clip);
        result = 31 * result + Objects.hashCode(id);
        result = 31 * result + Double.hashCode(entryLocalTime);
        return result;
    }

    @Override
    public String toString() {
        return "ClipRef[clip=" + clip + ", id=" + id + ", entryLocalTime=" + entryLocalTime + "]";
    }
}
