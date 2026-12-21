package com.immersivecinematics.immersive_cinematics.script.event;

import com.immersivecinematics.immersive_cinematics.script.CinematicScript;
import com.immersivecinematics.immersive_cinematics.script.Clip;
import com.immersivecinematics.immersive_cinematics.script.Timeline;
import com.immersivecinematics.immersive_cinematics.script.TimelineTrack;
import com.immersivecinematics.immersive_cinematics.spi.TrackTypeId;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/**
 * 编辑器预览的一轮 EVENT 游标运行时（客户端主线程；不触网）。
 *
 * <p>与正式播放的差异只在所有权：正式播放由服务端 {@code ScriptPlayback} 持有事件运行时，
 * 预览的轮次由本类持有。事件编译、合法片段范围和命令文本规范完全复用
 * {@link EventClipRuntime} / {@link EventSeekPlan}：</p>
 * <ul>
 *   <li>只编译 {@link TrackTypeId#EVENT} 轨上声明了 {@code command} 的片段，按时间轴顺序、片段内按下标稳定推进；</li>
 *   <li>时间一律以脚本绝对秒传入，内部换算成片段局部秒；</li>
 *   <li>命令 {@code null} / 空串是占位，游标前进但不交给 {@code sendCommand}；</li>
 *   <li>片段末端包含：{@code time == duration} 的记录在扫描到片段末端时触发。</li>
 * </ul>
 *
 * <p>轮次语义：{@link #start(CinematicScript, double)} 替换旧轮；非零开播把游标定在起点之后
 * （起点及以前不触发），零秒开播保留初始游标，使第一次 {@link #advance(double, Consumer)}
 * （可以精确传入 {@code 0}）纳入零秒事件。{@link #update(CinematicScript)} 只对活动轮生效，
 * 以已扫描的精确绝对位置为开区间下界重建草稿，因此热更不会补发已过去的事件，未扫描过的
 * 零秒事件仍由第一次 advance 消费。{@link #advance(double, Consumer)} 只消费从上次扫描位置到
 * 精确 {@code toSeconds} 的连续区间，重复或回退位置幂等；{@link #seek(double)} 始终是开区间
 * 定位且只移动游标；{@link #clear()} 结束本轮并丢弃片段与游标。</p>
 */
public final class PreviewEventRuntime {

    private static final String COMMAND_PATH = "command";

    private boolean active;
    private List<Clip> eventClips = Collections.emptyList();
    private List<EventClipRuntime> runtimes = Collections.emptyList();
    /** 已扫描到的脚本绝对秒；{@code -inf} = 本轮尚未扫描（零秒事件仍待消费）。 */
    private double scannedThrough = Double.NEGATIVE_INFINITY;

    public PreviewEventRuntime() {}

    /**
     * 开始新的一轮：丢弃旧轮的片段、游标与已触发集合。
     *
     * @param script       脚本草稿；{@code null} 视为无事件的空轮
     * @param startSeconds 开播脚本绝对秒；非有限或 {@code <= 0} 按零秒开播
     */
    public void start(CinematicScript script, double startSeconds) {
        active = true;
        scannedThrough = Double.NEGATIVE_INFINITY;
        rebuild(script, new Object());

        double start = Double.isFinite(startSeconds) && startSeconds > 0.0 ? startSeconds : 0.0;
        if (start > 0.0) {
            EventSeekPlan.resetAll(eventClips, runtimes, start);
            scannedThrough = start;
        }
    }

    /**
     * 活动轮更换草稿：以已扫描的精确位置为开区间下界重建，只影响未来事件。
     *
     * <p>尚未扫描过（{@link #start} 后还没 {@link #advance}）时保持初始游标，零秒事件仍待消费。</p>
     *
     * @param script 新草稿；{@code null} 视为无事件的空草稿
     */
    public void update(CinematicScript script) {
        if (!active) return;
        rebuild(script, new Object());
        if (scannedThrough != Double.NEGATIVE_INFINITY) {
            EventSeekPlan.resetAll(eventClips, runtimes, scannedThrough);
        }
    }

    /**
     * 连续前进并逐条交出本区间内触发的 EVENT 命令。
     *
     * <p>区间是 {@code (上次扫描位置, toSeconds]}；零秒开播后的第一次调用应传入开播位置
     * （通常精确为 {@code 0}）。调用方只在连续前进或完成暂停捕获的连续区间时推进；
     * 重复位置、回退位置都不触发任何事件。</p>
     *
     * @param toSeconds   目标脚本绝对秒
     * @param sendCommand 命令接收方；{@code null} 时只推进游标
     */
    public void advance(double toSeconds, Consumer<String> sendCommand) {
        if (!active || !(toSeconds > scannedThrough)) return;

        for (int i = 0; i < eventClips.size(); i++) {
            Clip clip = eventClips.get(i);
            EventClipRuntime runtime = runtimes.get(i);

            double clipStart = clip.getStartTime();
            double duration = clip.getDuration();
            double clipEnd = duration < 0.0 ? Double.POSITIVE_INFINITY : clipStart + duration;

            if (toSeconds < clipStart || scannedThrough >= clipEnd) continue;

            // 在局部时间钳制，保证 duration 上的关键帧不会因全局 float 加减舍入被漏掉。
            double toLocal = toSeconds >= clipEnd ? duration : toSeconds - clipStart;
            if (toLocal <= runtime.scannedThrough()) continue;

            int start = runtime.cursor();
            int end = runtime.advance(toLocal);
            if (sendCommand == null) continue;
            for (int j = start; j < end; j++) {
                String command = runtime.record(j).command();
                if (command != null && !command.isEmpty()) {
                    sendCommand.accept(command);
                }
            }
        }

        scannedThrough = toSeconds;
    }

    /**
     * 显式定位：游标移到目标之后的下一条（开区间），已触发标记清空，但目标及以前不补触发。
     *
     * <p>仅移动游标；暂停态、播放钟与音频不归本类管理。非有限或负数目标按 {@code 0} 处理。</p>
     *
     * @param targetSeconds 目标脚本绝对秒
     */
    public void seek(double targetSeconds) {
        if (!active) return;
        double target = Double.isFinite(targetSeconds) && targetSeconds > 0.0 ? targetSeconds : 0.0;
        EventSeekPlan.resetAll(eventClips, runtimes, target);
        scannedThrough = target;
    }

    /** 结束本轮：丢弃片段、游标与已触发集合；之后 update / advance / seek 均不生效。 */
    public void clear() {
        active = false;
        eventClips = Collections.emptyList();
        runtimes = Collections.emptyList();
        scannedThrough = Double.NEGATIVE_INFINITY;
    }

    private void rebuild(CinematicScript script, Object instanceToken) {
        List<Clip> clips = collectEventClips(script);
        List<EventClipRuntime> compiled = new ArrayList<>(clips.size());
        for (Clip clip : clips) {
            compiled.add(EventClipRuntime.compile(clip, instanceToken));
        }
        eventClips = clips;
        runtimes = compiled;
    }

    /** 与服务端 {@code ScriptEventManager#extractEventClips} 相同的合法片段范围与稳定顺序。 */
    private static List<Clip> collectEventClips(CinematicScript script) {
        if (script == null) return Collections.emptyList();
        Timeline timeline = script.getTimeline();
        if (timeline == null) return Collections.emptyList();
        List<TimelineTrack> tracks = timeline.getTracks();
        if (tracks == null) return Collections.emptyList();

        List<Clip> clips = new ArrayList<>();
        for (TimelineTrack track : tracks) {
            if (track == null || !TrackTypeId.EVENT.equals(track.getType())) continue;
            List<Clip> trackClips = track.getClips();
            if (trackClips == null) continue;
            for (Clip clip : trackClips) {
                if (clip != null && clip.getObjects().contains(COMMAND_PATH)) {
                    clips.add(clip);
                }
            }
        }
        return clips;
    }
}
