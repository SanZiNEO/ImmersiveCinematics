package com.immersivecinematics.immersive_cinematics.script;

import com.immersivecinematics.immersive_cinematics.mixin.SoundEngineAccessor;
import com.immersivecinematics.immersive_cinematics.mixin.SoundManagerAccessor;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.ChannelAccess;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.client.sounds.SoundManager;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * 单条声道的精确暂停 / 恢复（#16）。只操作 {@code SoundEngine.instanceToChannel} 里该声音自己的
 * {@link ChannelAccess.ChannelHandle}，<b>不</b>调用 {@code SoundManager#pause/resume} 或
 * {@code SoundEngine#pause/resume} 这类全局入口——环境音与其它播放轮次不受影响。
 *
 * <p>未就绪竞态：{@code SoundEngine.play} 先把声音与其声道登记进映射，之后才在流 future 完成时
 * 调 {@code Channel#play()}。暂停可能发生在两条路径之间：</p>
 * <ul>
 *   <li>冻结请求落在登记之后、起播之前——{@code ChannelMixin} 在 {@code play()} 入口按本类记录的
 *       声音身份扣住起播，流稍后到达也不会自行发声；</li>
 *   <li>恢复先到——已扣住的起播在恢复时补发；真正暂停过的声道只 {@code unpause}，不重播。</li>
 * </ul>
 *
 * <p>停止不走本类：实例 {@code stop()} 经 {@code SoundManager#stop} 精确停自己的声道。
 * {@code SoundEngineMixin} 在该入口 <b>同步</b>登记终止身份（{@link #isStopped}）后再异步停声道：
 * 流 future 的迟到回调即使排在 stop 任务之前执行，也会在 {@code ChannelMixin.play} 按精确身份
 * 被扣住，不会复活已停声音。原版只在声道进入 {@code AL_STOPPED} 时回收句柄；被暂停扣住、
 * 尚未 play 的 {@code AL_INITIAL} 声道不会被 tick 回收，恢复时仍能补发同一声道起播。</p>
 */
public final class CinematicAudioChannels {

    private static final long ACCESS_FAIL_INTERVAL_MS = 30_000L;

    /**
     * 已请求暂停的声音身份（弱引用，实例停止/清理后自动消失；本类不持有播放生命周期）。
     * 若声道尚未起播，{@code ChannelMixin} 在 {@code play()} 入口读它决定是否扣住起播。
     */
    private static final Set<SoundInstance> PAUSED =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<SoundInstance, Boolean>()));

    /**
     * 允许本类介入的声音身份：本模组的剪辑实例天然可辨（{@code CinematicAudioInstance}），
     * 一次性声音（{@code play_sound}）在播放前显式登记。其它声音的声道只在每次起播时复位控制位，
     * 不登记身份、不参与暂停判定。
     */
    private static final Set<SoundInstance> CONTROLLED =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<SoundInstance, Boolean>()));

    /**
     * 已同步发布的终止身份（弱引用）：在 {@code SoundEngine.stop} 入口、异步声道任务之前登记。
     * 流 future 的迟到回调在 stop 任务之前执行时，{@code ChannelMixin} 仍按此身份拦下起播，
     * 不复活已停声音。本模组实例不复用，身份无需清除；弱键随实例回收。
     */
    private static final Set<SoundInstance> STOPPED =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<SoundInstance, Boolean>()));

    private CinematicAudioChannels() {
    }

    /** 登记一条本模组要按声道控制的一次性声音（必须在交给 {@code SoundManager#play} 之前调用）。 */
    public static void control(SoundInstance sound) {
        if (sound != null) {
            CONTROLLED.add(sound);
        }
    }

    /** 该声音是否归本类控制（供 {@code SoundEngineMixin} 决定是否登记声道身份）。 */
    public static boolean isControlled(SoundInstance sound) {
        return sound != null && CONTROLLED.contains(sound);
    }

    /**
     * 冻结该声音自己的声道（幂等）。暂停请求先写入身份集合，再向声道下发；
     * 流尚未就绪时由 {@code ChannelMixin} 的起播门禁接手，不会稍后自行发声。
     */
    public static void pause(SoundManager manager, SoundInstance sound) {
        if (sound == null || isStopped(sound)) {
            return;
        }
        // 先发布暂停意图，再登记控制身份：迟到流回调在任意中间态都只能看到「暂停」。
        PAUSED.add(sound);
        CONTROLLED.add(sound);
        ChannelAccess.ChannelHandle handle = handle(manager, sound);
        if (handle == null) {
            return;
        }
        handle.execute(channel -> {
            if (channel instanceof CinematicSoundChannel controlled) {
                controlled.immersivecinematics$pause();
            } else {
                channel.pause();
            }
        });
    }

    /**
     * 恢复该声音自己的声道（幂等，同一声道原地继续）。只处理本类登记过的声音，
     * 不触碰全局暂停或其它声音的声道。
     */
    public static void resume(SoundManager manager, SoundInstance sound) {
        if (sound == null || isStopped(sound) || !CONTROLLED.contains(sound)) {
            return;
        }
        PAUSED.remove(sound);
        ChannelAccess.ChannelHandle handle = handle(manager, sound);
        if (handle == null) {
            return;
        }
        handle.execute(channel -> {
            if (channel instanceof CinematicSoundChannel controlled) {
                controlled.immersivecinematics$resume();
            } else {
                channel.unpause();
            }
        });
    }

    /** 该声音当前是否处于本类的暂停态（{@code ChannelMixin} 起播门禁读取）。 */
    public static boolean isPaused(SoundInstance sound) {
        return sound != null && PAUSED.contains(sound);
    }

    /** 该声音是否已同步发布终止意图（迟到起播回调按此身份门禁，永不复活）。 */
    public static boolean isStopped(SoundInstance sound) {
        return sound != null && STOPPED.contains(sound);
    }

    /**
     * 停止 / 清理时摘下控制记录（不取消任何共享准备任务），并为本模组声音同步发布终止身份。
     *
     * <p>{@code SoundEngineMixin} 在 {@code SoundEngine.stop} 的 HEAD 调用本方法：此刻必先于
     * 异步 stop 任务；{@code ChannelMixin.play} 的迟到回调据此被拦下，不会在 stop 任务之前
     * 抢先发声。只标记本模组声音，避免影响原版声音实例的后续复用。</p>
     */
    public static void forget(SoundInstance sound) {
        if (sound == null) {
            return;
        }
        // 先发布终止身份，再摘暂停 / 控制记录：声线程的迟到 play 门禁一旦看到任何中间态，
        // 也只会继续看到「已停」，不会出现「暂停已摘、终止未立」的允许窗口。
        if (sound instanceof CinematicAudioInstance || CONTROLLED.contains(sound)) {
            STOPPED.add(sound);
        }
        CONTROLLED.remove(sound);
        PAUSED.remove(sound);
    }

    private static ChannelAccess.ChannelHandle handle(SoundManager manager, SoundInstance sound) {
        if (manager == null) {
            return null;
        }
        try {
            SoundEngine engine = ((SoundManagerAccessor) manager).immersivecinematics$soundEngine();
            if (engine == null) {
                return null;
            }
            return ((SoundEngineAccessor) engine).immersivecinematics$instanceToChannel().get(sound);
        } catch (RuntimeException e) {
            // Mixin 边界：访问器不可用不应扩大成播放崩溃；限频留痕
            ErrorLog.logRateLimited("Audio", "channel:access", ACCESS_FAIL_INTERVAL_MS,
                    "单声道访问失败（本次暂停/恢复未下发）", e);
            return null;
        }
    }
}
