package com.immersivecinematics.immersive_cinematics.script;

import com.immersivecinematics.immersive_cinematics.camera.CameraManager;
import com.immersivecinematics.immersive_cinematics.client.post.ColorAdjustParams;
import com.immersivecinematics.immersive_cinematics.control.CompletionReason;
import com.immersivecinematics.immersive_cinematics.control.ExitReason;
import com.immersivecinematics.immersive_cinematics.overlay.OverlayManager;
import com.immersivecinematics.immersive_cinematics.script.execution.ClipExecutionLedger;
import com.immersivecinematics.immersive_cinematics.script.execution.ClipTimeSource;
import com.immersivecinematics.immersive_cinematics.script.object.SampledClip;
import com.immersivecinematics.immersive_cinematics.script.track.TrackDriver;
import com.immersivecinematics.immersive_cinematics.script.track.TrackRegistry;
import com.immersivecinematics.immersive_cinematics.spi.TrackTypeId;
import com.immersivecinematics.immersive_cinematics.util.Clock;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.monster.EntityMob;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.util.SoundCategory;
import net.minecraft.util.SoundEvent;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 脚本播放器 —— 驱动 {@link CinematicScript} 的运行时播放。
 *
 * 管理播放时间（按本实例的 {@link Clock} 换算）；创建并调度 {@link TrackDriver} 实例
 * （相机 / 黑边 / 音频 / 事件）；持有当前脚本的运行时行为（{@link ScriptMeta.RuntimeBehavior}）；
 * 处理脚本结束与 {@code hold_at_end} 驻留。宏观循环开启时对外分发圈内局部时间。
 *
 * 轨道处理全部在各自的 TrackDriver 内完成，本类只做调度与时间 / 内容事实的账本。
 */
public class ScriptPlayer implements ClipTimeSource {

    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/ScriptPlayer");

    /**
     * hold_at_end 的驻留读数偏移：驻留位置 = 内容终点 − 本值，略小于终点以免内容谓词判定脚本已结束；
     * 偏移量在视觉上不可察觉，插值仍取最后一帧的值。
     */
    private static final double HOLD_END_EPSILON = 0.0001;

    /** 内容末端一致性提示的最小输出间隔（毫秒；执行账本超过派生末端时限频提示作者）。 */
    private static final long OVERRUN_WARN_INTERVAL_MS = 10_000L;

    // ========== 状态 ==========

    private CinematicScript script;
    private boolean playing = false;

    // 虚拟时间驱动（单位：秒，double 精度）
    private double startGameTimeSeconds = 0;

    /**
     * 挂起期间保持的内容位置（已播放秒；NaN = 未挂起）：{@link #beginSuspend()} 记下挂起瞬间的读数，
     * 挂起中 {@link #getElapsedSeconds()} 恒返回它，{@link #endSuspend()} 以它重定起始读数——
     * 挂起时长不累计（位置即真源，恢复从该位置续）。
     */
    private double heldElapsed = Double.NaN;

    /**
     * 本实例的时钟源（{@link Clock}，秒）：默认 = 游戏共享虚拟时钟；编辑器播放实例注入编辑器播放头。
     * 编辑器播放与游戏播放各自独立计时，任一侧的暂停 / 播放不影响另一侧的时间轴。
     */
    private Clock clockSource = CameraManager.INSTANCE::getGameTimeSeconds;

    /**
     * 时钟源是否由调用方显式注入（编辑器播放头）。编辑器实例创建后会立刻用 seekTo /
     * repositionAudio 接管音频定位；预执行首帧若先起播，只会在同一调用栈里被立即停掉
     * （原生流瞬发）。故只在这种已注入时钟的编辑器边界跳过音频预执行，正式游戏链不变。
     */
    private boolean externalClockSource = false;

    // 相对模式基准位置（玩家激活时的位置）
    private Vec3d originPos = Vec3d.ZERO;

    // EVENT 的玩家位置/朝向随本实例执行账本采样，命令由服务端独立推进。
    private final PlayerMoveController playerMovement = new PlayerMoveController();

    /**
     * 层归属 token（不透明，值 = 创建本播放器的播放实例引用）：建层时随 {@link #owner()} 传给覆盖层，
     * 使渐出 / 动画判定 / 退场清理按实例过滤。{@code Object} 类型以免 script/ → camera/ 包依赖；
     * 未接线时为 {@code null}（层为无主层）。
     */
    private Object owner;

    /** 接线层归属（由 {@code PlaybackInstance} 在 start / replaceScript 时注入；幂等）。 */
    public void attachOwner(Object owner) {
        this.owner = owner;
    }

    /** 本播放器的层归属 token；未接线时为 {@code null}（无主层）。 */
    public Object owner() {
        return owner;
    }

    public PlayerMoveController getPlayerMovement() { return playerMovement; }

    // 当前活跃的脚本运行时行为（从 ScriptMeta.RuntimeBehavior 直接持有）
    private ScriptMeta.RuntimeBehavior currentBehavior = null;

    /**
     * 宏观循环区间起点 a（秒）：timeline {@code loop_start}，缺省 0（负值按 0 处理）。
     * 语义 = "从 a 到 b 这一段重复执行"——循环是播放控制（执行层的重复），不是时间折叠。
     */
    private double macroLoopStart = 0.0;

    /**
     * 宏观循环区间终点 b（秒）；NaN = 未启用宏观循环（时间照直走）。
     * b 优先取 timeline 显式声明的 {@code loop_end}（作者声明的子区间），缺省取宏观末端。
     * 脚本开始时推导一次并缓存。
     */
    private double macroLoopEnd = Double.NaN;

    /** 圈长度（b − a，秒）；macroLoopEnd 有效时恒 &gt; 0 */
    private double macroLoopSpan = 0.0;

    /** 宏观循环次数：-1 = 无限重复（脚本不再自然结束）；正整数 N = 重复 N 圈后自然结束 */
    private int macroLoopCount = -1;

    /** 是否允许宏观循环（编辑器播放实例关闭：编辑器播放按真实时间线播放，循环不展开也不折叠） */
    private boolean macroLoopAllowed = true;

    /** 上一帧分发给轨道的圈内局部时间（检测圈边界折返）；NaN = 无上一帧 */
    private double lastLocalElapsed = Double.NaN;

    /**
     * 执行账本：执行次数 / 执行身份 / 局部采样时间 / 完成事实的唯一真源。
     * 换脚本时按新脚本重建（{@link #start} / {@link #replaceScript}），seek / 宏观折返走
     * {@link ClipExecutionLedger#reset(double)}，正常帧走 {@link ClipExecutionLedger#advance(double)}。
     */
    private ClipExecutionLedger executions = new ClipExecutionLedger(null);

    /**
     * 自然完成的额外执行依赖（缺省 = 无）：返回 {@code true} 时 {@link #allContentConsumed()} 视为
     * 未完成——判定成功后已承诺但尚未释放的规则动作不得被主线采样结束静默丢弃
     * （{@code ROUND-I-4-MAP} §3.4）。只推迟「已完成」结论，不冻结内容推进。
     */
    private java.util.function.BooleanSupplier completionDependency = () -> false;

    /**
     * 本帧分发给轨道的时间轴读数（秒；宏观循环 = 圈内局部时间）——片段活跃窗判定的唯一读侧出口
     * （{@code ClipModifierGate} 按它比较声明片段的窗口）。初始为 {@code 0}，{@link #start} 后为首帧预执行时间。
     */
    private double timelineTime = 0.0;

    private boolean stopping = false;

    // TrackDriver 调度列表
    private List<TrackDriver> trackPlayers = Collections.emptyList();

    /**
     * 隐式轨道表：脚本级独立片段（{@code clips[]}）按 {@code track} 类型分组，每个不同类型一条，
     * 顺序 = 首次出现顺序；{@code EVENT} 的玩家控制不经 TrackDriver，不建。
     *
     * <p>隐式轨道索引 = {@code timeline.tracks.size() + k}（k = 本表下标），与 timeline 轨道索引空间
     * 不相交——独立片段不混入 timeline 轨道，同类型多轨道的既有行为不受影响。与 {@link #script} 同源，
     * 在 {@link #start} / {@link #replaceScript} 里随脚本刷新，{@link #stop} 清空。</p>
     */
    private List<TimelineTrack> implicitTracks = Collections.emptyList();

    /** 本帧活跃 CAMERA 片段的拼接缓冲（{@link #collectActiveCameraClips()} 复用；调用方可当帧追加）。 */
    private final List<Clip> activeCameraClips = new ArrayList<>();

    /** 本帧活跃 CAMERA lane 的拼接缓冲（{@link #activeCameraLanes()} 复用；仅本帧有效）。 */
    private final List<CameraLane> activeCameraLanes = new ArrayList<>(2);

    /** {@link #activeCameraLanes} 的只读视图（零分配；内容随上面的缓冲每次刷新）。 */
    private final List<CameraLane> activeCameraLanesView = Collections.unmodifiableList(activeCameraLanes);

    /** CAMERA lane 调色的曲线缓存（与 ADJUST 分开持有）；脚本替换 / 停播时清空。 */
    private final ColorAdjustSampler.CurveCache cameraLaneCurves = new ColorAdjustSampler.CurveCache();

    /**
     * 规则动作 {@code play_sound} 的一次性发声宿主（懒建）：与轨道列表无关——
     * 没有 AUDIO 轨道的脚本同样能发声。不参与轨道分发（只用到一次性声音容器 / 回收 / 停止），
     * 随实例停止清理（见 {@link #cleanupTrackPlayers()}）。
     */
    private AudioTrackPlayer oneShotHost;

    /**
     * 按轨道索引取 clips（动态数据源；支持同类型多条轨道，如 OVERLAY）。
     *
     * <p>索引空间 = timeline 轨道（{@code [0, timeline.size())}）+ 隐式轨道
     * （{@code [timeline.size(), timeline.size() + implicitTracks.size())}）。timeline 索引的返回值与
     * 改动前逐项一致（仍是 {@code tracks.get(i).getClips()}）；隐式索引返回该类型下全部独立片段，
     * 保持 {@code clips[]} 原顺序。</p>
     */
    public List<Clip> clipsForTrack(int trackIndex) {
        if (script == null || trackIndex < 0) return Collections.emptyList();
        List<TimelineTrack> tracks = script.getTimeline().getTracks();
        if (trackIndex < tracks.size()) return tracks.get(trackIndex).getClips();
        int implicitIndex = trackIndex - tracks.size();
        return implicitIndex < implicitTracks.size()
                ? implicitTracks.get(implicitIndex).getClips()
                : Collections.emptyList();
    }

    /**
     * 增量替换脚本数据（编辑器编辑路径）：只替换 {@link CinematicScript} 引用并通知各 TrackDriver
     * 复位 / 重映射，不重建 TrackDriver、不重新解码音频；相机 / 音频在下一帧用新数据驱动。
     */
    public void replaceScript(CinematicScript newScript) {
        if (newScript == null) return;
        // LUT：旧脚本的 clip 引用释放（新脚本的片段在下一帧采样时按新 clipId 重新登记）
        releaseLutClipRefs(this.script);
        List<TimelineTrack> oldTracks = script != null ? script.getTimeline().getTracks() : null;
        List<TimelineTrack> newTracks = newScript.getTimeline().getTracks();
        // 隐式轨道表必须在 layoutChanged 判定之前算出（判定要比对类型序列），并在重建驱动之前落到字段
        List<TimelineTrack> oldImplicit = implicitTracks;
        List<TimelineTrack> newImplicit = buildImplicitTracks(newScript);
        boolean layoutChanged = !sameTrackLayout(oldTracks, oldImplicit, newTracks, newImplicit);

        this.script = newScript;
        this.implicitTracks = newImplicit;
        this.currentBehavior = newScript.getMeta() != null ? newScript.getMeta().getBehavior() : null;
        this.executions = new ClipExecutionLedger(newScript);
        this.executions.reset(timelineTime);
        this.computeMacroLoop();

        if (layoutChanged) {
            // 轨道布局变化(轨道数/类型顺序不同):旧 TrackDriver 绑定的轨道索引对新脚本失效,
            // 必须重建——否则编辑器加载不同轨道结构的脚本后,OVERLAY/AUDIO 等会读到错位/越界的轨道
            // (症状:OVERLAY 层不出现、AUDIO 把字幕轨当音频报错)
            Minecraft mc = Minecraft.getMinecraft();
            if (mc.player != null) this.originPos = mc.player.getPositionVector();
            cleanupTrackPlayers();
            buildTrackPlayers(newScript);
            // 重建的音频轨把当前播放头当作本轮起点：片段起点落在当前之后仍可连续跨入
            notifyAudioScriptStart(timelineTime);
        } else {
            for (TrackDriver tp : trackPlayers) {
                try {
                    tp.onScriptReplaced();
                } catch (Exception e) {
                    com.immersivecinematics.immersive_cinematics.util.ErrorLog.log("Playback", "TrackDriver onScriptReplaced 异常", e);
                }
            }
        }
        // 片段对象已换：CAMERA lane 的曲线解析结果失效
        cameraLaneCurves.clear();
        playerMovement.replaceScript(newScript);
    }
    /**
     * 轨道布局相同判断：timeline 轨道与隐式轨道的「数量 + 类型顺序」都一致（忽略 clip 内容）。
     * 隐式轨道参与比较：独立片段换了轨道类型集合时，旧驱动绑定的隐式索引对新脚本失效。
     */
    private static boolean sameTrackLayout(List<TimelineTrack> a, List<TimelineTrack> aImplicit,
                                           List<TimelineTrack> b, List<TimelineTrack> bImplicit) {
        return sameTrackTypes(a, b) && sameTrackTypes(aImplicit, bImplicit);
    }

    /** 类型序列比较（{@code null} = 不同；忽略 clip 内容）。 */
    private static boolean sameTrackTypes(List<TimelineTrack> a, List<TimelineTrack> b) {
        if (a == null || b == null) return false;
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (!a.get(i).getType().equals(b.get(i).getType())) return false;
        }
        return true;
    }

    /**
     * 由脚本级独立片段建隐式轨道表：按 {@code track} 类型分组，每个不同类型一条，顺序 = 首次出现顺序。
     * {@code EVENT} 的玩家控制另走 {@link PlayerMoveController}，不占 TrackDriver 索引。
     */
    private static List<TimelineTrack> buildImplicitTracks(CinematicScript script) {
        if (script == null) return Collections.emptyList();
        List<Clip> standalone = script.getStandaloneClips();
        if (standalone.isEmpty()) return Collections.emptyList();
        Map<TrackTypeId, List<Clip>> grouped = new LinkedHashMap<>();
        for (Clip clip : standalone) {
            TrackTypeId type = clip.getTrackType();
            if (type == null || TrackTypeId.EVENT.equals(type)) continue;
            grouped.computeIfAbsent(type, key -> new ArrayList<>()).add(clip);
        }
        if (grouped.isEmpty()) return Collections.emptyList();
        List<TimelineTrack> tracks = new ArrayList<>(grouped.size());
        for (Map.Entry<TrackTypeId, List<Clip>> entry : grouped.entrySet()) {
            tracks.add(new TimelineTrack(entry.getKey(),
                    Collections.unmodifiableList(new ArrayList<>(entry.getValue()))));
        }
        return Collections.unmodifiableList(tracks);
    }

    /**
     * 按脚本轨道创建 TrackDriver（EVENT 轨道跳过；trackIndex 用原始索引，轨道布局变化时必须重建）。
     * 先建 timeline 轨道驱动，再按 {@link #implicitTracks} 建隐式轨道驱动（索引 = timeline 轨道数 + k）。
     */
    private void buildTrackPlayers(CinematicScript script) {
        trackPlayers = new ArrayList<>();
        List<TimelineTrack> tracks = script.getTimeline().getTracks();
        for (int ti = 0; ti < tracks.size(); ti++) {
            TimelineTrack track = tracks.get(ti);
            // EVENT 不建 TrackDriver：玩家控制与命令分别走各自的路径。
            TrackDriver driver = TrackRegistry.createDriver(track.getType(), this, originPos,
                    CameraManager.INSTANCE, OverlayManager.INSTANCE, ti);
            if (driver != null) {
                trackPlayers.add(driver);
            }
        }
        // 隐式轨道：独立片段按 track 类型各自一条（索引接着 timeline 轨道往后排）
        int base = tracks.size();
        for (int k = 0; k < implicitTracks.size(); k++) {
            TimelineTrack implicit = implicitTracks.get(k);
            TrackDriver driver = TrackRegistry.createDriver(implicit.getType(), this, originPos,
                    CameraManager.INSTANCE, OverlayManager.INSTANCE, base + k);
            if (driver != null) {
                trackPlayers.add(driver);
            }
        }
    }

    /** 告知音频轨本轮起播读数（首帧 / 轨道重建）：起点之前的内容视为未播放。 */
    private void notifyAudioScriptStart(double head) {
        for (int i = 0; i < trackPlayers.size(); i++) {
            TrackDriver tp = trackPlayers.get(i);
            if (tp instanceof AudioTrackPlayer) {
                ((AudioTrackPlayer) tp).onScriptStart(head);
            }
        }
    }

    // ========== 生命周期 ==========

    /** 停止并清空当前所有 TrackDriver（start 前与 stop 时共用，防音频实例泄漏）；一次性声音宿主一并清理。 */
    private void cleanupTrackPlayers() {
        for (TrackDriver tp : trackPlayers) {
            try {
                tp.onStop();
            } catch (Exception e) {
                com.immersivecinematics.immersive_cinematics.util.ErrorLog.log("Playback", "TrackDriver 停止异常", e);
            }
        }
        trackPlayers = Collections.emptyList();
        activeCameraClips.clear();
        activeCameraLanes.clear();
        cameraLaneCurves.clear();
        if (oneShotHost != null) {
            oneShotHost.onStop();
            oneShotHost = null;
        }
    }

    /**
     * 释放脚本里带 {@code lut} 的片段在 {@link CubeLutLoader} 的 clip 引用（播放结束 / 换脚本时）。
     * 只摘「哪些 clip 引用了 LUT」的引用表，按路径共享的解析缓存不动——同一 LUT 的其它脚本 / 后续播放
     * 仍复用同一不可变实例；资源重载走 {@link CubeLutLoader#clearCache()}。
     */
    private static void releaseLutClipRefs(CinematicScript script) {
        if (script == null || script.getTimeline() == null) return;
        for (TimelineTrack track : script.getTimeline().getTracks()) {
            for (Clip clip : track.getClips()) {
                if (clip.getLut() != null) {
                    CubeLutLoader.releaseClip(clip.getClipId());
                }
            }
        }
        // 独立片段同样会被隐式轨道驱动采样：它们的 LUT clip 引用一并释放（未登记过时为无操作）
        for (Clip clip : script.getStandaloneClips()) {
            if (clip.getLut() != null) {
                CubeLutLoader.releaseClip(clip.getClipId());
            }
        }
    }

    /**
     * 启动脚本播放（预执行首帧从脚本开头开始——游戏内播放路径）
     *
     * @param script 已解析的脚本对象
     */
    public void start(CinematicScript script) {
        start(script, 0.0);
    }

    /**
     * 启动脚本播放
     *
     * @param script        已解析的脚本对象
     * @param preExecuteAt  预执行首帧的 elapsed（预览 = 播放头时间，避免首帧跳变；游戏内 = 0）
     */
    public void start(CinematicScript script, double preExecuteAt) {
        // 替换 trackPlayers 前先清理旧实例（否则 AudioTrackPlayer 的 OpenAL source 泄漏 → 重复播放 / 无法停止）
        cleanupTrackPlayers();
        playerMovement.onStop();
        // LUT：start 顶掉的旧脚本的 clip 引用一并释放（此时 this.script 仍指向旧脚本）
        releaseLutClipRefs(this.script);

        Minecraft mc = Minecraft.getMinecraft();
        if (mc.player == null) {
            com.immersivecinematics.immersive_cinematics.util.ErrorLog.log("Playback", "无法启动脚本：玩家不存在");
            return;
        }

        this.script = script;
        // 隐式轨道表随脚本刷新（必须早于 buildTrackPlayers：驱动按它的下标取片段）
        this.implicitTracks = buildImplicitTracks(script);
        this.originPos = mc.player.getPositionVector();
        this.playing = true;
        this.stopping = false;
        this.startGameTimeSeconds = clockSeconds();

        ScriptMeta meta = script.getMeta();
        this.currentBehavior = meta.getBehavior();

        // 宏观循环：推导区间 [a, b] 与圈数并缓存（NaN = 不循环）
        this.executions = new ClipExecutionLedger(script);
        this.executions.reset(preExecuteAt);
        computeMacroLoop();

        // block_mob_ai：清空已锁定玩家的生物目标
        if (currentBehavior.blockMobAi() && mc.world != null) {
            EntityPlayer player = mc.player;
            BlockPos pos = player.getPosition();
            AxisAlignedBB range = new AxisAlignedBB(pos).grow(128.0);
            List<EntityMob> mobs = mc.world.getEntitiesWithinAABB(EntityMob.class, range);
            for (EntityMob mob : mobs) {
                // 1.12.2 无 Brain/Memory 系统：同时清除攻击目标与复仇目标，语义对应清空锁定玩家的目标。
                if (mob.getAttackTarget() == player) mob.setAttackTarget(null);
                EntityLivingBase living = mob;
                if (living.getRevengeTarget() == player) living.setRevengeTarget(null);
            }
        }

        // 创建 TrackDriver 实例（replaceScript 复用；传轨道索引支持同类型多轨道）
        buildTrackPlayers(script);

        playerMovement.onScriptStart(script, originPos, mc.player);

        // 预执行第一帧（避免首帧闪烁）— 用调用方期望的 elapsed（编辑器播放 = previewTime，避免 t=0 跳变）
        double elapsedSeconds = preExecuteAt;
        timelineTime = elapsedSeconds;
        // 音频轨先记下本轮起点：起点之前的内容视为未播放，正好落在起点或首个连续帧跨过起点才触发
        // （编辑器从播放头中段开始则保持静音，不会把首帧当成「跳进片段内部」的漏触发）
        notifyAudioScriptStart(elapsedSeconds);
        for (TrackDriver tp : trackPlayers) {
            if (externalClockSource && tp instanceof AudioTrackPlayer) {
                // 编辑器边界：调用方随后总会 seekTo + repositionAudio 接管音频；预执行先起播
                // 会被立即停掉。只跳过这里的音频预执行，游标已由 onScriptStart 记好，首帧仍会
                // 按连续跨越判定起播；正式游戏链（默认时钟）保持原有预执行。
                continue;
            }
            if (tp.isActiveAt(elapsedSeconds)) {
                try {
                    tp.onRenderFrame(elapsedSeconds);
                } catch (Exception e) {
                    com.immersivecinematics.immersive_cinematics.util.ErrorLog.log("Playback", "TrackDriver 首帧执行异常", e);
                }
            }
        }

        LOGGER.info("脚本播放开始: {} (内容末端: {}, TrackDriver数: {})",
                script.getName(),
                script.hasFiniteContentEnd() ? script.contentEnd() + "s" : "无限",
                trackPlayers.size());
    }

    public void stop(CompletionReason reason) {
        if (script != null) {
            LOGGER.info("脚本播放停止: {} (原因: {})", script.getName(), reason);
        }

        // 通知所有 TrackDriver 停止并清空
        cleanupTrackPlayers();
        // LUT：本脚本的 clip 引用释放（按路径共享的解析缓存不动；资源重载走 CubeLutLoader#clearCache）
        releaseLutClipRefs(this.script);
        // 停止 EVENT 玩家控制
        playerMovement.onStop();

        this.playing = false;
        this.stopping = false;
        this.script = null;
        this.implicitTracks = Collections.emptyList();
        this.currentBehavior = null;
        this.executions = new ClipExecutionLedger(null);
        resetMacroLoop();
    }

    /**
     * 编辑器预览轮次完成 / 停止后的终止清理（最小生命周期入口）。
     *
     * <p>接线边界：先把执行账本推进到确切终点（最后连续扫描），再终止本实例的预览音频与
     * EVENT 玩家控制游标。<b>不</b>清理轨道列表 / 相机派生状态，末帧与动态推流继续驻留；
     * <b>不</b>触碰原版全局 {@code SoundEngine}（只逐个停止本实例的音频轨道；#16 的暂停 / 恢复
     * 同样按声音身份走单声道，不用全局入口）。#14 的事件终点扫描在此处的账本推进上补齐；
     * #16 的同轮声道实例暂停 / 续播 / 离开片段由音频轨道在 {@code pauseAudio} /
     * {@code resumeAudio} / {@code repositionAudio} 上扩展，本方法只负责轮次终止时清掉编辑器
     * 实例的声音、等待中的素材准备与游标。下一次 {@code seekTo} / {@code repositionAudio}
     * 会按新起点重新派生。</p>
     *
     * @param exactEnd 协议精确终点（秒）；停止路径传 0
     */
    public void finishPreviewRound(double exactEnd) {
        if (playing && script != null && Double.isFinite(exactEnd) && exactEnd > executions.lastHead()) {
            executions.advance(exactEnd);
        }
        if (Double.isFinite(exactEnd)) {
            timelineTime = exactEnd;
        }
        for (int i = 0; i < trackPlayers.size(); i++) {
            TrackDriver tp = trackPlayers.get(i);
            if (!(tp instanceof AudioTrackPlayer)) continue;
            AudioTrackPlayer atp = (AudioTrackPlayer) tp;
            try {
                atp.onStop();
            } catch (Exception e) {
                com.immersivecinematics.immersive_cinematics.util.ErrorLog.log(
                        "Playback", "编辑器预览音频终止异常", e);
            }
        }
        if (oneShotHost != null) {
            oneShotHost.onStop();
            oneShotHost = null;
        }
        // EVENT 游标终止：清掉受控轴目标，停止帧再扫描不会重启移动
        playerMovement.release();
    }

    /**
     * 静止持帧的单次求值：按给定时间分发可视轨道（相机 / 覆盖层 / 调色等），把新数据
     * 写入目标系统后继续持帧。
     *
     * <p>用于 v2 停止归零后的第 0 帧，以及自然结束后同文档热更新的末帧刷新。刻意<b>不</b>走
     * 音频轨道、一次性声音、EVENT 游标、执行账本与规则动作：轮次终止后不得重启声音或重复
     * 派生 / 清理（见 {@link #finishPreviewRound(double)}）。时间轴读数与轨道分发同一口径。</p>
     *
     * @param evaluationTime 求值时间（脚本绝对秒；半开末帧由调用方取 {@code nextDown(end)}）
     */
    public void renderHoldFrame(double evaluationTime) {
        if (!playing || script == null || !Double.isFinite(evaluationTime)) return;
        timelineTime = evaluationTime;
        for (int i = 0; i < trackPlayers.size(); i++) {
            TrackDriver tp = trackPlayers.get(i);
            if (tp instanceof AudioTrackPlayer) continue;
            try {
                tp.onRenderFrame(evaluationTime);
            } catch (Exception e) {
                com.immersivecinematics.immersive_cinematics.util.ErrorLog.log(
                        "Playback", "持帧单次求值异常", e);
            }
        }
    }

    public boolean isPlaying() {
        return playing;
    }

    /**
     * 脚本是否已播放完成 = {@link #allContentConsumed()}（实际执行路径上已无剩余可执行内容）。
     * 宏观循环：有限 N 圈按 {@link #macroLoopTotalEnd()}，无限圈恒 false。
     * 不检查 hold_at_end——播完后驻留 / 退出由调用方（{@code FrameDriver}）处置。
     */
    public boolean isFinished() {
        if (!playing || script == null) return false;
        if (isMacroLoopActive()) {
            // 无限重复 → 脚本不再自然结束（退出走 skippable / interruptible 路径）
            if (macroLoopCount < 0) return false;
            // 有限次数 → 播完第 N 圈后自然结束
            return getElapsedSeconds() >= macroLoopTotalEnd();
        }
        return allContentConsumed();
    }

    /**
     * 内容播完谓词：读执行账本（全部片段 {@code done} = 无待进入 / 执行中的片段；
     * 无限片段永不 done，故无限内容恒 false）。本方法不读时钟。
     * 挂起中恒 false（内容完成度含「无挂起在跑」）。
     */
    private boolean allContentConsumed() {
        if (isSuspended()) return false;
        if (completionDependency.getAsBoolean()) return false;
        if (script == null || script.getTimeline() == null) return false;
        return executions.allDone();
    }

    /** 当前播放脚本的 ID；无脚本时为 {@code "<none>"}。 */
    public String getScriptId() {
        return script != null ? script.getId() : "<none>";
    }

    /**
     * hold_at_end 的驻留位置（秒）= 有限内容末端退 {@link #HOLD_END_EPSILON}，让最后一帧保持住；
     * 无有限内容末端（永不结束片段 / 空时间轴）→ 当前播放头。
     * 驻留点由实际内容自然完成给出，不由静态片段窗口末端决定。
     */
    public double holdElapsed() {
        if (!executions.hasFiniteContentEnd()) return getElapsedSeconds();
        return Math.max(0.0, executions.contentEnd() - HOLD_END_EPSILON);
    }

    /**
     * 画面 lane 快照：按绘制顺序（轨道层级 → 轨道内 clip 顺序，后画的在上）扁平列出各 CAMERA 轨
     * 本帧全部活跃 clip 的 {@link LaneFrame}；列表最后一个元素 = 顶层相机（写入全局相机状态的那份）。
     * 每份 LaneFrame 带产出片段 / 片段内本地时间 / CAMERA 轨序号（0 起，按出现顺序）/ 片段在轨内下标
     * （0 起）/ 该 lane 的调色参数（恒等 = {@code null}；只承载 RGB，透明度归合成层）。
     * 本方法只读快照，不改变相机行为。
     *
     * @return 无 CAMERA 轨 / 未播放 / 各轨本帧均无画面时为空列表
     */
    public List<LaneFrame> collectCameraLanes() {
        List<LaneFrame> frames = new ArrayList<>();
        int cameraLaneIndex = -1;
        for (TrackDriver tp : trackPlayers) {
            if (tp instanceof CameraTrackPlayer) {
                CameraTrackPlayer ctp = (CameraTrackPlayer) tp;
                cameraLaneIndex++;
                for (CameraLane lane : ctp.getLaneSnapshots()) {
                    // 每条 lane 直接复用求值器产出的采样结果（与六参数同一时刻、同一 SampledClip）；
                    // lane 无 objects 时全部通道回落 schema 缺省，调色参数归一为恒等。
                    SampledClip sample = lane.sample();
                    ColorAdjustParams adjust = ColorAdjustSampler.sampleCameraLaneObjects(lane.clip(), sample,
                            cameraLaneCurves);
                    // 恒等参数归一化为 null —— 渲染侧因此保持 lane FBO 直接进合成的原路径。
                    // dimension：空串 = 玩家当前维度；非空 = 客户端按该维度渲染这条 lane（无服务端传送）
                    frames.add(new LaneFrame(lane, cameraLaneIndex, ctp.indexOfClip(lane.clip()),
                            adjust.isIdentity() ? null : adjust, lane.clip().getDimension()));
                }
            }
        }
        return frames;
    }

    /**
     * 本帧活跃 CAMERA 片段的拼接列表（各 {@link CameraTrackPlayer#frameActiveClips()} 按轨道顺序拼接）：
     * 租约对账口径——片段仍活跃但本帧不产画面（目标不可用 / 单帧空档 / morph 两侧）时保留租约。
     *
     * <p>返回的是复用缓冲，仅本帧有效；调用方可在本帧内追加片段（例如本帧 lane 里出现过的片段）。</p>
     *
     * @return 活跃片段列表（可能为空；不新建集合）
     */
    public List<Clip> collectActiveCameraClips() {
        activeCameraClips.clear();
        for (TrackDriver tp : trackPlayers) {
            if (tp instanceof CameraTrackPlayer) {
                activeCameraClips.addAll(((CameraTrackPlayer) tp).frameActiveClips());
            }
        }
        return activeCameraClips;
    }

    /**
     * 本帧全部活跃 CAMERA 轨的 lane 快照（各 {@link CameraTrackPlayer#getLaneSnapshots()} 按轨道顺序拼接，
     * 不可变视图）。拼接顺序 = 轨道注册顺序、轨道内 = clip 顺序，因此**最后一个是叠放最上层的 lane**；
     * 这是跨轨叠放的渲染顺序口径，不是「主相机」（每条 lane 仍用各自片段的相机）。
     *
     * <p>只读复用缓冲：返回的是只读视图，内容仅本帧有效（下一次调用即刷新），调用方不得持有跨帧使用。</p>
     *
     * @return lane 快照列表（可能为空；不新建集合，不重新求值相机）
     */
    public List<CameraLane> activeCameraLanes() {
        activeCameraLanes.clear();
        for (TrackDriver tp : trackPlayers) {
            if (tp instanceof CameraTrackPlayer) {
                activeCameraLanes.addAll(((CameraTrackPlayer) tp).getLaneSnapshots());
            }
        }
        return activeCameraLanesView;
    }

    public boolean hasActiveCameraTrack(double elapsed) {
        // 宏观循环：渲染门控（相机/FOV/roll/遮挡/玩家模型）必须与实际分发给轨道的时间一致，
        // 否则第二圈起 hasActiveCameraClip() 变 false → 相机不渲染
        double t = localTimeFor(elapsed);
        if (Double.isNaN(t)) return false; // 有限次数已播完：不渲染，等自然结束
        for (TrackDriver tp : trackPlayers) {
            if (tp instanceof CameraTrackPlayer && tp.isActiveAt(t)) {
                return true;
            }
        }
        return false;
    }

    public CinematicScript getScript() {
        return script;
    }

    // ========== 帧回调驱动 ==========

    /**
     * 每渲染帧驱动
     *
     * @param elapsedSeconds 本实例已播放秒（由调用方按本实例时钟换算：挂起时 = 保持位，
     *                       hold_at_end 时 = 钳制到内容末端的读数）——本方法不再自行读时钟
     * @param deltaSeconds  真实渲染帧间隔，用于玩家视角阻尼
     * @param controlPlayer 本实例本帧是否允许接管本地玩家
     */
    public void onRenderFrame(double elapsedSeconds, double deltaSeconds, boolean controlPlayer) {
        playerMovement.release();
        if (!playing || script == null) return;

        double contentEnd = script.hasFiniteContentEnd() ? script.contentEnd() : -1.0;

        if (isMacroLoopActive()) {
            // 宏观循环（repeat）：从 a 到 b 重复执行；对外分发的一律是圈内局部时间。
            // 轨道和 EVENT 玩家控制都使用圈内局部时间。
            double local = localTimeFor(elapsedSeconds);
            if (Double.isNaN(local)) {
                // 有限次数已播完：isFinished() 为 true，由 CameraManager 走自然结束
                return;
            }
            // 圈边界（本帧局部时间 < 上帧）→ 折返重置（其余状态每帧按时间重查，天然自愈）
            boolean folded = !Double.isNaN(lastLocalElapsed) && local < lastLocalElapsed;
            if (folded) {
                for (TrackDriver tp : trackPlayers) {
                    try {
                        tp.onLoopRestart();
                    } catch (Exception e) {
                        com.immersivecinematics.immersive_cinematics.util.ErrorLog.log(
                                "Playback", "TrackDriver onLoopRestart 异常", e);
                    }
                }
            }
            // 正常帧先推进；圈边界折返（或首帧播放头回退）按新位置重导，片段的新执行获得新身份
            if (folded || local < executions.lastHead()) {
                executions.reset(local);
            } else {
                executions.advance(local);
            }
            lastLocalElapsed = local;
            elapsedSeconds = local;
        } else {
            // 执行账本：按本帧播放头推进执行事实（进入 / 次数耗尽 / done；判定读事实；零分配）
            // 只在播放头前进时推进：hold 钳制 / 同帧重复驱动会让读数不前进甚至回退，
            // 账本停在已记录的最远事实位置（不回退、不抛异常）。
            if (elapsedSeconds > executions.lastHead()) {
                executions.advance(elapsedSeconds);
            }
            if (allContentConsumed()) {
                // 内容播完：hold_at_end 驻留在内容末端最后一帧，否则本帧不分发
                // （isFinished() 为 true，由调用方走自然结束 / 驻留）
                if (script.getMeta().isHoldAtEnd()) {
                    elapsedSeconds = holdElapsed();
                    controlPlayer = false;
                } else {
                    return;
                }
            } else if (contentEnd > 0.0 && elapsedSeconds >= contentEnd) {
                // 内容末端由片段窗口派生，不是结束判据：执行账本比它长 → 限频提示作者核对
                if (executions.hasFiniteContentEnd()) {
                    warnDurationOverrun(elapsedSeconds, contentEnd, executions.contentEnd());
                }
            }
        }

        // 调度所有 TrackDriver（onRenderFrame 内部自行判断是否有活跃 clip，无需 isActiveAt() 预检查）
        timelineTime = elapsedSeconds;
        for (TrackDriver tp : trackPlayers) {
            try {
                tp.onRenderFrame(elapsedSeconds);
            } catch (Exception e) {
                com.immersivecinematics.immersive_cinematics.util.ErrorLog.log("Playback", "TrackDriver 执行异常", e);
            }
        }
        // 一次性声音（规则动作 play_sound）的帧内回收：已播完的从容器移除
        if (oneShotHost != null) {
            oneShotHost.pruneOneShots();
        }

        if (controlPlayer) playerMovement.onRenderFrame(this, elapsedSeconds, deltaSeconds);
    }

    /**
     * 挂起本实例（执行状态暂停：保持当前内容位置，后续关键帧不推进）。幂等。
     * 挂起期间真实时钟照走，但 {@link #getElapsedSeconds()} 恒为挂起瞬间的位置。
     */
    public void beginSuspend() {
        if (isSuspended()) return;
        heldElapsed = getElapsedSeconds();
        playerMovement.release();
    }

    /**
     * 解除挂起：从保持的内容位置续播（起始读数按它重定，挂起时长不计入播放时间）。
     * 幂等——未挂起时无操作。
     */
    public void endSuspend() {
        if (!isSuspended()) return;
        startGameTimeSeconds = clockSeconds() - heldElapsed;
        heldElapsed = Double.NaN;
    }

    /** 本实例是否处于挂起（内容位置保持中）状态。 */
    public boolean isSuspended() {
        return !Double.isNaN(heldElapsed);
    }

    /**
     * 定位到期望的已播放时间（秒）：起始读数按 {@link #alignTime} 换算，各轨按时间推进的派生状态一并归位
     * （{@link #onSeek()}）——两半必须成对，只改读数不归位会让运动模型从错误的时间差重新推进。
     */
    public void seekTo(double desiredElapsedSeconds) {
        alignTime(desiredElapsedSeconds, clockSeconds());
        onSeek();
    }

    /**
     * 对齐内部时钟，使脚本已播放时间等于期望值（编辑器重载脚本 / 定位编辑器播放头 / {@code goto_clip} 跳转）。
     *
     * 起始读数 = 基准读数 − 期望时间：与 {@link #getElapsedSeconds()} 同一公式（两处必须同步）。
     * 挂起中定位改写保持的内容位置（恢复仍从该位置续）；定位即路径变更，执行事实按新位置重导。
     */
    public void alignTime(double desiredElapsedSeconds, double currentGameTimeSeconds) {
        this.startGameTimeSeconds = currentGameTimeSeconds - desiredElapsedSeconds;
        if (isSuspended()) heldElapsed = desiredElapsedSeconds;
        executions.reset(desiredElapsedSeconds);
        playerMovement.release();
    }

    /**
     * 编辑器 seek：本实例各轨道按时间推进的派生状态归位（相机运动模型实例经 {@link TrackDriver#onSeek()}），
     * 使之后从 seek 点重新推进；时钟基准由 {@link #alignTime} 单独调整。
     */
    public void onSeek() {
        for (TrackDriver tp : trackPlayers) {
            try {
                tp.onSeek();
            } catch (Exception e) {
                com.immersivecinematics.immersive_cinematics.util.ErrorLog.log("Playback", "TrackDriver onSeek 异常", e);
            }
        }
    }

    /**
     * 播一条一次性声音（规则动作 {@code play_sound}；本实例作用域）。宿主懒建：无 AUDIO 轨道的脚本也能发声。
     *
     * @param sound    音效事件（已解析）
     * @param category 声音分类
     * @param volume   音量（1 = 原值）
     * @param pitch    音调（1 = 原值）
     */
    public void playOneShot(SoundEvent sound, SoundCategory category, float volume, float pitch) {
        if (oneShotHost == null) {
            oneShotHost = new AudioTrackPlayer(this, Vec3d.ZERO, -1);
        }
        oneShotHost.playOneShot(sound, category, volume, pitch);
    }

    /** 停本实例的一次性声音（规则挂起 / 停播；无宿主 = 无操作）。 */
    public void stopOneShotSounds() {
        if (oneShotHost != null) {
            oneShotHost.stopOneShots();
        }
    }

    /**
     * 暂停本实例的音频轨道（游戏暂停 / 规则挂起时调用）。
     *
     * <p>#16：只按声音身份暂停本轨道自己的剪辑声道与一次性声音，不调用全局
     * {@code SoundManager#pause}——环境音、其它播放实例与其它声道不受影响；等待中的素材准备
     * 继续留存，恢复后由下一帧在渲染线程消费。</p>
     */
    public void pauseAudio() {
        for (TrackDriver tp : trackPlayers) {
            if (tp instanceof AudioTrackPlayer) {
                ((AudioTrackPlayer) tp).pauseAll();
            }
        }
        if (oneShotHost != null) {
            oneShotHost.pauseAll();
        }
    }

    /**
     * 恢复本实例的音频轨道（游戏恢复时调用）：同一声道原地继续，不重播，也不触发全局恢复。
     */
    public void resumeAudio() {
        for (TrackDriver tp : trackPlayers) {
            if (tp instanceof AudioTrackPlayer) {
                ((AudioTrackPlayer) tp).resumeAll();
            }
        }
        if (oneShotHost != null) {
            oneShotHost.resumeAll();
        }
    }

    /** 把音频轨道重定位到新的全局时间（编辑器拖动播放头时由 {@code CameraManager} 调用）。 */
    public void repositionAudio(double globalTime) {
        for (TrackDriver tp : trackPlayers) {
            if (tp instanceof AudioTrackPlayer) {
                ((AudioTrackPlayer) tp).repositionAudio(globalTime);
            }
        }
    }

    // ========== 内部方法 ==========

    /**
     * 开关宏观循环。编辑器播放实例必须关闭——编辑器播放按真实时间线播放：
     * 循环是运行时播放控制，编辑器时间轴既不展开也不折叠。
     */
    public void setMacroLoopAllowed(boolean allowed) {
        if (this.macroLoopAllowed == allowed) return;
        this.macroLoopAllowed = allowed;
        computeMacroLoop();
    }

    /** 清空宏观循环参数（不循环） */
    private void resetMacroLoop() {
        macroLoopStart = 0.0;
        macroLoopEnd = Double.NaN;
        macroLoopSpan = 0.0;
        macroLoopCount = -1;
        lastLocalElapsed = Double.NaN;
    }

    /** 宏观循环是否生效（区间 [a, b] 已推导出来） */
    private boolean isMacroLoopActive() {
        return !Double.isNaN(macroLoopEnd);
    }

    /**
     * 宏观循环圈内起点（脚本绝对秒；未启用宏观循环时为 0）。
     * 供按执行窗口起播的轨道（音频）在圈折返时判断片段起点是否落在
     * {@code [圈起点, 本帧头]} 的实际连续段内；不参与时间推算，环状分发仍以
     * {@link #onRenderFrame} 为准。
     */
    public double loopStartSeconds() {
        return isMacroLoopActive() ? macroLoopStart : 0.0;
    }

    /** 有限次数宏观循环的总播放时长（秒）：a + N × (b − a)；仅在 macroLoopCount &gt; 0 时有意义 */
    private double macroLoopTotalEnd() {
        return macroLoopStart + macroLoopSpan * macroLoopCount;
    }

    /**
     * 推导宏观循环参数（区间 [a, b] 与圈数）；不满足条件 → 不循环（macroLoopEnd = NaN）。
     * 条件：{@code meta.macro_loop=true} + 宏观循环被允许（编辑器播放实例关闭）+ 区间非空。
     * a = {@code timeline.loop_start}（缺省 0，负值按 0）；b 优先取 {@code timeline.loop_end}
     * （作者声明的子区间），缺省取宏观末端——此时存在永不结束片段 → 末端不存在 → 不循环。
     * 脚本开始时调用一次并缓存。
     */
    private void computeMacroLoop() {
        resetMacroLoop();
        if (script == null || script.getMeta() == null || !macroLoopAllowed) return;
        if (!script.getMeta().isMacroLoop()) return;
        Timeline timeline = script.getTimeline();
        if (timeline == null) return;

        double a = Math.max(0.0, timeline.getLoopStart());
        double b;
        if (timeline.getLoopEnd() > a) {
            b = timeline.getLoopEnd(); // 作者声明的子区间末端
        } else {
            Double macroEnd = computeMacroEnd();
            if (macroEnd == null) return; // 末端不存在（存在永不结束片段）→ 不循环
            b = macroEnd;
        }
        if (!(b > a)) return; // 空区间 → 不循环（避免对 0 取模）

        macroLoopStart = a;
        macroLoopEnd = b;
        macroLoopSpan = b - a;
        int count = script.getMeta().getMacroLoopCount();
        macroLoopCount = count > 0 ? count : -1;
    }

    /**
     * 圈内局部时间（repeat 语义）：t &lt; a 直通；t ≥ a → a + (t − a) mod (b − a)。
     * 圈边界（本帧局部时间 &lt; 上帧）即折返重置点。
     */
    private double toLocalTime(double elapsed) {
        if (elapsed < macroLoopStart) return elapsed;
        double rel = elapsed - macroLoopStart;
        return macroLoopStart + (rel % macroLoopSpan);
    }

    /**
     * 分发给轨道的圈内局部时间；有限次数已播完 → NaN（不渲染，脚本已结束）。
     * {@code hold_at_end} 时停在区间末端最后一帧。未开启循环 → 原值返回。
     */
    private double localTimeFor(double elapsed) {
        if (!isMacroLoopActive()) return elapsed;
        if (macroLoopCount > 0 && elapsed >= macroLoopTotalEnd()) {
            return script != null && script.getMeta().isHoldAtEnd()
                    ? Math.max(macroLoopStart, macroLoopEnd - HOLD_END_EPSILON)
                    : Double.NaN;
        }
        return toLocalTime(elapsed);
    }

    /**
     * 宏观末端（秒）= 执行账本的 {@link ClipExecutionLedger#contentEnd()}；不存在
     * （存在无限执行 / 空时间轴 / 零长度）→ 返回 null（不循环）。
     */
    private Double computeMacroEnd() {
        if (!executions.hasFiniteContentEnd()) return null;
        double end = executions.contentEnd();
        return end <= 0.0 ? null : end; // 空时间轴 / 零长度：不循环，避免对 0 取模
    }

    /**
     * 内容末端一致性提示：执行账本比片段窗口派生的有限末端更长 → 限频（{@link #OVERRUN_WARN_INTERVAL_MS}）
     * 提示作者核对编排（内容比静态窗口长是合法用法：按内容继续播完，本值只作记录 / 真同步）。
     * 只在异常路径调用（拼串 / 装箱不进每帧零分配契约）。
     */
    private void warnDurationOverrun(double elapsed, double contentEnd, double end) {
        String endText = end + "s";
        com.immersivecinematics.immersive_cinematics.util.ErrorLog.logRateLimited(
                "Playback", "duration-overrun:" + getScriptId(), OVERRUN_WARN_INTERVAL_MS,
                String.format("脚本 '%s' 内容未播完而派生内容末端(%ss) 已过（elapsed %ss，执行账本内容终点 %s）："
                                + "按内容继续播完（末端由片段窗口派生，不决定结束时刻）",
                        getScriptId(), contentEnd, elapsed, endText));
    }

    /** 本帧分发给轨道的时间轴读数（秒，double 精度；宏观循环 = 圈内局部时间）。 */
    public double timelineTime() {
        return timelineTime;
    }

    /**
     * 内容相对位置 = (片段起始秒, 片段内偏移秒)：{@link #timelineTime()} 所在片段 + 片段内偏移秒。
     * 片段 = 扁平序（轨道序 → 轨道内片段序）上第一个覆盖该读数的片段——全轨道共用一条时间轴，
     * 故任一覆盖片段都确定同一位置；无片段覆盖（片段间隙 / 空时间轴）= 起始秒 {@link Float#NaN}、偏移 = 读数本身。
     *
     * <p>缓冲保持 {@code float[]}：这是编辑器 UI 读用的兼容容器（调用方按 float 装配属性面板），
     * 故在此处显式窄化——时间链本身全程 double，窄化只发生在缓冲写入这一步。</p>
     *
     * @param out 调用方复用缓冲（长度 ≥ 2）：{@code out[0]} = 片段起始秒，{@code out[1]} = 片段内偏移秒；零分配
     */
    public void contentPosition(float[] out) {
        double head = timelineTime;
        if (script != null && script.getTimeline() != null) {
            for (TimelineTrack track : script.getTimeline().getTracks()) {
                for (Clip clip : track.getClips()) {
                    if (!executions.isActive(clip, head)) continue;
                    out[0] = (float) executions.windowStart(clip);
                    out[1] = (float) executions.localTime(clip, head);
                    return;
                }
            }
        }
        out[0] = Float.NaN;
        out[1] = (float) head;
    }

    // ========== 执行账本 / ClipTimeSource ==========

    /** 本实例的执行账本（只读访问器：轨道 / 探针查执行事实）。 */
    public ClipExecutionLedger executions() {
        return executions;
    }

    /**
     * 接线自然完成依赖（规则运行态的待执行动作）：返回 {@code true} = 仍有已承诺、尚未提交的动作。
     * 只影响 {@link #isFinished()} 的「已完成」结论，不影响播放头推进（等待未来片段不互锁）。
     *
     * @param dependency 依赖谓词；{@code null} = 无依赖
     */
    public void setCompletionDependency(java.util.function.BooleanSupplier dependency) {
        this.completionDependency = dependency != null ? dependency : () -> false;
    }

    @Override
    public boolean isClipActive(Clip clip, double head) {
        return executions.isActive(clip, head);
    }

    @Override
    public double executionLocalTime(Clip clip, double head) {
        return executions.localTime(clip, head);
    }

    @Override
    public double finiteWindowEnd(Clip clip) {
        return executions.windowEnd(clip);
    }

    @Override
    public double windowStart(Clip clip) {
        return executions.windowStart(clip);
    }

    /**
     * 本实例已播放时间（秒）= 时钟读数 − 起始读数；挂起中 = 保持的内容位置（{@link #heldElapsed}）。
     *
     * 挂起期间本值恒定、恢复后从该值继续（起始读数在 {@link #endSuspend()} 按它重定）。
     * 时钟源随实例走（{@link #setClockSource}）：游戏实例 = 全局虚拟时钟；编辑器播放实例 = 编辑器播放头。
     */
    public double getElapsedSeconds() {
        if (isSuspended()) return heldElapsed;
        return clockSeconds() - startGameTimeSeconds;
    }

    /**
     * 设置本实例的时钟源（秒）；{@code null} = 保持当前（默认游戏共享虚拟时钟）。
     * 须在 {@link #start(CinematicScript, double)} 之前设置（起始读数在 start 时取）。
     * 编辑器播放实例注入编辑器播放头；显式注入同时标记编辑器预执行边界——音频轨道的首帧
     * 起播交给调用方随后的 seekTo / repositionAudio，避免预执行先起播再被立即停掉。
     */
    public void setClockSource(Clock source) {
        if (source != null) {
            this.clockSource = source;
            this.externalClockSource = true;
        }
    }

    /** 本实例当前时钟读数（秒）。 */
    private double clockSeconds() {
        return clockSource.seconds();
    }
}
