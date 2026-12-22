package com.immersivecinematics.immersive_cinematics.camera;

import com.immersivecinematics.immersive_cinematics.api.editor.EditorPushResult;
import com.immersivecinematics.immersive_cinematics.script.CinematicScript;
import com.immersivecinematics.immersive_cinematics.script.ScriptParser;
import com.immersivecinematics.immersive_cinematics.script.ScriptValidator;
import com.immersivecinematics.immersive_cinematics.script.event.PreviewEventRuntime;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import com.immersivecinematics.immersive_cinematics.util.PreviewClock;
import net.minecraft.client.Minecraft;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.network.play.client.CPacketChatMessage;

import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/**
 * 编辑器播放通道：编辑器播放实例、脚本缓存、暂停态与直控标志。
 *
 * 编辑器播放 = 播放引擎的另一种时钟源：只被本通道的 pushScript / setTime / resume / pause / stop 驱动，
 * 游戏实例照常播放；实例恒为列表末位（顶层），时钟源 = 编辑器播放头。内容行为参与并集
 * （HUD / lane / 相机 / 音频 / 覆盖层），游戏控制不参与（键鼠屏蔽、暂停联动、播放队列、网络账本、跳过投票）。
 * 通道未激活时脚本只缓存，等 setTime / resume 建实例。
 *
 * 状态所有权：{@code editorPlayback} / {@code editorPaused} / {@code editorClockDriven} /
 * {@code previewInitialized} / {@code previewDirectControl} 只由本类与 {@link PlaybackLifecycle}
 * 读写；{@code previewClock} 由帧驱动推进，本类负责跟随外部权威时间、定位与冻结。
 *
 * 线程：仅客户端主线程。
 */
final class PreviewChannel {

    /** 外部样本允许领先最近权威读数的上限（秒；60Hz 约 1-2 帧）。 */
    private static final double EXTERNAL_MAX_LEAD_SECONDS = 0.033;

    /** 权威样本序列中低于该幅度的回退视为时钟抖动，不重建播放派生状态。 */
    private static final double EXTERNAL_REWIND_TOLERANCE_SECONDS = 0.05;

    /** v2 样本速率校准的最大偏离（1 ± 本值）：慢/快都不跳转，只在此范围内追赶或放慢。 */
    private static final double V2_MAX_RATE_DEVIATION = 0.25;

    /** v2 速率校准的消化时窗（秒）：样本误差按此时窗折算成速率偏离。 */
    private static final double V2_CALIBRATION_HORIZON_SECONDS = 0.5;

    /** v2 样本乱序判定容差（秒）：早于最近接受样本超过该幅度的包直接丢弃。 */
    private static final double V2_SAMPLE_REWIND_TOLERANCE_SECONDS = 0.001;

    /** v2 样本超时（秒）：超过该时长没有新样本即回到 1 倍速，旧样本不会长期拖慢 / 加速时钟。 */
    private static final double V2_SAMPLE_STALE_SECONDS = 0.25;

    /** 编辑器播放头（编辑器实例的时钟源）。 */
    private final PreviewClock previewClock;

    /** 生命周期编排（构造期由 CameraManager 绑定一次；两者互相引用）。 */
    private PlaybackLifecycle lifecycle;

    /** 编辑器播放通道是否激活（pushScript / setTime / resume 置位，exitPreview / 紧急清理清位）。 */
    private boolean editorPlayback = false;

    /** 编辑器播放是否暂停；缺省 {@code true}（通道未激活时视为暂停）。 */
    private boolean editorPaused = true;

    /**
     * 编辑器播放头是否由 WebUI 外部时钟驱动。
     *
     * <p>外部驱动以编辑器发来的权威时间定锚；帧间只允许有上限地补齐进度。普通连续样本只改
     * {@link #previewClock}，不使用 seek 重建脚本派生状态。</p>
     */
    private boolean editorClockDriven = false;

    /** 本次外部播放是否已收到首条有效样本；收到前禁止按墙钟补帧。 */
    private boolean externalSyncArmed = false;

    /** 最近一次 WebUI 权威时间；外部帧间补齐只允许短暂领先它，避免丢包后无限漂移。 */
    private double authoritativeEditorTime = 0.0;

    // ===== WebUI 编辑器时钟 v2：轮次范围、终点与有界速率校准 =====

    /** v2 轮次是否有效（含已自然完成、保留末帧的 ended；停止 / 静态定位 / 预览失效清除）。 */
    private boolean editorV2Round = false;

    /** 本轮是否已自然完成并保留末帧（完成回调已消耗，不再重复触发）。 */
    private boolean editorV2RoundEnded = false;

    /** 本帧是否走到有限终点（帧驱动据此按半开末帧求值，并在帧末收口）。 */
    private boolean editorV2EndFrame = false;

    /** 本轮有限终点（秒）；{@code null} = 无上界。范围在开播确定并贯穿本轮。 */
    private Double editorV2End = null;

    /** 本轮自然完成回调；停止 / 失效 / 替换时直接丢弃，不调用。 */
    private Runnable editorV2OnEnded = null;

    /** 停止 / 静态定位后的静止持帧：防止帧驱动按自然结束清掉零帧 / 静态预览。 */
    private boolean editorV2Hold = false;

    /**
     * 停止后的静止持帧（第 0 帧已求值一次）：帧驱动只保留画面与推流，不再逐帧驱动轨道 / 规则 /
     * 音频，避免重启已终止的编辑器声音或重复派生 / 清理。静态定位（无 ID seek）不置位。
     */
    private boolean editorV2Stopped = false;

    /** 最近接受样本的权威时间（乱序 / 旧包丢弃的判据）。 */
    private double editorV2LastSampleTime = 0.0;

    /** 本轮是否已接受过样本；未接受前按 1 倍速连续推进（不冻结）。 */
    private boolean editorV2HasSample = false;

    /** 本轮有界速率校准系数（[1 - 最大偏离, 1 + 最大偏离]，不会小于 0）。 */
    private double editorV2Rate = 1.0;

    /** 最近接受样本的真实纳秒（{@code 0} = 无时效样本）；超时后速率回到 1。 */
    private long editorV2SampleNanos = 0L;

    /** 最近一次推送的编辑器脚本；解析失败时保持原值。 */
    private CinematicScript previewScript;

    /** 编辑器播放实例（列表末位）；无实例时为 {@code null}。 */
    private PlaybackInstance previewInstance = null;

    /** 预览相机是否已初始化（首次进入预览时从玩家位置起步，之后重启不重置）。 */
    private boolean previewInitialized = false;

    /** 编辑器拖拽直控标志（直控期间轨道写入被跳过，相机由编辑器直驱）。 */
    private boolean previewDirectControl = false;

    /**
     * 编辑器 v2 轮次的客户端 EVENT 预览运行时：只跟随轮次生命周期执行离散命令，
     * 不进入正式 EVENT 账本 / 服务端时间线。轮次外的路径不启动它。
     */
    private final PreviewEventRuntime previewEvents = new PreviewEventRuntime();

    /** EVENT 命令下行（字段持有，帧内零分配）：经当前 LocalPlayer 的原版连接发送。 */
    private final Consumer<String> previewCommandSink = this::sendPreviewCommand;

    PreviewChannel(PreviewClock previewClock) {
        this.previewClock = previewClock;
    }

    /** 绑定生命周期编排（构造期一次）。 */
    void bindLifecycle(PlaybackLifecycle lifecycle) {
        this.lifecycle = lifecycle;
    }

    /** 是否处于编辑器播放（供玩家移动 / 区块预加载 / 编辑器状态回传判读）。 */
    boolean isEditorPlayback() {
        return editorPlayback;
    }

    /** 编辑器播放是否暂停（编辑器播放控制状态）。 */
    boolean isEditorPaused() {
        return editorPaused;
    }

    /** 编辑器实例是否有效且在播放；无实例时不得仅凭激活 / 未暂停误报。 */
    boolean isEditorPlaying() {
        PlaybackInstance instance = previewInstance;
        return editorPlayback && !editorPaused && instance != null && instance.player().isPlaying();
    }

    /** 编辑器播放头当前是否由 WebUI 外部时钟驱动。 */
    boolean isEditorClockDriven() {
        return editorClockDriven;
    }

    /**
     * 外部驱动帧间的小幅连续推进。
     *
     * <p>WebUI 包率低于渲染帧率时，按真实帧间隔补齐视觉位移；最多领先最近权威样本
     * {@code 0.033s}，到上限即冻结，等待下一条权威样本。首条有效样本到达前不补帧；
     * 内部驱动仍由 {@code FrameDriver} 原路径推进。</p>
     */
    void advanceEditorClock(long nowNanos) {
        PlaybackInstance instance = previewInstance;
        if (!externalSyncArmed || !editorPlayback || editorPaused
                || instance == null || !instance.player().isPlaying()) {
            previewClock.freeze();
            return;
        }
        double maxTime = authoritativeEditorTime + EXTERNAL_MAX_LEAD_SECONDS;
        if (previewClock.seconds() >= maxTime) {
            previewClock.freeze();
            return;
        }
        previewClock.advance(false, nowNanos);
        if (previewClock.seconds() > maxTime) {
            previewClock.seek(maxTime);
            previewClock.freeze();
        }
    }

    /** 编辑器拖拽直控是否生效（直控期间轨道写入被跳过）。 */
    boolean isPreviewDirectControl() {
        return previewDirectControl;
    }

    /** 编辑器播放实例（列表末位）；无实例时为 {@code null}。 */
    PlaybackInstance previewInstance() {
        return previewInstance;
    }

    /** 编辑器相机是否已初始化（首次编辑器播放从玩家位置起步，之后重启不重置）。 */
    boolean isPreviewInitialized() {
        return previewInitialized;
    }

    /** 置编辑器相机初始化标志（首次进入编辑器播放时置真，全局复位时置假）。 */
    void setPreviewInitialized(boolean initialized) {
        this.previewInitialized = initialized;
    }

    /** 登记编辑器播放实例。 */
    void setPreviewInstance(PlaybackInstance instance) {
        this.previewInstance = instance;
    }

    /** 该实例出列后同步失效编辑器实例位（下次 pushScript / setTime / resume 重建）。 */
    void clearInstanceIfPreview(PlaybackInstance instance) {
        if (instance == previewInstance) {
            previewInstance = null;
            editorClockDriven = false;
            externalSyncArmed = false;
            authoritativeEditorTime = 0.0;
            // 实例已出列：v2 轮次随之失效，不触发自然完成回调
            clearEditorV2Round();
        }
    }

    /** 编辑器拖拽直控：进入/退出直控态。 */
    void setPreviewDirectControl(boolean on) {
        previewDirectControl = on;
    }

    /** 退出编辑器播放通道：激活位清零、置暂停、冻结播放头；不动编辑器实例（实例由调用方清理）。 */
    void deactivateChannel() {
        editorPlayback = false;
        editorPaused = true;
        editorClockDriven = false;
        externalSyncArmed = false;
        authoritativeEditorTime = 0.0;
        clearEditorV2Round();
        previewClock.freeze();
    }

    /** 清空 v2 轮次（含末帧持留）：回调直接丢弃，不调用。 */
    private void clearEditorV2Round() {
        editorV2Round = false;
        editorV2RoundEnded = false;
        editorV2EndFrame = false;
        editorV2End = null;
        editorV2OnEnded = null;
        editorV2Hold = false;
        editorV2Stopped = false;
        editorV2HasSample = false;
        editorV2LastSampleTime = 0.0;
        editorV2Rate = 1.0;
        editorV2SampleNanos = 0L;
        // 轮次失效即结束 EVENT 预览：丢弃片段与游标，不补触发、不影响已执行的世界改动
        previewEvents.clear();
    }

    /**
     * 失效编辑器脚本与实例：文档切换、所属连接注销时调用。
     *
     * <p>只处理编辑器通道，游戏实例与共享时钟不受影响。播放头归零，下次推送按新文档重新缓存；
     * 播放实例经由生命周期精确退出，不触发待接播与播放队列。</p>
     */
    void discardEditorScript() {
        PlaybackInstance instance = previewInstance;
        previewInstance = null;
        previewScript = null;
        deactivateChannel();
        previewClock.seek(0.0);
        previewDirectControl = false;
        previewInitialized = false;
        if (instance != null) {
            lifecycle.deactivateNow(instance);
        }
    }

    /**
     * 编辑器推送脚本（编辑即预览）：解析并缓存，编辑器播放激活时同步到编辑器实例。
     * 编辑器实例不存在则新建；存在则增量替换数据（零重建零重启）。通道未激活时只缓存脚本。
     *
     * <p>校验错误 / 解析异常 / 实例启动失败时保留上一次可用脚本与播放实例，并通过返回值报告失败；
     * 只有警告时继续装载，警告随结果回传。</p>
     */
    EditorPushResult pushScript(String jsonContent) {
        ParsedEditorScript parsed = parseEditorScript(jsonContent, "preview:push-script");
        if (parsed.script() == null) {
            return EditorPushResult.failure(parsed.issues(), parsed.failure());
        }
        try {
            EditorPushResult result = applyPreviewScript(parsed.script(), parsed.issues());
            if (result.ok()) {
                // 只有完整应用成功才更新缓存与 EVENT 草稿：被拒绝的 revision 不得覆盖上次成功状态
                previewScript = parsed.script();
                // 同文档热更新：以已扫描位置为开区间下界重建事件草稿（已扫描过的区间不补触发，
                // 之后的事件按新草稿重新武装）；无活动轮时为空操作
                updatePreviewEvents(parsed.script());
            }
            return result;
        } catch (RuntimeException e) {
            ErrorLog.logRateLimited("Editor", "preview:push-script:apply", 5000L,
                    "编辑器脚本装载失败（json 长度=" + (jsonContent == null ? 0 : jsonContent.length())
                            + "）：保留上一次可用脚本", e);
            return EditorPushResult.failure(parsed.issues(), "apply failed: " + briefMessage(e));
        }
    }

    /**
     * v2 换文档：先用现有校验 / 解析确认可接受，成功后才失效旧预览（清轮、停实例、丢缓存）并仅缓存新脚本；
     * 失败完整保留旧轮次、实例与缓存。新文档随后由静态定位 / 开播进入同一套控制。
     *
     * <p>同一文档热更新不走本方法（用 {@link #pushScript(String)}，保留轮次、边界与时钟）。</p>
     */
    EditorPushResult replaceEditorScript(String jsonContent) {
        ParsedEditorScript parsed = parseEditorScript(jsonContent, "preview:replace-script");
        if (parsed.script() == null) {
            return EditorPushResult.failure(parsed.issues(), parsed.failure());
        }
        // 新版已确认可接受：先失效旧预览（不触发旧轮次回调），再仅缓存新脚本
        discardEditorScript();
        previewScript = parsed.script();
        return EditorPushResult.success(parsed.issues());
    }

    /** 校验 + 解析（不装载）；失败时 {@link ParsedEditorScript#script()} 为 {@code null}。 */
    private static ParsedEditorScript parseEditorScript(String jsonContent, String tag) {
        List<String> issues;
        try {
            issues = ScriptValidator.validate(jsonContent);
        } catch (RuntimeException e) {
            ErrorLog.logRateLimited("Editor", tag + ":validate", 5000L,
                    "编辑器脚本校验异常（json 长度=" + (jsonContent == null ? 0 : jsonContent.length())
                            + "）：保留上一次可用脚本", e);
            return new ParsedEditorScript(null, Collections.<String>emptyList(), "validate failed: " + briefMessage(e));
        }
        if (!ScriptValidator.errorsOf(issues).isEmpty()) {
            return new ParsedEditorScript(null, issues, "validate failed");
        }
        try {
            return new ParsedEditorScript(ScriptParser.parse(jsonContent), issues, null);
        } catch (Exception e) {
            // 编辑器边界：解析失败保留上一次可用脚本，编辑器继续可用（限频留全栈供定位）
            ErrorLog.logRateLimited("Editor", tag, 5000L,
                    "编辑器脚本解析失败（json 长度=" + (jsonContent == null ? 0 : jsonContent.length())
                            + "）：保留上一次可用脚本", e);
            return new ParsedEditorScript(null, issues, "parse failed: " + briefMessage(e));
        }
    }

    /** 校验 / 解析结果：{@code script == null} 表示失败（{@code failure} 为回执短句）。 */
    private static final class ParsedEditorScript {
        private final CinematicScript script;
        private final List<String> issues;
        private final String failure;

        private ParsedEditorScript(CinematicScript script, List<String> issues, String failure) {
            this.script = script;
            this.issues = issues;
            this.failure = failure;
        }

        CinematicScript script() {
            return script;
        }

        List<String> issues() {
            return issues;
        }

        String failure() {
            return failure;
        }
    }

    /** 缓存脚本并在编辑器播放激活时同步到编辑器实例（新建 / 增量替换 + 播放头对齐 + 音频态）。 */
    private EditorPushResult applyPreviewScript(CinematicScript script, List<String> issues) {
        if (script == null) return EditorPushResult.failure(issues, "empty script");
        // 编辑内容由调用方在完整应用成功后写入缓存；编辑器播放已激活且已有脚本时保持激活(编辑即预览)
        if (editorPlayback) {
            PlaybackInstance instance = previewInstance;
            if (instance == null) {
                instance = lifecycle.startScriptInternal(script, "", true);
                if (instance == null) {
                    return EditorPushResult.failure(issues, "preview instance not started");
                }
            } else {
                instance.replaceScript(script);
            }
            disableMacroLoop(instance);
            if (editorV2RoundEnded) {
                // v2 已自然完成并持末帧：只换数据并按持帧终点重新求值一帧可视轨道，
                // 保留精确终点的协议读数与持帧；不重新对齐 / 不重启音频 / 不重复结束回调。
                instance.player().renderHoldFrame(editorClockV2EvaluationTime());
                return EditorPushResult.success(issues);
            }
            if (editorV2Stopped) {
                // 停止持帧的同文档热更新：换数据后按第 0 帧重新求值一次；不重新定位 /
                // 不重启音频 / EVENT，也不经暂停链路触碰全局 SoundEngine。
                instance.player().renderHoldFrame(0.0);
                return EditorPushResult.success(issues);
            }
            double previewHead = previewClock.seconds();
            double evaluationHead = editorClockDriven && editorPaused
                    ? pausedEvaluationTime(instance, previewHead) : previewHead;
            instance.player().alignTime(evaluationHead, previewHead);
            // 数据替换后同步暂停态并把实例定位到播放头
            if (editorPaused) {
                instance.player().pauseAudio();
            } else {
                instance.player().resumeAudio();
            }
            instance.player().repositionAudio(previewHead);
        }
        return EditorPushResult.success(issues);
    }

    /** 失败短句：单行化并截断，避免把整段堆栈塞进回执 reason。 */
    private static String briefMessage(Throwable e) {
        String message = e.getMessage();
        if (message == null || isBlank(message)) return e.getClass().getSimpleName();
        message = message.replace('\n', ' ').replace('\r', ' ').trim();
        return message.length() <= 200 ? message : message.substring(0, 200) + "...";
    }

    /** Java 8 等价于 {@code String#isBlank}：全部字符均为 Unicode 空白。 */
    private static boolean isBlank(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isWhitespace(text.charAt(i))) return false;
        }
        return true;
    }

    /**
     * 编辑器定位（seek）：编辑器播放头跳到 {@code seconds} 秒并保持编辑器播放激活、暂停。
     * 只作用于编辑器实例；游戏共享虚拟时钟不被改写（两实例各自计时）。
     */
    void setTime(double seconds) {
        // 编辑器播放定位:始终激活并显示对应帧的相机视角(终止后点关键帧/拖播放头即时可见)
        clearEditorV2Round();
        editorClockDriven = false;
        externalSyncArmed = false;
        previewClock.seek(seconds);
        editorPlayback = true;
        editorPaused = true;
        PlaybackInstance instance = previewInstance;
        if (instance == null && previewScript != null) {
            instance = lifecycle.startScriptInternal(previewScript, "", true);
        }
        if (instance == null) return; // 编辑器脚本尚未传入：没有实例可定位
        disableMacroLoop(instance);
        double previewHead = previewClock.seconds();
        // 定位 = 硬定位：读数对齐 + 派生状态归位成对（见 ScriptPlayer#seekTo）
        instance.player().seekTo(previewHead);
        // 定位即同步暂停态——先于 repositionAudio（其 paused 分支依赖此标志），
        // 并覆盖 startScriptInternal 预执行首帧已创建/播放的实例。
        instance.player().pauseAudio();
        instance.player().repositionAudio(previewHead);
    }

    /** 编辑器播放：编辑器实例从播放头续播（通道未激活时先激活并建实例）。 */
    void resume() {
        // 点播放 → 用最新 previewScript 重新激活并从播放头续播
        clearEditorV2Round();
        editorClockDriven = false;
        externalSyncArmed = false;
        if (!editorPlayback) {
            if (previewScript == null) return;
            editorPlayback = true;
        }
        if (previewInstance == null) {
            if (previewScript == null) return;
            lifecycle.startScriptInternal(previewScript, "", true);
        }
        if (previewInstance == null) return; // 玩家尚未进入世界 / 启动被跳过：无实例可续播
        disableMacroLoop(previewInstance);
        double previewHead = previewClock.seconds();
        previewInstance.player().alignTime(previewHead, previewHead);
        editorPaused = false;
        previewClock.freeze();
    }

    /** 编辑器暂停：编辑器播放头冻结在当前进度（游戏实例的时钟不受影响）。 */
    void pause() {
        editorClockDriven = false;
        externalSyncArmed = false;
        editorPaused = true;
        previewClock.freeze();
    }

    /** 编辑器停止：编辑器播放激活时播放头归零并保持激活，否则走游戏内停止。 */
    void stop() {
        if (editorPlayback) {
            // v2 轮次 / 静止持帧：按 v2 停止语义收口（清音频与 EVENT 游标，不走正式播放停止）
            if (editorV2Round || editorV2Hold) {
                stopEditorClockV2();
                return;
            }
            // 终止 = 重置播放头到第一帧并保持编辑器播放激活(相机回到脚本第一帧视角,而非玩家视角;
            // 玩家视角由脚本时间空隙自然产生——相机片段之间的空缺时段会归还视角)
            setTime(0.0);
        } else {
            // 游戏内停止路径
            lifecycle.stopScript();
        }
    }

    /** 编辑器完全退出：只退编辑器实例，游戏实例继续播放（与 {@link #stop()} 的「归零保持激活」不同）。 */
    void exitPreview() {
        if (editorPlayback) {
            deactivateChannel();
            // 只退编辑器实例：待接播/队列与游戏实例一概不动（它们是游戏播放侧的状态）
            if (previewInstance != null) {
                lifecycle.deactivateNow(previewInstance);
            }
        } else {
            lifecycle.stopScript();
        }
    }

    /**
     * 从 WebUI 编辑器时钟启动 / 恢复外部驱动。
     *
     * <p>启动命令只做一次精确定位：先让脚本播放头、轨道派生状态和音频对齐到权威时间，之后连续
     * {@link #syncEditorTime(double)} 只跟随播放头，不再重复重定位。</p>
     *
     * @param start 编辑器权威时间（秒）
     * @return {@code false} = 时间非法、脚本缺失或播放实例无法启动
     */
    boolean playFromEditorClock(double start) {
        if (!isValidEditorTime(start) || previewScript == null) return false;

        // 旧 editor.clock 外驱接管：v2 轮次失效（不回调）
        clearEditorV2Round();
        previewClock.seek(start);
        authoritativeEditorTime = start;
        previewClock.freeze();
        editorPlayback = true;
        editorPaused = false;
        editorClockDriven = true;
        externalSyncArmed = false;

        PlaybackInstance instance = previewInstance;
        if (instance == null) {
            instance = lifecycle.startScriptInternal(previewScript, "", true);
        }
        if (instance == null) {
            editorPaused = true;
            editorClockDriven = false;
            previewClock.freeze();
            return false;
        }

        disableMacroLoop(instance);
        instance.player().seekTo(start);
        instance.player().repositionAudio(start);
        if (instance.player().isSuspended()) {
            instance.player().pauseAudio();
        } else {
            instance.player().resumeAudio();
        }
        return true;
    }

    /**
     * 跟随 WebUI 权威时钟。
     *
     * <p>普通连续 / 向前样本只写播放头。只有明显向后的跳转才重建脚本派生状态并重定位音频；
     * 小幅网络抖动不触发定位，避免每包 seek / 音频捕获。</p>
     *
     * @param seconds 编辑器权威时间（秒）；非法值忽略
     */
    void syncEditorTime(double seconds) {
        if (!isValidEditorTime(seconds) || !editorClockDriven || !editorPlayback || editorPaused) return;
        PlaybackInstance instance = previewInstance;
        if (instance == null || !instance.player().isPlaying()) return;

        if (!externalSyncArmed) {
            externalSyncArmed = true;
            authoritativeEditorTime = seconds;
            previewClock.seek(seconds);
            disableMacroLoop(instance);
            instance.player().seekTo(seconds);
            alignExternalAudio(instance, seconds);
            return;
        }

        double previousAuthoritative = authoritativeEditorTime;
        authoritativeEditorTime = seconds;
        boolean rewound = seconds < previousAuthoritative - EXTERNAL_REWIND_TOLERANCE_SECONDS;
        if (rewound || seconds > previewClock.seconds()) {
            previewClock.seek(seconds);
        }
        if (!rewound) return;

        disableMacroLoop(instance);
        instance.player().seekTo(seconds);
        alignExternalAudio(instance, seconds);
    }

    /**
     * 在 WebUI 指定权威时间暂停，并保留外部驱动实例。
     *
     * <p>暂停时做一次精确定位与音频归位。实例仍处于外部驱动，后续 {@code FrameDriver} 不按
     * 自然终点清理它，因此终点帧与相机快照可以继续驻留。</p>
     *
     * @param seconds 编辑器权威时间（秒）；非法值忽略
     * @return {@code true} = 已定位到有效播放实例
     */
    boolean pauseAtEditorTime(double seconds) {
        if (!isValidEditorTime(seconds)) return false;
        PlaybackInstance instance = previewInstance;
        if (instance == null || !instance.player().isPlaying()) return false;

        previewClock.seek(seconds);
        authoritativeEditorTime = seconds;
        previewClock.freeze();
        editorPlayback = true;
        editorPaused = true;
        editorClockDriven = true;
        externalSyncArmed = false;

        disableMacroLoop(instance);
        instance.player().seekTo(pausedEvaluationTime(instance, seconds));
        instance.player().pauseAudio();
        instance.player().repositionAudio(seconds);
        return true;
    }

    // ========== WebUI 编辑器时钟 v2 ==========

    /**
     * 开始 / 替换一个 v2 轮次：停在成功启动的 {@code start}，范围 {@code [start, end]} 贯穿本轮。
     *
     * <p>启动失败（时间非法 / 空区间 / 无脚本 / 实例启动失败）完整保留既有有效轮次、实例与时钟。
     * 旧轮次被新轮次替换时其完成回调直接丢弃（不触发）。</p>
     *
     * @param start 起点（脚本绝对秒，0 ≤ start）
     * @param end 有限终点（脚本绝对秒，start &lt; end）；{@code null} = 无上界
     * @param onEnded 本轮真正自然完成后的回调（末帧、最后扫描与清理之后调用一次；停止 / 失效 / 替换不调用）
     * @return {@code false} = 启动失败（既有轮次保持不变）
     */
    boolean startEditorClockV2(double start, Double end, Runnable onEnded) {
        if (!isValidEditorTime(start)) return false;
        if (end != null && (!Double.isFinite(end) || end <= start)) return false;
        if (previewScript == null) return false;

        // 先拿到可用实例：失败路径不触碰既有轮次。创建前置激活位与起点读数，让预执行首帧也落在 start。
        double previousClock = previewClock.seconds();
        previewClock.seek(start);
        previewClock.freeze();
        PlaybackInstance instance = previewInstance;
        if (instance == null) {
            boolean restorePlaybackFlag = !editorPlayback;
            editorPlayback = true;
            try {
                instance = lifecycle.startScriptInternal(previewScript, "", true);
            } catch (RuntimeException e) {
                if (restorePlaybackFlag) editorPlayback = false;
                previewClock.seek(previousClock);
                previewClock.freeze();
                throw e;
            }
            if (instance == null) {
                if (restorePlaybackFlag) editorPlayback = false;
                previewClock.seek(previousClock);
                previewClock.freeze();
                return false;
            }
        }

        editorV2Round = true;
        editorV2RoundEnded = false;
        editorV2EndFrame = false;
        editorV2End = end;
        editorV2OnEnded = onEnded;
        editorV2Hold = false;
        editorV2Stopped = false;
        editorV2HasSample = false;
        editorV2LastSampleTime = start;
        editorV2Rate = 1.0;
        editorV2SampleNanos = 0L;
        editorClockDriven = false;
        externalSyncArmed = false;
        authoritativeEditorTime = start;
        editorPlayback = true;
        editorPaused = false;

        disableMacroLoop(instance);
        instance.player().seekTo(start);
        instance.player().repositionAudio(start);
        if (instance.player().isSuspended()) {
            instance.player().pauseAudio();
        } else {
            instance.player().resumeAudio();
        }
        // 新轮从起点开始：替换旧事件轮次，并立即以精确 start 消费一次（零秒开播在此纳入第 0 秒）
        startPreviewEvents(previewScript, start);
        return true;
    }

    /**
     * 续播当前 v2 轮次：保留上界、实际暂停位置与实例，不做 seek。
     * 已自然完成（ended）的轮次不能直接续播——需要新轮次（或先定位回轮次内）。
     */
    boolean resumeEditorClockV2() {
        if (!editorV2Round || editorV2RoundEnded) return false;
        PlaybackInstance instance = previewInstance;
        if (instance == null || !instance.player().isPlaying()) return false;
        disableMacroLoop(instance);
        editorPlayback = true;
        editorPaused = false;
        editorClockDriven = false;
        externalSyncArmed = false;
        // 丢弃暂停期间的样本：以当前停顿位置为接受基线，旧包不会把速率拖回去
        editorV2HasSample = true;
        editorV2LastSampleTime = previewClock.seconds();
        editorV2Rate = 1.0;
        editorV2SampleNanos = 0L;
        previewClock.freeze();
        return true;
    }

    /** 暂停当前 v2 轮次：冻结游戏实际播放头（不 seek），轮次 / 上界 / 实例全部保留。 */
    boolean pauseEditorClockV2() {
        if (!editorV2Round || editorV2RoundEnded) return false;
        if (previewInstance == null) return false;
        editorPaused = true;
        editorClockDriven = false;
        externalSyncArmed = false;
        editorV2HasSample = false;
        editorV2Rate = 1.0;
        editorV2SampleNanos = 0L;
        // 暂停前先完成到实际播放头的最后连续区间（重复位置幂等），再冻结
        advancePreviewEvents(previewClock.seconds());
        previewClock.freeze();
        return true;
    }

    /**
     * v2 定位：{@code inRound = true} 暂停定位并保留轮次与上界（钳在 {@code [0, end]}）；
     * {@code inRound = false} 为无 ID 的静态定位，先清空活动轮次，无上界。
     *
     * <p>已自然结束（ended）的轮次不能定位回来：停止或自然结束后播放开启新轮次。
     * 无 ID 静态定位会清空活动轮次身份，随后即可按新轮次开播。</p>
     *
     * @return {@code false} = 时间非法 / 轮次内定位但无有效轮次、轮次已 ended 或无实例
     */
    boolean seekEditorClockV2(double time, boolean inRound) {
        if (!isValidEditorTime(time)) return false;

        if (inRound) {
            if (!editorV2Round || editorV2RoundEnded) return false;
            PlaybackInstance instance = previewInstance;
            if (instance == null) return false;
            double target = clampEditorV2Time(time);
            // 轮次 / 上界 / 回调保持；活动轮次内定位即保持暂停态
            editorV2EndFrame = false;
            editorV2Hold = false;
            editorPlayback = true;
            editorPaused = true;
            editorClockDriven = false;
            externalSyncArmed = false;
            editorV2HasSample = true;
            editorV2LastSampleTime = target;
            editorV2Rate = 1.0;
            editorV2SampleNanos = 0L;
            previewClock.seek(target);
            previewClock.freeze();
            disableMacroLoop(instance);
            instance.player().seekTo(target);
            instance.player().pauseAudio();
            instance.player().repositionAudio(target);
            // 显式定位：开区间移动事件游标，目标时刻及更早不补触发、之后可再触发
            seekPreviewEvents(target);
            return true;
        }

        // 静态定位：无活动轮次、无上界、无回调；实例保留并暂停
        clearEditorV2Round();
        editorPlayback = true;
        editorPaused = true;
        editorClockDriven = false;
        externalSyncArmed = false;
        editorV2Hold = true;
        previewClock.seek(time);
        previewClock.freeze();
        PlaybackInstance instance = previewInstance;
        if (instance == null && previewScript != null) {
            instance = lifecycle.startScriptInternal(previewScript, "", true);
        }
        if (instance == null) return false;
        disableMacroLoop(instance);
        instance.player().seekTo(time);
        instance.player().pauseAudio();
        instance.player().repositionAudio(time);
        return true;
    }

    /**
     * 停止 v2 轮次：只处理编辑器预览（不触发正式播放停止），结束本轮、清理派生音频 / EVENT 游标、
     * 播放头归零并显示第 0 帧。已 ended 的轮次同样收口。
     *
     * <p>停止不新增全局音频暂停 / 恢复：本实例声音由 {@link com.immersivecinematics.immersive_cinematics.script.ScriptPlayer#finishPreviewRound(double)}
     * 逐个停止。若停止发生在预览暂停 / 挂起态，普通预览暂停链路此前已全局暂停原版引擎；这里按
     * 音频轨道自身的暂停标志收回这次暂停请求（否则 {@code onStop} 清标志后，下一次开轮的
     * {@code resumeAudio} 不会再恢复全局音频）。全局暂停的归属与计数仍由 #16 统一处理。</p>
     *
     * @return {@code false} = 没有编辑器预览可停止（游戏实例不受影响）
     */
    boolean stopEditorClockV2() {
        PlaybackInstance instance = previewInstance;
        if (!editorPlayback && instance == null) return false;
        if (instance == null && previewScript == null) return false;
        // 暂停 / 挂起态下普通预览链路已请求全局暂停；停止前按轨道真实标志收回该请求。
        boolean audioPauseRequested = editorPaused
                || (instance != null && instance.player().isSuspended());
        clearEditorV2Round();
        editorPlayback = true;
        editorPaused = true;
        editorClockDriven = false;
        externalSyncArmed = false;
        editorV2Hold = true;
        previewClock.seek(0.0);
        previewClock.freeze();
        if (instance == null && previewScript != null) {
            instance = lifecycle.startScriptInternal(previewScript, "", true);
        }
        if (instance == null) return false;
        editorV2Stopped = true;
        disableMacroLoop(instance);
        instance.player().seekTo(0.0);
        // 第 0 帧只求值一次（可视轨道）；音频 / EVENT / 规则不重新派生。
        instance.player().renderHoldFrame(0.0);
        if (audioPauseRequested) {
            instance.player().resumeAudio();
        }
        // 终止编辑器声音与 EVENT 游标；不触碰全局 SoundEngine。
        instance.player().finishPreviewRound(0.0);
        return true;
    }

    /**
     * v2 权威样本：只做有界速率校准，不跳转、不倒带、不重建派生状态。
     *
     * <p>游戏从开播起已按单调渲染时钟连续推进（无首样本冻结 / 33ms 领先冻结）。乱序 / 旧样本
     * 直接丢弃；样本超前则在上限内追赶，滞后则放慢（速率恒为正，绝不倒退）。</p>
     */
    void syncEditorClockV2(double time) {
        if (!editorV2Round || editorV2RoundEnded || !editorPlayback || editorPaused) return;
        if (!isValidEditorTime(time)) return;
        PlaybackInstance instance = previewInstance;
        if (instance == null || !instance.player().isPlaying()) return;

        if (editorV2HasSample && time + V2_SAMPLE_REWIND_TOLERANCE_SECONDS < editorV2LastSampleTime) {
            return;
        }
        // 只有「样本时间真的前进」才刷新时效：卡住 / 重复的旧时间不会长期把时钟拖慢
        boolean advanced = time > editorV2LastSampleTime;
        if (advanced) {
            editorV2LastSampleTime = time;
            editorV2SampleNanos = System.nanoTime();
        } else if (!editorV2HasSample) {
            editorV2SampleNanos = System.nanoTime();
        }
        editorV2HasSample = true;

        double error = time - previewClock.seconds();
        double rate = 1.0 + error / V2_CALIBRATION_HORIZON_SECONDS;
        editorV2Rate = Math.max(1.0 - V2_MAX_RATE_DEVIATION,
                Math.min(1.0 + V2_MAX_RATE_DEVIATION, rate));
    }

    /**
     * 每渲染帧推进 v2 播放头（独立逐帧推进）。读数只在单调时钟上前进，有限终点钳到精确 {@code end}
     * 并标记终点帧后立即返回（本分支不再扫描）；帧末由 {@link #finishEditorClockV2IfDue()}
     * 在末帧采样后完成到精确 end 的唯一一次连续扫描 / 清理 / 回调。
     */
    void advanceEditorClockV2(long nowNanos) {
        editorV2EndFrame = false;
        if (!editorV2Round || editorV2RoundEnded) {
            previewClock.freeze();
            return;
        }
        PlaybackInstance instance = previewInstance;
        if (editorPaused || instance == null || !instance.player().isPlaying()) {
            previewClock.freeze();
            return;
        }
        // 样本超时后回到 1 倍速：旧样本不会长期把时钟拖慢 / 拖快
        double rate = editorV2Rate;
        if (editorV2HasSample && nowNanos - editorV2SampleNanos
                > (long) (V2_SAMPLE_STALE_SECONDS * 1_000_000_000L)) {
            rate = 1.0;
        }
        previewClock.advanceScaled(nowNanos, rate);
        Double end = editorV2End;
        if (end != null && previewClock.seconds() >= end) {
            // 钟绝不超过有限 end；协议读数精确停在 end，本帧按半开末帧求值。
            // 终点帧不在此扫描：帧末由 finishEditorClockV2IfDue 完成到精确 end 的唯一一次连续区间
            previewClock.seek(end);
            previewClock.freeze();
            editorV2EndFrame = true;
            return;
        }
        // 连续前进：消费从游标到当前播放头的整段（定位由 seekPreviewEvents 单独移动游标）
        advancePreviewEvents(previewClock.seconds());
    }

    /**
     * 帧末收口：终点帧已完成最后实际采样后，完成到确切 end 的最后连续扫描、终止编辑器音频与
     * EVENT 游标，保留持帧 / 动态推流，最后调用一次自然完成回调（回调内可读到精确 end）。
     */
    void finishEditorClockV2IfDue() {
        if (!editorV2Round || editorV2RoundEnded || !editorV2EndFrame) return;
        PlaybackInstance instance = previewInstance;
        if (instance == null || instance.isStopping() || instance.isExiting()) {
            // 终点帧与停止 / 退出竞争：停止优先，本轮失效且不回调
            clearEditorV2Round();
            return;
        }
        editorV2EndFrame = false;
        editorV2RoundEnded = true;
        editorPaused = true;
        editorClockDriven = false;
        externalSyncArmed = false;
        editorV2HasSample = false;
        editorV2Rate = 1.0;
        editorV2SampleNanos = 0L;
        previewClock.freeze();

        double end = editorV2End != null ? editorV2End : previewClock.seconds();
        // 末帧采样后唯一一次补齐到精确 end 的连续区间（advanceEditorClockV2 命中终点时不扫描），随后结束事件轮次
        advancePreviewEvents(end);
        previewEvents.clear();
        // 终点若发生在规则挂起态，普通音频同步已请求全局暂停；终止前按轨道真实标志收回，
        // 避免 onStop 清标志后全局引擎停在暂停态（归属计数仍留给 #16）。
        boolean audioPauseRequested = instance.player().isSuspended();
        try {
            if (audioPauseRequested) instance.player().resumeAudio();
            instance.player().finishPreviewRound(end);
        } catch (RuntimeException e) {
            ErrorLog.logRateLimited("Editor", "preview:v2-end-cleanup", 5000L,
                    "编辑器 v2 终点清理异常（保持持帧）", e);
        }

        // 回调保留在轮次上：停止 / 失效 / 替换会丢弃；轮次内（尚未 ended）再次自然完成时仍可再次通知。
        // ended 标志保证同一终点只触发一次，普通静止帧不会重复回调。
        Runnable callback = editorV2OnEnded;
        if (callback != null) {
            try {
                callback.run();
            } catch (RuntimeException e) {
                ErrorLog.logRateLimited("Editor", "preview:v2-ended-callback", 5000L,
                        "编辑器 v2 自然完成回调异常", e);
            }
        }
    }

    /** 是否有有效 v2 轮次（含保留末帧的 ended；停止 / 静态定位 / 预览失效清除）。 */
    boolean hasEditorClockV2Round() {
        return editorV2Round;
    }

    /** 当前 v2 轮次是否已自然完成并保留末帧。 */
    boolean isEditorClockV2Ended() {
        return editorV2Round && editorV2RoundEnded;
    }

    /** 当前是否处于 v2 静止持帧（自然结束末帧 / 停止后的第 0 帧）。 */
    boolean isEditorClockV2HoldingFrame() {
        return editorV2RoundEnded || editorV2Stopped;
    }

    /** 本帧是否 v2 终点帧（帧驱动按半开末帧求值）。 */
    boolean isEditorClockV2EndFrame() {
        return editorV2Round && editorV2EndFrame;
    }

    /** v2 终点帧的求值时间：有限终点按 {@link Math#nextDown(double)} 取半开末帧；协议读数仍是精确 end。 */
    double editorClockV2EvaluationTime() {
        Double end = editorV2End;
        return end != null ? Math.max(0.0, Math.nextDown(end)) : previewClock.seconds();
    }

    /** 编辑器实例的自然结束是否由本通道接管（外驱 / v2 轮次 / 停止后的静止持帧）。 */
    boolean suppressesEditorNaturalEnd() {
        return editorClockDriven || editorV2Round || editorV2Hold;
    }

    /** 轮次内定位钳位：下界 0，有限上界 end。 */
    private double clampEditorV2Time(double time) {
        double target = Math.max(0.0, time);
        if (editorV2End != null) target = Math.min(target, editorV2End);
        return target;
    }

    /**
     * 旧协议 / AUI 接管编辑器内容时退出 WebUI 外驱，不改变当前播放 / 暂停状态。
     * 旧协议接管即放弃 v2 轮次（不回调）；同一所有者 / 同文档热更新改走 {@link #pushScript(String)}，
     * 该路径本身保留轮次与时钟。
     */
    void leaveEditorClock() {
        clearEditorV2Round();
        editorClockDriven = false;
        externalSyncArmed = false;
        authoritativeEditorTime = 0.0;
        previewClock.freeze();
    }

    /**
     * 暂停求值头：权威时钟保持精确终点，但有限内容终点按半开区间归到最后可展示位置。
     * 使用 {@link Math#nextDown(double)}，避免任意 epsilon 改变真实帧或提前把账本标成 done。
     */
    private static double pausedEvaluationTime(PlaybackInstance instance, double seconds) {
        if (!instance.player().executions().hasFiniteContentEnd()) return seconds;
        double contentEnd = instance.player().executions().contentEnd();
        if (seconds < contentEnd) return seconds;
        return Math.max(0.0, Math.nextDown(contentEnd));
    }

    /** 新轮 / 替换轮：装载草稿并立即以精确起点推进一次（零秒开播在此纳入第 0 秒）。 */
    private void startPreviewEvents(CinematicScript script, double startSeconds) {
        try {
            previewEvents.start(script, startSeconds);
            previewEvents.advance(startSeconds, previewCommandSink);
        } catch (RuntimeException e) {
            ErrorLog.logRateLimited("Editor", "preview:event-start", 5000L,
                    "编辑器 EVENT 轮次启动异常（本轮不执行事件）", e);
            previewEvents.clear();
        }
    }

    /** 同文档热更新：只替换事件草稿，保留已扫描位置；无活动轮次时为空操作。 */
    private void updatePreviewEvents(CinematicScript script) {
        try {
            previewEvents.update(script);
        } catch (RuntimeException e) {
            ErrorLog.logRateLimited("Editor", "preview:event-update", 5000L,
                    "编辑器 EVENT 草稿更新异常（保留现有轮次）", e);
        }
    }

    /** 连续区间扫描：逐条事件交给命令下行；异常只跳过本次推进，不打断时钟。 */
    private void advancePreviewEvents(double toSeconds) {
        if (!Double.isFinite(toSeconds)) return;
        try {
            previewEvents.advance(toSeconds, previewCommandSink);
        } catch (RuntimeException e) {
            ErrorLog.logRateLimited("Editor", "preview:event-advance", 5000L,
                    "编辑器 EVENT 推进异常（本次跳过）", e);
        }
    }

    /** 显式定位：开区间移动事件游标；异常只跳过本次定位。 */
    private void seekPreviewEvents(double targetSeconds) {
        try {
            previewEvents.seek(targetSeconds);
        } catch (RuntimeException e) {
            ErrorLog.logRateLimited("Editor", "preview:event-seek", 5000L,
                    "编辑器 EVENT 定位异常（本次跳过）", e);
        }
    }

    /**
     * EVENT 命令下行：使用当前 LocalPlayer 的原版连接发送，交回原版命令反馈。
     *
     * <p>命令文本按正式 EVENT 入口的约定拆 {@code &&} 分段；发送前去掉前导斜杠，
     * 再以 {@code /} 前缀经 {@link NetHandlerPlayClient#sendPacket} 发送 {@link CPacketChatMessage}
     * （1.12.2 服务端按前导斜杠区分命令与聊天）。
     * 不记录命令原文（审计口径）。</p>
     */
    private void sendPreviewCommand(String command) {
        if (command == null || command.isEmpty()) return;
        Minecraft minecraft = Minecraft.getMinecraft();
        if (minecraft.player == null) return;
        NetHandlerPlayClient connection = minecraft.player.connection;
        if (connection == null) return;
        int start = 0;
        while (start <= command.length()) {
            int separator = command.indexOf("&&", start);
            int end = separator < 0 ? command.length() : separator;
            String part = command.substring(start, end).trim();
            if (part.startsWith("/")) part = part.substring(1).trim();
            if (!part.isEmpty()) {
                try {
                    connection.sendPacket(new CPacketChatMessage("/" + part));
                } catch (RuntimeException e) {
                    ErrorLog.logRateLimited("Editor", "preview:event-send", 5000L,
                            "编辑器 EVENT 命令发送失败（命令长度=" + part.length() + "）", e);
                }
            }
            if (separator < 0) break;
            start = separator + 2;
        }
    }

    private static void alignExternalAudio(PlaybackInstance instance, double seconds) {
        instance.player().repositionAudio(seconds);
        if (instance.player().isSuspended()) {
            instance.player().pauseAudio();
        } else {
            instance.player().resumeAudio();
        }
    }

    private static boolean isValidEditorTime(double seconds) {
        return Double.isFinite(seconds) && seconds >= 0.0;
    }

    /** 编辑器播放不做宏观循环：循环是运行时播放控制，编辑器按真实时间线播放（不展开也不折叠）。 */
    private static void disableMacroLoop(PlaybackInstance instance) {
        if (instance != null) instance.player().setMacroLoopAllowed(false);
    }
}
