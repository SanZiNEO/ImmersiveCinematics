package com.immersivecinematics.immersive_cinematics.script.track;

import com.immersivecinematics.immersive_cinematics.script.Clip;
import com.immersivecinematics.immersive_cinematics.script.ScriptPlayer;
import com.immersivecinematics.immersive_cinematics.script.execution.ClipExecution;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * 驱动本轨所有活跃 {@link ExtendedClip} 的附件回调，与宿主驱动并行。
 *
 * <p>每个片段 × 每条附件登记各一段活跃期（{@link TrackPlayback}）；同一帧内可同时驱动多个重叠片段，
 * 不依赖宿主驱动的「第一个活跃片段」口径。采样与执行事实使用宿主同一播放头：
 * {@link ScriptPlayer#executionLocalTime} / {@link com.immersivecinematics.immersive_cinematics.script.execution.ClipExecution#executionIndex()}。
 * 片段离开活跃窗 / 停播 / seek / 循环折返 / 脚本替换时先 {@code stop}，下一次活跃时重新 {@code start}。</p>
 *
 * <p>稳态每帧只遍历片段与已建回调，不分配；{@link #attach} 只组合两个已有驱动，不代理
 * {@link ScriptPlayer}。</p>
 */
final class ClipExtensionDriver implements TrackDriver {
    private final ScriptPlayer player;
    private final int trackIndex;
    /** 活跃期按进入顺序保存，便于无迭代器遍历 / 回收。 */
    private final List<Active> active = new ArrayList<>();
    private final IdentityHashMap<ExtendedClip, Active> activeByClip = new IdentityHashMap<>();

    ClipExtensionDriver(ScriptPlayer player, int trackIndex) {
        this.player = player;
        this.trackIndex = trackIndex;
    }

    @Override
    public boolean isActiveAt(double time) {
        List<Clip> clips = player.clipsForTrack(trackIndex);
        for (int i = 0; i < clips.size(); i++) {
            Clip clip = clips.get(i);
            if (clip instanceof ExtendedClip && player.isClipActive(clip, time)) return true;
        }
        return false;
    }

    @Override
    public void onRenderFrame(double time) {
        for (int i = active.size() - 1; i >= 0; i--) {
            Active entry = active.get(i);
            if (!player.isClipActive(entry.clip, time)) {
                stop(entry.playbacks);
                active.remove(i);
                activeByClip.remove(entry.clip);
            }
        }
        List<Clip> clips = player.clipsForTrack(trackIndex);
        for (int i = 0; i < clips.size(); i++) {
            Clip rawClip = clips.get(i);
            if (!(rawClip instanceof ExtendedClip)) continue;
            ExtendedClip clip = (ExtendedClip) rawClip;
            if (!player.isClipActive(clip, time)) continue;
            Active entry = activeByClip.get(clip);
            boolean starting = entry == null;
            if (starting) {
                entry = new Active(clip, start(clip));
                activeByClip.put(clip, entry);
                active.add(entry);
            }
            double localTime = player.executionLocalTime(clip, time);
            ClipExecution execution = player.executions().executionOf(clip);
            int executionIndex = execution == null ? 0 : execution.executionIndex();
            TrackPlayback[] playbacks = entry.playbacks;
            for (int p = 0; p < playbacks.length; p++) {
                if (playbacks[p] != null) playbacks[p].frame(localTime, executionIndex, starting);
            }
        }
    }

    private TrackPlayback[] start(ExtendedClip clip) {
        List<ClipExtensions.Content> contents = clip.contents();
        TrackPlayback[] playbacks = new TrackPlayback[contents.size()];
        for (int i = 0; i < playbacks.length; i++) {
            ClipExtensions.Content content = contents.get(i);
            TrackRegistry.ClipRegistration registration = content.registration();
            playbacks[i] = TrackPlayback.create(registration.factory(), clip, content.samplingClip(clip),
                    player, registration.id());
        }
        return playbacks;
    }

    private static void stop(TrackPlayback[] playbacks) {
        for (int i = playbacks.length - 1; i >= 0; i--) {
            if (playbacks[i] != null) playbacks[i].stop();
        }
    }

    @Override
    public void onStop() {
        for (int i = active.size() - 1; i >= 0; i--) {
            stop(active.get(i).playbacks);
        }
        active.clear();
        activeByClip.clear();
    }

    @Override public void onSeek() { onStop(); }
    @Override public void onLoopRestart() { onStop(); }
    @Override public void onScriptReplaced() { onStop(); }

    static TrackDriver attach(TrackDriver host, ClipExtensionDriver extensions) {
        if (host == null) return extensions;
        return new TrackDriver() {
            @Override public boolean isActiveAt(double time) {
                return host.isActiveAt(time) || extensions.isActiveAt(time);
            }

            @Override public void onRenderFrame(double time) {
                try { host.onRenderFrame(time); } finally { extensions.onRenderFrame(time); }
            }

            @Override public void onStop() {
                try { host.onStop(); } finally { extensions.onStop(); }
            }

            @Override public void onSeek() {
                try { host.onSeek(); } finally { extensions.onSeek(); }
            }

            @Override public void onLoopRestart() {
                try { host.onLoopRestart(); } finally { extensions.onLoopRestart(); }
            }

            @Override public void onScriptReplaced() {
                try { host.onScriptReplaced(); } finally { extensions.onScriptReplaced(); }
            }
        };
    }

    /** 一个片段在本轨的一段活跃期。 */
    private static final class Active {
        final ExtendedClip clip;
        final TrackPlayback[] playbacks;

        Active(ExtendedClip clip, TrackPlayback[] playbacks) {
            this.clip = clip;
            this.playbacks = playbacks;
        }
    }
}
