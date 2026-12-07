package com.immersivecinematics.immersive_cinematics.script;

import com.immersivecinematics.immersive_cinematics.Config;
import com.immersivecinematics.immersive_cinematics.script.object.ClipRuntimeCache;
import com.immersivecinematics.immersive_cinematics.script.object.ClipValueView;
import com.immersivecinematics.immersive_cinematics.script.object.ObjectSlotLayout;
import com.immersivecinematics.immersive_cinematics.script.object.SampledClip;
import com.immersivecinematics.immersive_cinematics.script.track.TrackDriver;
import com.immersivecinematics.immersive_cinematics.spi.TrackTypeId;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import com.immersivecinematics.immersive_cinematics.util.ResourcePath;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * AUDIO 轨道播放器（#16 预览播放轮次语义）。
 *
 * <p>每个 clip 执行窗口对应一个 {@link CinematicAudioInstance}：文件源先走
 * {@link CinematicAudioInstance#prepare(Path)} 在渲染线程外准备 Vorbis，结果在渲染线程按帧消费，
 * 只有仍属本轮、仍在触发的窗口、未终止且未暂停时才 {@link CinematicAudioInstance#submit}；
 * {@code source=minecraft} 保留原版资源事件 / 流入口（原构造 + {@code submit(manager, null)}），
 * 不经 FFmpeg。</p>
 *
 * <p>起播门控跟随执行账本：播放头从起点之前连续跨入窗口、正好落在窗口起点、或首帧就在起点时起播；
 * 显式定位 / 重定位跳进窗口内部保持静音，必须先退回起点之前再连续跨越才会再次起播。
 * 暂停 / 恢复只走本实例的声道（{@link CinematicAudioChannels}），不暂停全局声音引擎、
 * 不影响环境音与其它播放轮次；终止 / 停止 / 断线由 {@link #onStop()} 精确清掉本轮声音与等待中的准备。</p>
 *
 * <p>淡入 / 淡出由本类逐帧折算音量：淡出终点 = min(片段有限终点, 非循环素材的自然结束位置)，
 * 循环素材（{@code file_loop}）不把素材长度当终点；无论哪种情况都不越过配置的片段终点。
 * 规则动作 {@code play_sound} 的一次性声音仍走 {@link #playOneShot} / {@link #pruneOneShots} /
 * {@link #stopOneShots} 的独立容器。</p>
 */
public class AudioTrackPlayer implements TrackDriver {

    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/Audio");

    private static final long PREPARE_FAIL_INTERVAL_MS = 60_000L;
    private static final long START_FAIL_INTERVAL_MS = 60_000L;

    /** 素材失败客户端提示的限频表（同一素材一个窗口内只提示一次；只在渲染线程读写）。 */
    private static final Map<String, Long> PREPARE_NOTICE_AT = new HashMap<>();

    /** 生产出口：原版 SoundEngine（一次性声音用；剪辑实例直接走 SoundManager / 单声道控制）。 */
    private static final SoundSink ENGINE_SINK = new SoundSink() {
        @Override
        public void play(SoundInstance instance) {
            Minecraft.getInstance().getSoundManager().play(instance);
        }

        @Override
        public void stop(SoundInstance instance) {
            Minecraft.getInstance().getSoundManager().stop(instance);
        }

        @Override
        public boolean isActive(SoundInstance instance) {
            return Minecraft.getInstance().getSoundManager().isActive(instance);
        }
    };

    /** 声音引擎出口（play / stop / isActive 三个动作；无头探针注入桩即可验证一次性声音的生命周期）。 */
    public interface SoundSink {
        void play(SoundInstance instance);

        void stop(SoundInstance instance);

        boolean isActive(SoundInstance instance);
    }

    /** 当前执行窗口的播放阶段。 */
    private enum WindowPhase {
        /** 没有已武装的窗口（跳入片段内部时保持该状态）。 */
        NONE,
        /** 刚跨入窗口起点，等待首次准备 / 构造。 */
        NEW,
        /** 文件源素材准备中（渲染线程外进行，这里只等结果）。 */
        PREPARING,
        /** 已提交给原版声音引擎。 */
        PLAYING,
        /** 本轮窗口静音（素材失败 / 自然结束 / 跳入内部）；不复活，直到下一次跨越或定位。 */
        SILENT
    }

    private final ScriptPlayer scriptPlayer;
    private final int trackIndex;

    /** 已提交的剪辑实例（每个执行窗口最多一个；正常只有当前窗口的一条）。 */
    private final Map<Clip, CinematicAudioInstance> instances = new HashMap<>(2);

    /** AUDIO 对象槽位（volume/x/y/z）：类加载时按名字解析一次，帧内直接读数组。 */
    private static final int SLOT_VOLUME = audioSlot("volume");
    private static final int SLOT_X = audioSlot("x");
    private static final int SLOT_Y = audioSlot("y");
    private static final int SLOT_Z = audioSlot("z");

    /** 片段采样缓存（按对象身份复用采样器 / 缓冲 / value 视图）。 */
    private final ClipRuntimeCache runtime = new ClipRuntimeCache(TrackTypeId.AUDIO);

    /**
     * 规则动作 {@code play_sound} 的一次性声音：不属任何 clip，随实例生命周期清理
     * （{@link #pruneOneShots} 帧内回收、{@link #onStop} 全停、{@link #stopOneShots} 规则挂起时停）。
     */
    private final List<SoundInstance> oneShots = new ArrayList<>();

    /** 声音引擎出口（一次性声音）；探针可注入桩（无头环境无 SoundEngine）。 */
    private SoundSink sink = ENGINE_SINK;

    /** 本轨道当前是否处于实例级暂停（与全局 SoundEngine 暂停无关）。 */
    private boolean paused = false;

    /**
     * 终止闩锁：{@link #onStop()} 之后不再自行起播（不复活已停片段）。
     * 下一次显式定位（{@link #onSeek()} / {@link #repositionAudio(double)}）清除它。
     */
    private boolean hold = false;

    /** 上一帧分发的播放头（连续跨越判定；NaN = 尚无上一帧）。暂停期间不推进。 */
    private double lastHead = Double.NaN;

    /** 宏观循环折返标记：下一帧按 [圈起点, 本帧头] 的实际连续段判定窗口起点。 */
    private boolean loopFold = false;

    /** 已武装的执行窗口；{@code null} = 当前播放头处保持静音。 */
    private Clip windowClip;
    private double windowStart = Double.NaN;
    private WindowPhase windowPhase = WindowPhase.NONE;

    /** 文件源素材准备结果（只在渲染线程轮询 / 消费；停止或离开窗口后只丢引用，不取消共享工作）。 */
    private CompletableFuture<CinematicAudioInstance.PreparedAudio> preparing;

    /** 当前准备窗口已解析的素材路径（错误提示复用；绝不在失败分支重复解析同一路径）。 */
    private Path preparingPath;

    /** 素材自然结束的全局时间（未知 / 循环 = +∞）。 */
    private double naturalEnd = Double.POSITIVE_INFINITY;

    private List<Clip> clips() {
        return scriptPlayer.clipsForTrack(trackIndex);
    }

    public AudioTrackPlayer(ScriptPlayer scriptPlayer, Vec3 originPos, int trackIndex) {
        this.scriptPlayer = scriptPlayer;
        this.trackIndex = trackIndex;
    }

    @Override
    public boolean isActiveAt(double globalTime) {
        return findActiveClip(globalTime) != null;
    }

    // ========== 帧驱动 ==========

    @Override
    public void onRenderFrame(double globalTime) {
        double previous = lastHead;
        lastHead = globalTime;

        // 暂停时不创建实例、不消费准备结果（等待可留存）；播放头读数仍跟踪，
        // 避免恢复时把暂停期间的外部跳变误当成连续跨越。圈折返标记留到恢复后的第一帧消费。
        if (paused) return;
        boolean fold = loopFold;
        loopFold = false;
        if (hold) return;

        // 精准压制 vanilla 背景音乐（只停 MusicManager 曲目，不影响我们自己的 SoundEngine 实例）。
        // 只在实际参与播放的帧执行：暂停 / 终止帧不触碰环境或无关声音。
        Minecraft.getInstance().getMusicManager().stopPlaying();

        Clip active = findActiveClip(globalTime);
        if (active == null) {
            if (windowClip != null || windowPhase != WindowPhase.NONE || !instances.isEmpty()) {
                resetWindow();
            }
            return;
        }

        double activeStart = scriptPlayer.windowStart(active);
        if (windowClip != active || Double.compare(windowStart, activeStart) != 0) {
            // 换片段 / 执行窗口重导（分支入口）：旧窗口的声音一律收掉
            resetWindow();
            if (crossesStart(active, previous, globalTime, fold)) {
                windowClip = active;
                windowStart = activeStart;
                windowPhase = WindowPhase.NEW;
            }
        }

        if (windowClip != active) {
            // 跳进片段内部：本轮窗口保持静音，直到退回起点之前再连续跨越
            return;
        }

        switch (windowPhase) {
            case NEW -> beginWindow(active, globalTime);
            case PREPARING -> pollPrepared(active, globalTime);
            case PLAYING -> updatePlaying(active, globalTime);
            default -> {
                // 静音窗口：不重新构造 / 不重放
            }
        }
    }

    /** 从起点进入判定：连续跨越、首帧正好落在起点、或宏观循环折返连续段内的起点。 */
    private boolean crossesStart(Clip clip, double previous, double head, boolean loopFold) {
        double start = scriptPlayer.windowStart(clip);
        if (Double.isNaN(start)) return false;
        if (loopFold) {
            // 折返后的实际连续段是 [圈起点, 本帧头]：圈起点之后、帧内首帧头之前开始的片段
            // 也属于「连续执行」的起点；只认 start == loopStart 会漏掉紧随圈起点开始的片段。
            // 起点在圈起点之前（跨圈中段）的片段无法中途对齐素材，保持静音。
            double loopStart = scriptPlayer.loopStartSeconds();
            return start >= loopStart && start <= head;
        }
        if (Double.isNaN(previous)) {
            // 首帧：只有播放头正好落在起点（脚本从 0 开始 / 精确定位到起点）才起播
            return head == start;
        }
        return previous <= start && head >= start;
    }

    /** 开始一个窗口：文件源启动准备；minecraft 源保留原版资源事件 / 流入口并立即提交。 */
    private void beginWindow(Clip clip, double globalTime) {
        ClipValueView values = runtime.values(clip);
        String sound = values.s("sound", "");
        if (sound == null || sound.isEmpty()) {
            LOGGER.warn("AUDIO clip at time {} has no sound object, skipping", clip.getStartTime());
            windowPhase = WindowPhase.SILENT;
            return;
        }

        double dur = clip.getDuration();
        double fadeIn = values.f("fade_in", 0f);
        double fadeOut = values.f("fade_out", 0f);
        if (dur > 0.0 && fadeIn + fadeOut > dur) {
            LOGGER.warn("AUDIO clip '{}' fade_in+fade_out ({}+{}) exceeds duration ({}), skipping",
                    sound, fadeIn, fadeOut, dur);
            windowPhase = WindowPhase.SILENT;
            return;
        }

        if ("minecraft".equals(values.s("source", "file"))) {
            submitInstance(clip, globalTime, null);
            return;
        }

        Path path = null;
        CompletableFuture<CinematicAudioInstance.PreparedAudio> future;
        try {
            // 路径解析本身也可能失败（非法路径）：与准备一起进入同一个错误处理，
            // 只在解析成功时把具体路径带到后续，不在失败分支重复解析。
            path = ResourcePath.resolve(sound);
            future = CinematicAudioInstance.prepare(path);
        } catch (RuntimeException e) {
            reportPrepareFailure(clip, globalTime, sound, path, e);
            windowPhase = WindowPhase.SILENT;
            return;
        }
        if (future == null) {
            reportPrepareFailure(clip, globalTime, sound, path, null);
            windowPhase = WindowPhase.SILENT;
            return;
        }
        preparingPath = path;
        preparing = future;
        windowPhase = WindowPhase.PREPARING;
    }

    /** 渲染线程消费准备结果：完成才提交；晚到结果不越过窗口终点，也不复活已终止轮次。 */
    private void pollPrepared(Clip clip, double globalTime) {
        CompletableFuture<CinematicAudioInstance.PreparedAudio> future = preparing;
        if (future == null) {
            preparingPath = null;
            windowPhase = WindowPhase.SILENT;
            return;
        }
        if (!future.isDone()) {
            return; // 暂停期间不消费；恢复后下一帧继续等
        }
        Path path = preparingPath;
        preparingPath = null;
        preparing = null;

        CinematicAudioInstance.PreparedAudio prepared;
        try {
            prepared = future.join();
        } catch (CompletionException | CancellationException e) {
            Throwable cause = e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
            reportPrepareFailure(clip, globalTime, soundOf(clip), path, cause);
            windowPhase = WindowPhase.SILENT;
            return;
        }
        if (prepared == null) {
            reportPrepareFailure(clip, globalTime, soundOf(clip), path, null);
            windowPhase = WindowPhase.SILENT;
            return;
        }

        // 晚到的结果：窗口已离开 / 轮次已终止 / 播放头越过终点 → 丢弃（不提交、不越过终点）
        if (hold || windowClip != clip || !scriptPlayer.isClipActive(clip, globalTime)) {
            windowPhase = WindowPhase.SILENT;
            return;
        }
        submitInstance(clip, globalTime, prepared);
    }

    /** 渲染线程提交：构造实例、写初始音量 / 空间位置，然后交给原版声音引擎。 */
    private void submitInstance(Clip clip, double globalTime,
                                CinematicAudioInstance.PreparedAudio prepared) {
        if (hold) {
            windowPhase = WindowPhase.SILENT;
            return;
        }

        ClipValueView values = runtime.values(clip);
        String sound = values.s("sound", "");
        String source = values.s("source", "file");
        boolean minecraftSource = "minecraft".equals(source);
        if (!minecraftSource && prepared == null) {
            reportStartFailure(clip, sound, null);
            windowPhase = WindowPhase.SILENT;
            return;
        }

        boolean loop = values.b("file_loop", false);
        float pitch = values.f("pitch", 1f);
        SoundSource category = parseCategory(values.s("category", "music"));
        double local = Math.max(0.0, scriptPlayer.executionLocalTime(clip, globalTime));
        double clipEnd = clipEndGlobal(clip);

        // 素材自然结束：只有非循环且时长可知时才是终点；音调按原版 SoundEngine 的钳制范围折算播放速率
        naturalEnd = Double.POSITIVE_INFINITY;
        if (!loop && prepared != null) {
            double duration = prepared.durationSeconds();
            if (Double.isFinite(duration) && duration > 0.0) {
                double rate = Math.max(0.5f, Math.min(2.0f, pitch));
                naturalEnd = globalTime + duration / rate;
            }
        }
        double fadeEnd = Math.min(clipEnd, naturalEnd);
        double fadeIn = values.f("fade_in", 0f);
        double fadeOut = values.f("fade_out", 0f);

        CinematicAudioInstance inst;
        try {
            // 构造保留原调用方 / 元数据语义；文件解码已在上面的准备阶段完成
            inst = new CinematicAudioInstance(sound, source, loop, pitch, category);
        } catch (RuntimeException e) {
            reportStartFailure(clip, sound, e);
            windowPhase = WindowPhase.SILENT;
            return;
        }

        SampledClip sample = runtime.sample(clip, local);
        double factor = fadeEnvelope(globalTime, windowStart, fadeEnd, fadeIn, fadeOut);
        inst.setVolume((float) (audioValue(sample, SLOT_VOLUME, 1f) * factor));

        // 两类语义：music=背景音（非空间，强制无衰减/relative）；ambient=环境音（空间，按 position_mode+attenuation）
        if (category == SoundSource.MUSIC) {
            inst.setRelative(true);
            inst.setAttenuation("none");
            inst.setPosition(Minecraft.getInstance().player != null
                    ? Minecraft.getInstance().player.position() : Vec3.ZERO);
        } else {
            inst.setAttenuation(values.s("attenuation", "linear"));
            inst.setPosition(resolveAudioPosition(values.s("position_mode", "relative"),
                    new Vec3(audioValue(sample, SLOT_X, 0f), audioValue(sample, SLOT_Y, 0f),
                            audioValue(sample, SLOT_Z, 0f))));
        }

        try {
            // minecraft 源 prepared == null：A 的 submit 走原版资源事件 / 流入口
            inst.submit(Minecraft.getInstance().getSoundManager(), prepared);
        } catch (RuntimeException e) {
            reportStartFailure(clip, sound, e);
            try {
                inst.stop();
            } catch (RuntimeException ignored) {
                // 构建失败后的清理不应掩盖原始错误
            }
            windowPhase = WindowPhase.SILENT;
            return;
        }

        instances.put(clip, inst);
        windowPhase = WindowPhase.PLAYING;
        if (Config.debugLogging) {
            LOGGER.info("audio-start clip={} instance={} sound={} local={}",
                    clip.getClipId(), System.identityHashCode(inst), sound, String.format("%.3f", local));
        }
    }

    /** 逐帧更新音量 / 位置；到达素材自然结束或片段终点后停止并保持静音（不重播）。 */
    private void updatePlaying(Clip clip, double globalTime) {
        CinematicAudioInstance inst = instances.get(clip);
        if (inst == null) {
            windowPhase = WindowPhase.SILENT;
            return;
        }

        double clipEnd = clipEndGlobal(clip);
        if (globalTime >= naturalEnd || globalTime >= clipEnd) {
            stopInstance(clip, inst);
            windowPhase = WindowPhase.SILENT;
            return;
        }

        ClipValueView values = runtime.values(clip);
        double local = Math.max(0.0, scriptPlayer.executionLocalTime(clip, globalTime));
        SampledClip sample = runtime.sample(clip, local);
        double fadeEnd = Math.min(clipEnd, naturalEnd);
        double factor = fadeEnvelope(globalTime, windowStart, fadeEnd,
                values.f("fade_in", 0f), values.f("fade_out", 0f));
        inst.setVolume((float) (audioValue(sample, SLOT_VOLUME, 1f) * factor));
        inst.setPosition(resolveAudioPosition(values.s("position_mode", "relative"),
                new Vec3(audioValue(sample, SLOT_X, 0f), audioValue(sample, SLOT_Y, 0f),
                        audioValue(sample, SLOT_Z, 0f))));
    }

    // ========== 生命周期 ==========

    /**
     * 新一轮开始（首帧预执行前）：记录本轮起点读数。
     *
     * <p>起点之前的内容视为未播放——正好落在片段起点、或首个连续帧跨过起点才触发；
     * 编辑器从播放头中段开始（{@code startHead} 落在片段内部）时保持静音，
     * 不会把预执行首帧误判成连续跨越。</p>
     */
    public void onScriptStart(double startHead) {
        hold = false;
        loopFold = false;
        resetWindow();
        lastHead = Double.isFinite(startHead) ? startHead : Double.NaN;
    }

    @Override
    public void onStop() {
        paused = false;
        hold = true;
        loopFold = false;
        resetWindow();
        stopOneShots();
        runtime.clear();
        lastHead = Double.NaN;
    }

    /** 编辑器 seek：停掉离开的片段；下一帧从 seek 目标连续推进，正好在起点或跨过起点才起播（跳入内部静音）。 */
    @Override
    public void onSeek() {
        hold = false;
        loopFold = false;
        resetWindow();
        // seekTo 已先 alignTime：执行账本游标就是这次定位的精确目标。直接用它（不读运行中的
        // 时钟，也不回退 epsilon）——正好定位到起点时下一帧仍算连续跨越；定位略过起点进入
        // 片段内部时不会被错误武装。
        double target = scriptPlayer.executions().lastHead();
        lastHead = Double.isFinite(target) ? target : Double.NaN;
    }

    /**
     * 编辑器重定位：显式定位一律停掉当前窗口的声音与等待中的准备；目标在片段内部时保持静音，
     * 正好在起点时由随后首个连续帧起播，起点之前则由之后的连续跨越起播。
     */
    public void repositionAudio(double globalTime) {
        hold = false;
        loopFold = false;
        resetWindow();
        lastHead = globalTime;
    }

    @Override
    public void onScriptReplaced() {
        List<Clip> newClips = clips();
        Map<Clip, CinematicAudioInstance> remapped = new HashMap<>(instances.size());
        for (Map.Entry<Clip, CinematicAudioInstance> e : instances.entrySet()) {
            Clip match = findMatchingClip(newClips, e.getKey());
            if (match != null) {
                remapped.put(match, e.getValue());
            } else {
                try {
                    e.getValue().stop();
                } catch (RuntimeException ignored) {
                    // 替换链路不因单个实例清理失败中断
                }
            }
        }
        instances.clear();
        instances.putAll(remapped);

        if (windowClip != null) {
            Clip match = findMatchingClip(newClips, windowClip);
            if (match != null) {
                windowClip = match;
                windowStart = scriptPlayer.windowStart(match);
            } else {
                // 窗口片段被删：丢弃等待中的准备，已提交实例已在上面停掉
                resetWindow();
            }
        }
        // 片段对象已换：采样器 / 缓冲 / value 视图全部失效（重映射用过的旧片段条目一并丢弃）
        runtime.clear();
    }

    @Override
    public void onLoopRestart() {
        // 宏观循环折返：新一圈从圈内局部时间重新推进，音频不得沿用上一圈的位置
        resetWindow();
        loopFold = true;
        lastHead = Double.NaN;
    }

    /** 幂等暂停：只冻结本轨道自己的剪辑声道与一次性声音，不调用全局 SoundEngine 暂停。 */
    public void pauseAll() {
        if (paused) return;
        paused = true;
        if (!instances.isEmpty()) {
            for (CinematicAudioInstance inst : instances.values()) {
                inst.pause();
            }
        }
        if (!oneShots.isEmpty()) {
            SoundManager manager = engineManager();
            for (int i = 0; i < oneShots.size(); i++) {
                CinematicAudioChannels.pause(manager, oneShots.get(i));
            }
        }
    }

    /** 幂等恢复：同一声道原地继续，不重播；等待中的准备继续留存。 */
    public void resumeAll() {
        if (!paused) return;
        paused = false;
        if (!instances.isEmpty()) {
            for (CinematicAudioInstance inst : instances.values()) {
                inst.resume();
            }
        }
        if (!oneShots.isEmpty()) {
            SoundManager manager = engineManager();
            for (int i = 0; i < oneShots.size(); i++) {
                CinematicAudioChannels.resume(manager, oneShots.get(i));
            }
        }
    }

    // ========== 一次性声音（规则动作 play_sound） ==========

    /**
     * 播一条一次性声音（{@code play_sound} 动作）：相对听者、无衰减的本机声音实例，记进 {@link #oneShots}
     * 容器（不属任何 clip，不进 {@link #instances}）。
     *
     * @param sound    音效事件（已解析；调用方负责未知 id 的日志）
     * @param category 声音分类（分类音量 / 静音随原版走）
     * @param volume   音量（1 = 原值）
     * @param pitch    音调（1 = 原值）
     */
    public void playOneShot(SoundEvent sound, SoundSource category, float volume, float pitch) {
        if (sound == null) return;
        playOneShot(sound.getLocation(), category, volume, pitch);
    }

    /**
     * 按音效 id 播一条一次性声音（同一实现的 id 入口；规则动作已在上游把 id 解析成 {@link SoundEvent}）。
     */
    void playOneShot(ResourceLocation soundId, SoundSource category, float volume, float pitch) {
        if (soundId == null) return;
        SoundInstance instance = new SimpleSoundInstance(soundId, category, volume, pitch,
                SoundInstance.createUnseededRandom(), false, 0, SoundInstance.Attenuation.NONE,
                0.0, 0.0, 0.0, true);
        oneShots.add(instance);
        // 交给声音引擎前登记：流未就绪时暂停也能扣住起播
        CinematicAudioChannels.control(instance);
        sink.play(instance);
        if (paused) {
            CinematicAudioChannels.pause(engineManager(), instance);
        }
        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("one-shot start: sound={} category={} size={}",
                    soundId, category, oneShots.size());
        }
    }

    /** 帧内回收已播完的一次性声音（SoundEngine 不再持有即移除；索引倒序遍历，零新增分配）。 */
    public void pruneOneShots() {
        for (int i = oneShots.size() - 1; i >= 0; i--) {
            SoundInstance instance = oneShots.get(i);
            if (!sink.isActive(instance)) {
                CinematicAudioChannels.forget(instance);
                oneShots.remove(i);
            }
        }
    }

    /** 停本实例的一次性声音并清空容器（规则挂起 / 停播；幂等）。 */
    public void stopOneShots() {
        if (oneShots.isEmpty()) return;
        for (int i = 0; i < oneShots.size(); i++) {
            SoundInstance instance = oneShots.get(i);
            sink.stop(instance);
            CinematicAudioChannels.forget(instance);
        }
        oneShots.clear();
    }

    // ========== 内部 ==========

    /** 收掉当前执行窗口：丢弃等待中的准备（不取消共享工作）、停掉已提交实例。 */
    private void resetWindow() {
        preparing = null;
        preparingPath = null;
        windowClip = null;
        windowStart = Double.NaN;
        windowPhase = WindowPhase.NONE;
        naturalEnd = Double.POSITIVE_INFINITY;
        stopInstances();
    }

    private void stopInstances() {
        if (instances.isEmpty()) return;
        for (CinematicAudioInstance inst : instances.values()) {
            try {
                inst.stop();
            } catch (RuntimeException e) {
                if (LOGGER.isDebugEnabled()) {
                    LOGGER.debug("audio instance stop failed", e);
                }
            }
        }
        instances.clear();
    }

    private void stopInstance(Clip clip, CinematicAudioInstance inst) {
        instances.remove(clip);
        try {
            inst.stop();
        } catch (RuntimeException e) {
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("audio instance stop failed", e);
            }
        }
    }

    /** 片段执行窗口的全局终点；无限执行没有有限终点。 */
    private double clipEndGlobal(Clip clip) {
        return clip.isEffectivelyInfinite() ? Double.POSITIVE_INFINITY : scriptPlayer.finiteWindowEnd(clip);
    }

    /** fade 包络：淡入从窗口起点起算，淡出在 {@code fadeEnd}（≤ 窗口终点）前完成。 */
    private static double fadeEnvelope(double now, double start, double end,
                                       double fadeIn, double fadeOut) {
        double factor = 1.0;
        if (fadeIn > 0.0 && now < start + fadeIn) {
            factor = (now - start) / fadeIn;
        }
        if (fadeOut > 0.0) {
            double remaining = end - now;
            if (remaining < fadeOut) {
                factor = Math.min(factor, remaining / fadeOut);
            }
        }
        return Math.max(0.0, Math.min(1.0, factor));
    }

    private Vec3 resolveAudioPosition(String positionMode, Vec3 offset) {
        if ("relative".equals(positionMode)) {
            // 相对模式锚点=当前真实听者：listener=camera 时是镜头，listener=player 时是玩家
            return AudioListenerController.getListenerPosition().add(offset);
        }
        return offset;
    }

    /** 片段的声音 id（value-only 对象）。 */
    private String soundOf(Clip clip) {
        return runtime.values(clip).s("sound", "");
    }

    /** 按「声音 + 音源 + 起点 + 时长」把旧片段的重映射到替换后的脚本（保持本轮声音不重启）。 */
    private Clip findMatchingClip(List<Clip> newClips, Clip old) {
        String sound = soundOf(old);
        String source = runtime.values(old).s("source", "file");
        for (int i = 0; i < newClips.size(); i++) {
            Clip candidate = newClips.get(i);
            if (Objects.equals(soundOf(candidate), sound)
                    && Objects.equals(runtime.values(candidate).s("source", "file"), source)
                    && Math.abs(candidate.getStartTime() - old.getStartTime()) < 0.001f
                    && Math.abs(candidate.getDuration() - old.getDuration()) < 0.001f) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * 准备失败：始终写 ErrorLog；仅当失败仍属于当前有效窗口时，给当前玩家一条带
     * 具体素材路径 / id 与原因的客户端消息（同素材限频，已停 / 跳离 / 终止 / 越界一律不展示）。
     *
     * @param path 已解析的具体路径；路径本身非法时为 {@code null}（消息改用素材 id，不重复解析）
     */
    private void reportPrepareFailure(Clip clip, double globalTime, String sound, Path path, Throwable error) {
        String detail = error == null ? "未知错误"
                : (error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage());
        String source = sound == null || sound.isEmpty() ? "<未知素材>" : sound;
        String target = path != null ? path.toString() : source + "（路径无法解析）";
        String message = "AUDIO 素材准备失败：" + target + "（sound=" + source
                + "，clip=" + clip.getClipId() + "）— " + detail;
        String logKey = "audio-prepare:" + (path != null ? path : source);
        if (error != null) {
            ErrorLog.logRateLimited("Audio", logKey, PREPARE_FAIL_INTERVAL_MS, message, error);
        } else {
            ErrorLog.logRateLimited("Audio", logKey, PREPARE_FAIL_INTERVAL_MS, message);
        }
        if (!isWindowCurrent(clip, globalTime)) {
            return;
        }
        notifyPrepareFailure(path != null ? path.toString() : source, message);
    }

    /** 失败是否仍属于当前有效窗口：已停止 / 跳离 / 终止或播放头已越过片段窗口都不展示。 */
    private boolean isWindowCurrent(Clip clip, double globalTime) {
        return !hold && windowClip == clip && scriptPlayer.isClipActive(clip, globalTime);
    }

    /** 渲染线程的客户端提示：同一素材按 {@link #PREPARE_FAIL_INTERVAL_MS} 限频。 */
    private static void notifyPrepareFailure(String materialKey, String message) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.player == null) {
            return;
        }
        long now = System.currentTimeMillis();
        Long last = PREPARE_NOTICE_AT.get(materialKey);
        if (last != null && now - last < PREPARE_FAIL_INTERVAL_MS) {
            return;
        }
        PREPARE_NOTICE_AT.put(materialKey, now);
        minecraft.player.displayClientMessage(Component.literal(message), false);
    }

    private void reportStartFailure(Clip clip, String sound, Throwable error) {
        String detail = error == null ? "准备结果缺失"
                : (error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage());
        String message = "AUDIO 素材起播失败：" + sound + "（clip=" + clip.getClipId() + "）— " + detail;
        if (error != null) {
            ErrorLog.logRateLimited("Audio", "audio-start:" + sound, START_FAIL_INTERVAL_MS, message, error);
        } else {
            ErrorLog.logRateLimited("Audio", "audio-start:" + sound, START_FAIL_INTERVAL_MS, message);
        }
    }

    private static int audioSlot(String path) {
        int slot = ObjectSlotLayout.of(TrackTypeId.AUDIO).slotOf(path);
        if (slot < 0) {
            throw new IllegalStateException("AUDIO 缺少对象声明: " + path);
        }
        return slot;
    }

    private Clip findActiveClip(double globalTime) {
        for (Clip clip : clips()) {
            if (scriptPlayer.isClipActive(clip, globalTime)) return clip;
        }
        return null;
    }

    /** 槽位读取：作者声明过用采样值，否则回落 schema 缺省（未声明槽位的数值无意义）。 */
    private static float audioValue(SampledClip sample, int slot, float fallback) {
        return sample.present(slot) ? sample.f(slot) : fallback;
    }

    private static SoundSource parseCategory(String category) {
        if ("ambient".equalsIgnoreCase(category)) return SoundSource.AMBIENT;
        // 背景音（music 及任何其它/旧值）统一归 MUSIC——只保留两类，不写兼容
        return SoundSource.MUSIC;
    }

    /** 原版声音引擎（无头探针 / 未初始化时返回 null；单声道控制内部会安全跳过）。 */
    private static SoundManager engineManager() {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft != null ? minecraft.getSoundManager() : null;
    }
}
