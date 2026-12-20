package com.immersivecinematics.immersive_cinematics.script.track;

import com.immersivecinematics.immersive_cinematics.script.Clip;
import com.immersivecinematics.immersive_cinematics.script.ScriptPlayer;
import com.immersivecinematics.immersive_cinematics.spi.TrackPlayer;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;

/**
 * 单个回调的一段活跃期：一个工厂实例 + 一个帧内上下文。
 *
 * <p>完整第三方轨与片段附件共用：工厂在活跃期开始时调用一次（返回 {@code null} 或抛异常时只记录、
 * 本段回调停用），首帧先刷新采样再 {@code start}，随后每帧 {@code tick}，离开活跃期 / 停播 / seek /
 * 循环折返 / 脚本替换时 {@code stop}。异常一律限频记录并吞掉，单条回调不得中断其它轨道。</p>
 *
 * <p>稳态每帧只刷新已有缓冲，不分配。上下文是帧内临时视图，不得跨帧持有。</p>
 */
final class TrackPlayback {
    private final TrackPlayer player;
    private final TrackContextImpl context;
    private final String id;

    private TrackPlayback(TrackPlayer player, TrackContextImpl context, String id) {
        this.player = player;
        this.context = context;
        this.id = id;
    }

    static TrackPlayback create(TrackRegistry.TrackPlayerFactory factory, Clip host, Clip sampledClip,
                                ScriptPlayer scriptPlayer, String id) {
        try {
            TrackPlayer player = factory.create();
            if (player == null) throw new IllegalStateException("Playback factory returned null");
            return new TrackPlayback(player, new TrackContextImpl(host, sampledClip, scriptPlayer), id);
        } catch (Exception e) {
            log(id, "factory failed", e);
            return null;
        }
    }

    void frame(double localTime, int executionIndex, boolean firstFrame) {
        context.refresh(localTime, executionIndex);
        if (firstFrame) {
            try {
                player.start(context);
            } catch (Exception e) {
                log(id, "start failed", e);
            }
        }
        try {
            player.tick(context);
        } catch (Exception e) {
            log(id, "tick failed", e);
        }
    }

    void stop() {
        try {
            player.stop(context);
        } catch (Exception e) {
            log(id, "stop failed", e);
        }
    }

    private static void log(String id, String operation, Exception e) {
        ErrorLog.logRateLimited("Track", "external:" + id + ":" + operation, 5000L,
                "Playback callback " + operation + ": " + id, e);
    }
}
