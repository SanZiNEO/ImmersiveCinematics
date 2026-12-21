package com.immersivecinematics.immersive_cinematics.script;

import com.immersivecinematics.immersive_cinematics.api.CameraState;
import com.immersivecinematics.immersive_cinematics.camera.CameraManager;
import com.immersivecinematics.immersive_cinematics.camera.PlaybackInstance;
import com.immersivecinematics.immersive_cinematics.camera.source.CameraFrameEvaluator;
import com.immersivecinematics.immersive_cinematics.camera.source.EntityTargetResolver;
import com.immersivecinematics.immersive_cinematics.camera.source.LaneSnapshotCollector;
import com.immersivecinematics.immersive_cinematics.camera.source.WorldPointLocator;
import com.immersivecinematics.immersive_cinematics.camera.transition.TransitionBlend;
import com.immersivecinematics.immersive_cinematics.camera.transition.TransitionFrame;
import com.immersivecinematics.immersive_cinematics.camera.transition.TransitionSpec;
import com.immersivecinematics.immersive_cinematics.script.path.PathBindingSource;
import com.immersivecinematics.immersive_cinematics.script.path.PathCollectionSource;
import com.immersivecinematics.immersive_cinematics.script.track.TrackDriver;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * CAMERA 轨道播放器：逐帧编排数据源 / 时间推进 / 片段选取 / 写入分发 / 生命周期。
 * 写入契约：本轨顶层六参数经 {@link CameraManager#setScriptState} 进全局写入缓冲
 * （导演 Base 层的当前值来源）；重叠窗口里层级在下的 clip 只产 lane 快照、不写全局。
 * 求值与过渡合成归 {@link CameraFrameEvaluator}，lane 捕获归 {@link LaneSnapshotCollector}；
 * 仅客户端主线程逐渲染帧调用，帧内路径不新建集合。
 */
public class CameraTrackPlayer implements TrackDriver {

    private final ScriptPlayer scriptPlayer;
    private final int trackIndex;
    private final CameraManager cameraManager;

    /** 目标解析与锁定：selector → 实体 + 按 {@code role + selector} 维护的锁与切换平滑状态 */
    private final EntityTargetResolver entityResolver = new EntityTargetResolver();
    /** 关键帧求值（六参数 / 插值 / 过渡合成） */
    private final CameraFrameEvaluator evaluator;
    /** 本轨本帧的 lane 快照捕获与持有 */
    private final LaneSnapshotCollector laneCollector;

    /** 本轨正在驱动的过渡对（相邻片段下标 i / i + 1）；-1 = 无——打断续接的尾巴据此在窗口外继续驱动。 */
    private int transitionPair = -1;

    /** 上一次接入路径绑定的脚本（脚本替换时重建来源；不每帧新建）。 */
    private CinematicScript lastPathScript;

    /**
     * 本帧活跃的 CAMERA 片段（按轨道顺序；morph / 过渡窗口 = prev + next）。
     * 每帧开头清空，供租约对账保留「片段仍活跃但本帧不产画面」的租约。
     */
    private final List<Clip> frameActiveClips = new ArrayList<>(2);

    private List<CameraLane> handoffLanes;
    private List<CameraLane> handoffLanesView;
    private int handoffLaneIndex;

    public CameraTrackPlayer(ScriptPlayer scriptPlayer, Vec3d originPos, CameraManager cameraManager, int trackIndex) {
        this.scriptPlayer = scriptPlayer;
        this.trackIndex = trackIndex;
        this.cameraManager = cameraManager;
        WorldPointLocator pointLocator = new WorldPointLocator();
        this.evaluator = new CameraFrameEvaluator(entityResolver, pointLocator, originPos, scriptPlayer);
        this.laneCollector = new LaneSnapshotCollector(entityResolver, evaluator, scriptPlayer);
        if (scriptPlayer.owner() instanceof PlaybackInstance) {
            ((PlaybackInstance) scriptPlayer.owner()).bindHandoffTrack(trackIndex, this);
        }
    }

    /** 动态数据源：replaceScript 后自动用新数据，无需重建轨道 */
    private List<Clip> clips() {
        return scriptPlayer.clipsForTrack(trackIndex);
    }

    /**
     * 本轨本帧的画面 lane 快照列表（按轨道内 clip 顺序，最后一个是轨道内叠放最上层的相机；
     * 这不是跨 lane 的「主相机」——每条 lane 仍用各自片段的相机）。
     *
     * @return 空列表 = 本轨本帧不产出画面（片段间隙 / 目标不可用 / 编辑器直控）
     */
    public List<CameraLane> getLaneSnapshots() {
        return handoffLanesView != null ? handoffLanesView : laneCollector.getLaneSnapshots();
    }

    /**
     * 本帧活跃的 CAMERA 片段（按轨道顺序；morph / 过渡窗口 = prev + next）。只读，供租约对账使用。
     *
     * @return 本轨本帧活跃片段；空列表 = 本轨无活跃片段
     */
    public List<Clip> frameActiveClips() {
        return frameActiveClips;
    }

    /**
     * 片段在本轨 {@code clips()} 里的下标。
     * {@link Clip} 未重写 {@code equals}，这里按对象身份比较（与租约身份同一口径）；找不到 = {@code -1}。
     */
    public int indexOfClip(Clip clip) {
        return clips().indexOf(clip);
    }

    @Override
    public boolean isActiveAt(double globalTime) {
        return evaluator.isActiveAt(clips(), globalTime);
    }

    @Override
    public void onRenderFrame(double globalTime) {
        if (handoffLanes != null) clearHandoffFrame();
        // 脚本替换（含首次接入）→ 重建路径绑定来源；同一脚本不重复新建
        syncPathBindings();
        // 本帧无写入 → lane 快照为空；有写入时由顶层路径与逐 clip 捕获填值
        laneCollector.clear();
        frameActiveClips.clear();
        List<Clip> clips = clips();
        if (clips.isEmpty()) return;

        // 编辑器拖拽直控期间，相机由编辑器直驱（setCameraDirect），跳过轨道写入
        if (cameraManager.isPreviewDirectControl()) return;

        // 过渡层驱动：窗口内 → 最新的一对（后开始者 = 打断者接管）；窗口外若层仍在过渡（打断后时长重算）→ 继续同一对
        int pair = transitionPairAt(clips, globalTime);
        if (pair < 0 && transitionPair >= 0 && transitionPair + 1 < clips.size() && evaluator.isTransitionActive()) {
            pair = transitionPair;
        }
        if (pair >= 0) {
            Clip prev = clips.get(pair);
            Clip next = clips.get(pair + 1);
            // 租约对账口径：过渡两侧都算活跃（即使本帧不产画面，也不释放它们的租约）
            frameActiveClips.add(prev);
            frameActiveClips.add(next);
            // 进入的片段目标不可用 → 整个转场按空处理
            if (!evaluator.isClipUsable(next)) {
                evaluator.warnClipUnusableOnce();
                return;
            }
            // 两 clip 混合成一份相机状态 → 本轨本帧只产出一份 lane；合成参数取进入的片段（转场结束后留在屏上的是它）
            CameraState morphState = evaluator.renderMorph(prev, next, globalTime);
            if (morphState != null) {
                // 转场两侧任一声明 suppress = 本帧跳过 Modifier 链（两侧都活跃）
                writeGlobal(morphState, prev.getSuppressModifiers() || next.getSuppressModifiers());
                // 新格式 morph 的采样结果 / 合成参数取自 next 侧本帧求值
                laneCollector.add(new CameraLane(morphState, next,
                        evaluator.morphSample(), evaluator.morphComposite()));
                transitionPair = pair;
                return;
            }
        }
        transitionPair = -1;

        // 顶层活跃片段（轨道顺序最后者；后面的 clip 覆盖前面）驱动相机
        List<Clip> active = evaluator.findActiveClips(clips, globalTime);
        if (active.isEmpty()) return;
        // 可用性检查之前登记：目标暂时不可用的片段仍算活跃，租约保持到片段真正结束
        frameActiveClips.addAll(active);
        Clip topClip = active.get(active.size() - 1);
        // 目标不可用（结构/实体找不到）= 该片段按空处理（不写相机 → 玩家视角，与片段间隙同语义）
        if (!evaluator.isClipUsable(topClip)) {
            evaluator.warnClipUnusableOnce();
            return;
        }

        // 顶层 clip：正常求值（写覆盖链输出的脚本导演值，与合成顺序末位 lane 同源同值；
        // 全局状态供听者 / 预览等消费方使用，不是「主相机」——各 lane 仍用各自片段的快照）
        CameraLane topLane = evaluator.renderSingle(globalTime, topClip,
                scriptPlayer.executionLocalTime(topClip, globalTime),
                false, CameraFrameEvaluator.TOP_LANE);
        if (topLane != null) writeGlobal(topLane.state(), topClip.getSuppressModifiers());
        // 重叠窗口内层级在下的活跃 clip：先捕获（列表顺序 = 绘制顺序，后面的在上）
        laneCollector.captureLowerLanes(globalTime, active, topClip);
        if (topLane != null) laneCollector.add(topLane);
    }

    /** 复用普通 clip 求值：局部时间 0 / duration 会采样 value 或钳制到首 / 末关键帧。 */
    public CameraLane sampleHandoffFrame(Clip clip, double globalTime, double localTime) {
        syncPathBindings();
        // t=0 的预执行可能已经产出所需的单片段快照。
        if (transitionPair < 0) {
            List<CameraLane> lanes = laneCollector.getLaneSnapshots();
            for (int i = 0; i < lanes.size(); i++) {
                CameraLane lane = lanes.get(i);
                if (lane.clip() == clip && lane.sample().executionLocalTime == localTime) return lane;
            }
        }
        if (!evaluator.isClipUsable(clip)) return null;
        return evaluator.renderSingle(globalTime, clip, localTime, true, CameraFrameEvaluator.TOP_LANE);
    }

    /** 保持同轨其他片段的 lane 和叠放位置；只替换交接目标所属的 lane。 */
    public void beginHandoffFrame(CameraLane endpoint) {
        List<CameraLane> lanes = laneCollector.getLaneSnapshots();
        List<CameraLane> frozen = new ArrayList<>(lanes.size() + 1);
        handoffLaneIndex = -1;
        for (int i = 0; i < lanes.size(); i++) {
            CameraLane lane = lanes.get(i);
            if (lane.clip() == endpoint.clip()) handoffLaneIndex = i;
            frozen.add(lane);
        }
        if (handoffLaneIndex < 0) {
            handoffLaneIndex = frozen.size();
            frozen.add(endpoint);
        } else {
            frozen.set(handoffLaneIndex, endpoint);
        }
        handoffLanes = frozen;
        handoffLanesView = Collections.unmodifiableList(frozen);
        if (!frameActiveClips.contains(endpoint.clip())) frameActiveClips.add(endpoint.clip());
    }

    private void clearHandoffFrame() {
        handoffLanes = null;
        handoffLanesView = null;
    }

    /** 已发布的交接帧；不重新拼接其他轨道的 lane。 */
    public CameraLane handoffFrame() {
        return handoffLanes.get(handoffLaneIndex);
    }

    /** 在该片段原有的 lane / 租约上发布交接帧，不触发 clip 间的 morph。 */
    public void renderHandoffFrame(CameraLane endpoint, TransitionFrame external, boolean entering, double progress) {
        double externalWeight = entering ? 1.0 - progress : progress;
        CameraLane lane = endpoint;
        if (externalWeight > 0.0) {
            CameraState script = endpoint.state();
            Vec3d pos = script.position();
            boolean atExternal = externalWeight >= 1.0;
            Vec3d blended = atExternal ? new Vec3d(external.px, external.py, external.pz) : new Vec3d(
                    TransitionBlend.axis(pos.x, external.px, externalWeight),
                    TransitionBlend.axis(pos.y, external.py, externalWeight),
                    TransitionBlend.axis(pos.z, external.pz, externalWeight));
            float yaw = atExternal ? external.yaw : entering
                    ? TransitionBlend.angle(external.yaw, script.yaw(), progress)
                    : TransitionBlend.angle(script.yaw(), external.yaw, progress);
            float pitch = atExternal ? external.pitch : entering
                    ? TransitionBlend.angle(external.pitch, script.pitch(), progress)
                    : TransitionBlend.angle(script.pitch(), external.pitch, progress);
            CameraState state = new CameraState(blended, yaw, pitch, script.roll(), script.fov(), script.zoom());
            lane = new CameraLane(state, endpoint.clip(), endpoint.sample(), endpoint.composite());
        }
        handoffLanes.set(handoffLaneIndex, lane);
    }

    /**
     * 脚本替换时重建脚本级路径绑定来源：脚本为 {@code null} 或路径集合为空 → {@link PathBindingSource#NONE}
     * （行为与无路径集合的旧脚本一致）；同一脚本对象不重复新建来源（每帧只做一次身份比较）。
     */
    private void syncPathBindings() {
        CinematicScript script = scriptPlayer.getScript();
        if (script == lastPathScript) return;
        lastPathScript = script;
        if (script == null || script.getPathCollection().isEmpty()) {
            evaluator.setPathBindingSource(PathBindingSource.NONE);
        } else {
            evaluator.setPathBindingSource(new PathCollectionSource(script.getPathCollection()));
        }
    }

    /** 顶层写入：本轨本帧的六参数写入覆盖链输出（写入缓冲 + 链上的当前值 + 该片段的 Modifier 抑制标志）。 */
    private void writeGlobal(CameraState state, boolean suppressModifiers) {
        cameraManager.setScriptState(state, suppressModifiers);
    }

    /**
     * 本帧过渡窗口覆盖的最新一对相邻 morph 片段下标（无 = -1）。
     *
     * 窗口判据 = {@link TransitionSpec#covers}（与活跃判定 / Modifier 活跃窗延长同一口径）；倒序扫描 =
     * 后开始的过渡优先（进行中的旧过渡被新过渡打断：blend 以当前混合中间态为新 A 侧续接，
     * snap 立即切到新目标）。
     */
    private int transitionPairAt(List<Clip> clips, double globalTime) {
        for (int i = clips.size() - 2; i >= 0; i--) {
            Clip prev = clips.get(i);
            if (!prev.isMorph() || prev.isEffectivelyInfinite()) {
                continue;
            }
            TransitionSpec spec = prev.getTransitionSpec();
            if (spec != null && spec.covers(globalTime, scriptPlayer.finiteWindowEnd(prev))) {
                return i;
            }
        }
        return -1;
    }

    @Override
    public void onStop() {
        clearHandoffFrame();
        laneCollector.clear();
        frameActiveClips.clear();
        entityResolver.clear();
        evaluator.resetTransitionState();
        evaluator.resetPaths();
        transitionPair = -1;
    }

    /** 编辑器 seek：本轨运动模型实例归位（下一次求值以当帧输入为初值，dt = 0）；过渡作废。 */
    @Override
    public void onSeek() {
        evaluator.resetMotionState();
        evaluator.resetFreezes();
        evaluator.resetTransitionState();
        transitionPair = -1;
    }

    /** 数据替换后复位派生状态：lane 快照 / 目标锁 / 过渡 / 路径绑定（都按脚本数据重建）。 */
    @Override
    public void onScriptReplaced() {
        clearHandoffFrame();
        laneCollector.clear();
        frameActiveClips.clear();
        entityResolver.clear();
        evaluator.resetTransitionState();
        evaluator.onScriptReplaced();
        transitionPair = -1;
    }

    /** 宏观循环折返：过渡归位（结算记录 / 打断留底按新一圈重新开始）。 */
    @Override
    public void onLoopRestart() {
        evaluator.resetTransitionState();
        transitionPair = -1;
    }
}
