package com.immersivecinematics.immersive_cinematics.camera;

import com.immersivecinematics.immersive_cinematics.control.ExitReason;
import com.immersivecinematics.immersive_cinematics.overlay.OverlayManager;
import com.immersivecinematics.immersive_cinematics.script.ScriptPlayer;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import com.immersivecinematics.immersive_cinematics.util.FatalErrors;
import com.immersivecinematics.immersive_cinematics.util.GameClock;
import com.immersivecinematics.immersive_cinematics.util.PreviewClock;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;

/**
 * 帧驱动：每渲染帧推进双时钟并逐个驱动活跃实例，帧末重建统一快照。
 *
 * 顺序固定：直控层活跃窗口收口 → 时钟推进 → 逐实例驱动（按启动顺序，后驱动者后写入共享相机状态）
 * → 帧缓存写入 → 快照重建。某实例结束只退它自己，最后一个实例退出才全局复位。
 * 逐实例驱动：轨道分发之后回收本实例的规则动作工件（{@code PlaybackInstance.artifactLedger}）并跑脚本级
 * 规则运行态，挂起状态变化
 * 那一帧发暂停握手（服务端冻结 / 解冻 EVENT 时间线）；音频同步每帧幂等（音轨实例走全局 SoundEngine
 * 暂停链路，规则一次性声音走 per-instance 停声）。v2 自然结束的末帧与停止后的第 0 帧是静止持帧：
 * 只保留画面与推流，不再逐帧驱动轨道 / 规则 / 音频（声音已在终止时清掉，不得重启）。退场渐出按实例的层判定
 * （{@code OverlayManager.isAnimating(instance)}）：A 实例的渐出不牵连 B 实例的退场时机。
 * 调用点：{@code GameRendererMixin}（{@code GameRenderer.render} 的 HEAD，世界渲染之前），有活跃实例的帧各一次；
 * 必须早于 {@code ScriptLaneDriver.tick}（后者读本方法填好的 lane 快照）。
 * 线程契约：仅客户端主线程；帧内遍历用副本防并发修改；帧内路径不新建集合以外对象——例外为诊断日志的
 * 拼串 / 装箱（自然结束帧的 {@code NATURAL_END} 日志无条件拼串；{@code pauseSync} 调试日志仅在 debug 开启时装箱）。
 * 覆盖层按真实渲染帧间隔推进（上限 0.25s，首帧 0）：淡入淡出速度与帧率无关。
 */
final class FrameDriver {

    /** 日志通道名固定为 {@code CameraManager}（日志格式契约）。 */
    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/CameraManager");

    private final PlaybackRegistry registry;
    private final PreviewChannel previewChannel;
    private final GameClock gameClock;
    private final PreviewClock previewClock;
    private final PlaybackLedger ledger;
    private final PlaybackLifecycle lifecycle;
    private final DirectControlBase directControlBase;

    /** 统一快照刷新钩子（值 = 覆盖链输出，无活跃实例时为 {@code null}）。 */
    private final Runnable refreshSnapshot;

    /** 暂停握手的内容位置复用缓冲（{@code [0] = 片段起始秒, [1] = 片段内偏移秒}；帧内零分配）。 */
    private final float[] pausePosition = new float[2];

    /** 上一渲染帧的纳秒读数（{@code 0} = 尚未取过 → 本帧覆盖层间隔按 0 处理）。 */
    private long lastFrameNanos;

    FrameDriver(PlaybackRegistry registry, PreviewChannel previewChannel, GameClock gameClock,
                PreviewClock previewClock, PlaybackLedger ledger, PlaybackLifecycle lifecycle,
                DirectControlBase directControlBase, Runnable refreshSnapshot) {
        this.registry = registry;
        this.previewChannel = previewChannel;
        this.gameClock = gameClock;
        this.previewClock = previewClock;
        this.ledger = ledger;
        this.lifecycle = lifecycle;
        this.directControlBase = directControlBase;
        this.refreshSnapshot = refreshSnapshot;
    }

    /** 每渲染帧驱动一次（见类 javadoc 的顺序）。 */
    void frame() {
        // 本帧唯一的时间读数：两个时钟推进与覆盖层间隔共用，避免同帧取两次纳秒造成时钟彼此错位。
        long now = System.nanoTime();

        // 直控层活跃窗口收口：一次五参数直写只在其穿透刷新那一瞬被选中，帧末求值前已清零。
        // 已知限制：直控层与脚本导演层同源同值（同一写入缓冲），压制语义要等各层各持状态快照后才生效。
        directControlBase.clearFrame();

        // 暂停联动取并集：任一游戏实例声明 pause_when_game_paused 即按游戏暂停处理；
        // 编辑器实例不参与——编辑器播放的暂停/播放由编辑器驱动，与游戏暂停无关。
        Minecraft mc = Minecraft.getInstance();
        boolean gamePaused = mc.isPaused() && registry.isAnyPauseWhenGamePaused();
        ClientLevel level = mc.level;

        // 诊断：打印暂停判定组成——若游戏内播放被误判为暂停（gamePaused/编辑器暂停态异常）即可见。
        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("camera pauseSync: gamePaused={} editorPlayback={} editorPaused={} instances={}",
                    gamePaused, previewChannel.isEditorPlayback(), previewChannel.isEditorPaused(), registry.size());
        }

        // 时钟一：游戏共享虚拟时钟——游戏暂停时冻结（不退出相机画面，继续应用相机/轨道）。
        gameClock.advance(gamePaused, now);

        // 时钟二：编辑器播放头（编辑器实例专用）——内部播放按真实时间推进；
        // 外部驱动以 WebUI 读数为基准，只做有上限的帧间补齐，避免包率限制视觉位移频率。
        if (previewChannel.hasEditorClockV2Round()) {
            // v2 轮次：独立逐帧推进 + 有界速率校准；到有限终点本帧完成最后连续区间
            previewChannel.advanceEditorClockV2(now);
        } else if (previewChannel.isEditorClockDriven()) {
            previewChannel.advanceEditorClock(now);
        } else {
            boolean freezePreviewClock = !(previewChannel.isEditorPlayback() && !previewChannel.isEditorPaused()
                    && previewChannel.previewInstance() != null);
            previewClock.advance(freezePreviewClock, now);
        }

        // 覆盖层动画按真实渲染帧间隔推进（与帧率无关）：
        // 首帧无基准 → 0；上限 0.25s → 暂停 / 卡顿恢复后不一次跳完。
        double deltaSeconds = lastFrameNanos == 0L ? 0.0 : (now - lastFrameNanos) / 1e9;
        lastFrameNanos = now;
        deltaSeconds = Math.max(0.0, Math.min(0.25, deltaSeconds));
        OverlayManager.INSTANCE.update(deltaSeconds);

        // 暂停↔恢复转换是帧级事件：转换发生的那一帧为每个在播游戏实例各发一条握手。
        boolean pauseTransition = ledger.pauseTransition(gamePaused);

        double gameTime = gameClock.seconds();
        double previewTime = previewClock.seconds();
        boolean anyActiveCameraClip = false;
        // 顶层实例（启动最晚的活跃实例）——听者门控口径只认它自己的 CAMERA clip
        PlaybackInstance top = registry.topInstance();
        boolean topActiveCameraClip = false;

        // 遍历副本：帧内可能有实例退出（出列）或接播（追加新实例），避免并发修改
        for (PlaybackInstance instance : new ArrayList<>(registry.instances())) {
            if (!registry.contains(instance)) continue; // 本帧更早的退出已移除该实例
            // v2 已自然完成 / 已停止持帧：保留末帧（停止为第 0 帧）与动态推流；静止帧不再驱动
            // 轨道 / 规则 / 音频，避免重启已终止的编辑器声音或重复派生 / 清理。画面更新走通道内的
            // 单次求值（停止时第 0 帧 / 同文档更新重刷），不经过本逐帧路径。
            if (instance.isEditorDriven() && previewChannel.isEditorClockV2HoldingFrame()
                    && !instance.isStopping() && !instance.isExiting()) {
                boolean cameraClip = previewChannel.isEditorClockV2Ended()
                        || instance.player().hasActiveCameraTrack(0.0);
                anyActiveCameraClip |= cameraClip;
                if (instance == top) topActiveCameraClip = cameraClip;
                continue;
            }
            try {
                ScriptPlayer player = instance.player();
                // 本实例的暂停态：游戏实例 = 游戏暂停联动（并集）；编辑器实例 = 编辑器暂停态
                boolean instancePaused = instance.isEditorDriven() ? previewChannel.isEditorPaused() : gamePaused;
                // 本实例的时钟读数：游戏实例 = 共享虚拟时钟；编辑器实例 = 编辑器播放头（各自计时）
                double instanceClock = instance.isEditorDriven() ? previewTime : gameTime;
                if (instance.isEditorDriven() && previewChannel.isEditorClockV2EndFrame()) {
                    // 终点帧按半开末帧求值；协议读数仍是精确 end
                    instanceClock = previewChannel.editorClockV2EvaluationTime();
                }

                if (instance.isHandingOff() && !instance.inHandoffWorld(level)) {
                    lifecycle.emergencyStop();
                    registry.setFrameCaches(false, false);
                    return;
                }
                if (instance.enterComplete()) {
                    instance.finishEnter(instanceClock);
                    ledger.reportPlaybackStarted(instance.script(), instance);
                    if (gamePaused && !pauseTransition) {
                        ledger.sendPausePacket(instance.scriptId(), instance.instanceId(), true, Float.NaN, 0f);
                    }
                }
                if (instance.isHandingOff()) {
                    // 先显示权重 1 的一帧，再清理；交接不因覆盖层仍在渐出而延时。
                    if (instance.exitComplete()) {
                        lifecycle.deactivateNow(instance);
                    } else {
                        instance.renderHandoff(instanceClock);
                        anyActiveCameraClip = true;
                        if (instance == top) topActiveCameraClip = true;
                    }
                    continue;
                }

                // 每帧同步音频状态（幂等；对齐 MC SoundEngine：暂停时无新声音、已有实例幂等 pause）。
                // 必须位于 player.onRenderFrame 之前并每帧执行。挂起（规则 until / pause 动作）与游戏暂停
                // 都冻结本实例声音：音轨实例走既有全局 SoundEngine 暂停链路；规则挂起另停本实例的一次性声音
                // （play_sound 容器是实例自己的，全局暂停不覆盖它，见 AudioTrackPlayer#stopOneShots）。
                boolean audioPaused = instancePaused || player.isSuspended();
                if (audioPaused) {
                    player.pauseAudio();
                } else {
                    player.resumeAudio();
                }
                if (player.isSuspended()) {
                    player.stopOneShotSounds();
                }

                if (pauseTransition && !instance.isEditorDriven() && player.isPlaying()) {
                    String scriptId = player.getScriptId();
                    if (!"<none>".equals(scriptId)) {
                        // 语义 = 「实例暂停中」：游戏暂停或规则挂起任一成立即冻结服务端 EVENT 时间线；
                        // 随包带上内容相对位置（服务端据此对基准，不再靠墙钟推算）
                        player.contentPosition(pausePosition);
                        ledger.sendPausePacket(scriptId, instance.instanceId(),
                                gamePaused || player.isSuspended(), pausePosition[0], pausePosition[1]);
                    }
                }

                if (player.isPlaying()) {
                    // 本实例已播放时间（不是帧驱动的时钟读数）：并行实例的起始读数各不相同，且挂起中要冻结，
                    // 用绝对时钟读数当 elapsed 会误判活跃（见下方 hasActiveCameraTrack）。
                    double instanceTime = player.getElapsedSeconds();
                    boolean controlPlayer = instance == registry.topInstance() && instance.allowsPlayerControl();
                    // 末帧保持（{@code holdAtEnd}）：驻留点取执行账本的实际内容末端，让最后一帧保持住
                    // （不是 total_duration——统计位，可能短于实际内容）
                    if (instance.isHoldAtEnd() && player.isFinished()) {
                        instanceTime = player.holdElapsed();
                        controlPlayer = false;
                    }
                    if (instance.isEditorDriven() && previewChannel.isEditorClockV2EndFrame()) {
                        // 终点帧：轨道 / 规则 / 工件按半开末帧求值，完成最后一个连续区间
                        instanceTime = previewChannel.editorClockV2EvaluationTime();
                    }
                    player.onRenderFrame(instanceTime, deltaSeconds, controlPlayer);
                    // 判定规则：轨道分发之后逐实例判定（挂起 / 恢复 / 动作都作用在本实例上）
                    boolean suspendedBefore = player.isSuspended();
                    // 规则动作工件（camera_set / overlay_set / adjust_set）到期回收：窗末按片段活跃窗计
                    try {
                        instance.artifactLedger().expireArtifacts(instanceTime);
                    } catch (Exception e) {
                        ErrorLog.logRateLimited("Playback", "rule-artifacts", 5000L, "规则工件回收异常（本帧跳过）", e);
                    }
                    // 脚本级规则（rules + rule_bindings）：挂起握手按
                    // suspendedBefore（判定之前）到本帧最终状态的变化发一条
                    try {
                        instance.rules().evaluate(player);
                    } catch (Exception e) {
                        ErrorLog.logRateLimited("Playback", "script-rules", 5000L,
                                "脚本级规则引擎判定异常（本帧跳过）", e);
                    }
                    // 分支出口：规则求值之后推进（本帧 goto_clip 启动的分支在这里立即可被观察到；
                    // 完成 / 失败都在同一帧收口）。异常只跳过本帧，不中断播放。
                    if (!instance.isExiting()) {
                        try {
                            instance.branch().poll();
                        } catch (Exception e) {
                            ErrorLog.logRateLimited("Playback", "branch", 5000L, "分支出口解析异常（本帧跳过）", e);
                        }
                    }
                    // 挂起开始 / 结束是帧级事件：状态变化那一帧发一条暂停握手（服务端冻结 / 解冻 EVENT 时间线）
                    if (!instance.isExiting() && !instance.isEditorDriven() && player.isPlaying()
                            && player.isSuspended() != suspendedBefore) {
                        String scriptId = player.getScriptId();
                        if (!"<none>".equals(scriptId)) {
                            player.contentPosition(pausePosition);
                            ledger.sendPausePacket(scriptId, instance.instanceId(),
                                    gamePaused || player.isSuspended(), pausePosition[0], pausePosition[1]);
                        }
                    }
                    // 帧级缓存取并集：任一实例本帧有活跃 Camera 轨道即算有（门控与上面分发的时间同一口径）
                    boolean instanceCameraClip = player.hasActiveCameraTrack(instanceTime);
                    anyActiveCameraClip |= instanceCameraClip;
                    // 顶层实例单独记一份（同一钳制时间口径）——听者门控只认它
                    if (instance == top) topActiveCameraClip = instanceCameraClip;
                }

                if (instance.isStopping() && !instance.isExiting() && !OverlayManager.INSTANCE.isAnimating(instance)) {
                    lifecycle.deactivateNow(instance);
                    continue;
                }

                // 外部编辑器 / v2 轮次 / 停止后的静止持帧：终点由通道控制，不能走自然结束清理。
                boolean controlledEditorEnd = instance.isEditorDriven()
                        && previewChannel.suppressesEditorNaturalEnd();
                if (!controlledEditorEnd && !instance.isStopping() && player.isPlaying() && player.isFinished()) {
                    boolean holdAtEnd = instance.isHoldAtEnd();
                    // 诊断：退出链路（脚本自然结束检查）——elapsed = 脚本播放头，instanceClock = 本实例时钟读数
                    LOGGER.info("NATURAL_END check: playing={} finished=true stopping={} holdAtEnd={} elapsed={} instanceClock={}",
                            player.isPlaying(), instance.isStopping(), holdAtEnd,
                            String.format("%.2f", player.getElapsedSeconds()),
                            String.format("%.2f", instanceClock));
                    if (!holdAtEnd) {
                        LOGGER.info("NATURAL_END -> requestExit");
                        // 精确作用于本实例：其他并行实例不受影响
                        lifecycle.requestExit(instance, ExitReason.NATURAL_END);
                    }
                }
                if (instance.isExiting()) {
                    anyActiveCameraClip = true;
                    if (instance == top) topActiveCameraClip = true;
                }
            } catch (Exception e) {
                FatalErrors.rethrowIfFatal(e);
                String scriptId = instance.scriptId();
                String instanceId = instance.instanceId();
                ErrorLog.logRateLimited("Playback", "frame-instance:" + instanceId, 5000L,
                        "帧驱动实例异常（script=" + scriptId + ", instance=" + instanceId
                                + ", editorDriven=" + instance.isEditorDriven()
                                + "）：该实例本帧停用，其他实例继续", e);
                try {
                    lifecycle.deactivateNow(instance);
                } catch (Exception deactivateError) {
                    FatalErrors.rethrowIfFatal(deactivateError);
                    ErrorLog.logRateLimited("Playback", "frame-instance-deactivate:" + instanceId, 5000L,
                            "实例异常后停用失败（script=" + scriptId + ", instance=" + instanceId
                                    + "）：实例已从播放表移除，继续其他实例", deactivateError);
                }
            }
        }

        registry.setFrameCaches(anyActiveCameraClip, topActiveCameraClip);

        // 帧末统一生成/替换快照：本帧所有渲染侧读取（lane 收集、听者、预加载、编辑器 HUD）
        // 都拿到这一份，且同帧内多次读取一致。
        try {
            refreshSnapshot.run();
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Playback", "frame-snapshot", 5000L,
                    "帧末快照重建异常（保持上一帧快照，其他实例继续）", e);
        }

        // v2 终点帧：最后实际采样与快照之后完成到确切 end 的扫描 / 清理，再触发一次自然完成回调
        previewChannel.finishEditorClockV2IfDue();
    }
}
