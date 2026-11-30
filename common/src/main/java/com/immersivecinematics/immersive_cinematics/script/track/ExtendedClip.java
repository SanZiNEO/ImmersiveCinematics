package com.immersivecinematics.immersive_cinematics.script.track;

import com.immersivecinematics.immersive_cinematics.script.Clip;
import com.immersivecinematics.immersive_cinematics.script.execution.LoopMode;
import com.immersivecinematics.immersive_cinematics.script.object.ClipObjects;
import com.immersivecinematics.immersive_cinematics.spi.TrackTypeId;

import java.util.List;

/**
 * 带命名片段类型 / 对象扩展的宿主片段。
 *
 * <p>它仍是宿主轨道上的普通 {@link Clip}：{@code start_time} / {@code duration} / 循环三键 /
 * 宿主对象 / 片段 id 都由宿主驱动按原逻辑读取（{@code objects:{}} 时宿主对象为空，宿主运行时的
 * 缺省行为仍在）。附件回调由 {@link ClipExtensionDriver} 用 {@link ClipExtensions.Content} 的私有
 * schema 地址独立采样，因此附件路径与宿主对象路径互不干扰，也不会出现同名字段碰撞。</p>
 *
 * <p>片段类型是<b>加法子类型</b>：它不会替换宿主驱动。需要纯附件行为时用内联 {@code EVENT} 片段
 * （EVENT 没有宿主驱动；脚本级独立 EVENT 片段没有隐式驱动，附件在解析期被拒绝）。</p>
 */
public final class ExtendedClip extends Clip {
    private final ClipExtensions extensions;

    public ExtendedClip(float startTime, float duration, TrackTypeId track, boolean loop, int loopCount,
                        LoopMode loopMode, ClipObjects objects, String clipId, ClipExtensions extensions) {
        super(startTime, duration, track, loop, loopCount, loopMode, objects, clipId, null);
        this.extensions = extensions;
    }

    String clipType() {
        return extensions.clipType();
    }

    List<ClipExtensions.Content> contents() {
        return extensions.contents();
    }
}
