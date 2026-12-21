package com.immersivecinematics.immersive_cinematics.script.track;

import com.immersivecinematics.immersive_cinematics.script.Clip;
import com.immersivecinematics.immersive_cinematics.script.ScriptPlayer;
import com.immersivecinematics.immersive_cinematics.script.execution.ClipExecution;
import com.immersivecinematics.immersive_cinematics.spi.TrackTypeId;

import java.util.List;

/**
 * 完整第三方轨道的宿主驱动：把播放头翻译成片段回调生命周期。
 *
 * <p>活跃片段 = 本轨第一个 {@link ScriptPlayer#isClipActive} 为真的片段（与改动前同一口径；
 * 重叠片段由先出现者占用宿主回调）。片段切换 / 离开活跃窗时先 {@code stop} 再清状态；
 * seek / 循环折返 / 脚本替换按「先停、下一帧重新 start」处理。工厂每段活跃期调用一次
 * （{@link TrackPlayback}），异常限频记录并吞掉。</p>
 *
 * <p>片段附件不经过本类：{@link ClipExtensionDriver} 独立覆盖所有重叠的附件片段。</p>
 */
final class ExternalTrackDriver implements TrackDriver {
    private final TrackTypeId id;
    private final ScriptPlayer player;
    private final int trackIndex;
    private final TrackRegistry.TrackPlayerFactory factory;
    private Clip activeClip;
    private TrackPlayback playback;

    ExternalTrackDriver(TrackTypeId id, ScriptPlayer player, int trackIndex,
                        TrackRegistry.TrackPlayerFactory factory) {
        this.id = id;
        this.player = player;
        this.trackIndex = trackIndex;
        this.factory = factory;
    }

    @Override
    public boolean isActiveAt(double globalTime) {
        return findActiveClip(globalTime) != null;
    }

    @Override
    public void onRenderFrame(double globalTime) {
        Clip clip = findActiveClip(globalTime);
        boolean starting = clip != activeClip;
        if (starting) {
            onStop();
            activeClip = clip;
            if (clip != null) playback = TrackPlayback.create(factory, clip, clip, player, id.id());
        }
        if (playback != null) {
            ClipExecution execution = player.executions().executionOf(clip);
            playback.frame(player.executionLocalTime(clip, globalTime),
                    execution == null ? 0 : execution.executionIndex(), starting);
        }
    }

    private Clip findActiveClip(double globalTime) {
        List<Clip> clips = player.clipsForTrack(trackIndex);
        for (int i = 0; i < clips.size(); i++) {
            Clip clip = clips.get(i);
            if (player.isClipActive(clip, globalTime)) return clip;
        }
        return null;
    }

    @Override
    public void onStop() {
        if (playback != null) playback.stop();
        playback = null;
        activeClip = null;
    }

    @Override public void onSeek() { onStop(); }
    @Override public void onLoopRestart() { onStop(); }
    @Override public void onScriptReplaced() { onStop(); }
}
