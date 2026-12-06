package com.immersivecinematics.immersive_cinematics.camera;

import com.immersivecinematics.immersive_cinematics.api.editor.EditorPushResult;
import com.immersivecinematics.immersive_cinematics.script.CinematicScript;
import com.immersivecinematics.immersive_cinematics.script.ScriptParser;
import com.immersivecinematics.immersive_cinematics.script.ScriptValidator;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import com.immersivecinematics.immersive_cinematics.util.PreviewClock;

import java.util.List;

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

    /** 最近一次推送的编辑器脚本；解析失败时保持原值。 */
    private CinematicScript previewScript;

    /** 编辑器播放实例（列表末位）；无实例时为 {@code null}。 */
    private PlaybackInstance previewInstance = null;

    /** 预览相机是否已初始化（首次进入预览时从玩家位置起步，之后重启不重置）。 */
    private boolean previewInitialized = false;

    /** 编辑器拖拽直控标志（直控期间轨道写入被跳过，相机由编辑器直驱）。 */
    private boolean previewDirectControl = false;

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
        previewClock.freeze();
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
        List<String> issues;
        try {
            issues = ScriptValidator.validate(jsonContent);
        } catch (RuntimeException e) {
            ErrorLog.logRateLimited("Editor", "preview:push-script:validate", 5000L,
                    "编辑器脚本校验异常（json 长度=" + (jsonContent == null ? 0 : jsonContent.length())
                            + "）：保留上一次可用脚本", e);
            return EditorPushResult.failure(List.of(), "validate failed: " + briefMessage(e));
        }
        if (!ScriptValidator.errorsOf(issues).isEmpty()) {
            return EditorPushResult.failure(issues, "validate failed");
        }

        CinematicScript script;
        try {
            script = ScriptParser.parse(jsonContent);
        } catch (Exception e) {
            // 编辑器边界：解析/应用失败保留上一次可用脚本，编辑器继续可用（限频留全栈供定位）
            ErrorLog.logRateLimited("Editor", "preview:push-script", 5000L,
                    "编辑器脚本应用失败（json 长度=" + (jsonContent == null ? 0 : jsonContent.length())
                            + "）：保留上一次可用脚本", e);
            return EditorPushResult.failure(issues, "parse failed: " + briefMessage(e));
        }
        try {
            return applyPreviewScript(script, issues);
        } catch (RuntimeException e) {
            ErrorLog.logRateLimited("Editor", "preview:push-script:apply", 5000L,
                    "编辑器脚本装载失败（json 长度=" + (jsonContent == null ? 0 : jsonContent.length())
                            + "）：保留上一次可用脚本", e);
            return EditorPushResult.failure(issues, "apply failed: " + briefMessage(e));
        }
    }

    /** 缓存脚本并在编辑器播放激活时同步到编辑器实例（新建 / 增量替换 + 播放头对齐 + 音频态）。 */
    private EditorPushResult applyPreviewScript(CinematicScript script, List<String> issues) {
        if (script == null) return EditorPushResult.failure(issues, "empty script");
        // 编辑内容照常缓存;编辑器播放已激活且已有脚本时保持激活(编辑即预览)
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
            previewScript = script;
            disableMacroLoop(instance);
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
        } else {
            previewScript = script;
        }
        return EditorPushResult.success(issues);
    }

    /** 失败短句：单行化并截断，避免把整段堆栈塞进回执 reason。 */
    private static String briefMessage(Throwable e) {
        String message = e.getMessage();
        if (message == null || message.isBlank()) return e.getClass().getSimpleName();
        message = message.replace('\n', ' ').replace('\r', ' ').trim();
        return message.length() <= 200 ? message : message.substring(0, 200) + "...";
    }

    /**
     * 编辑器定位（seek）：编辑器播放头跳到 {@code seconds} 秒并保持编辑器播放激活、暂停。
     * 只作用于编辑器实例；游戏共享虚拟时钟不被改写（两实例各自计时）。
     */
    void setTime(double seconds) {
        // 编辑器播放定位:始终激活并显示对应帧的相机视角(终止后点关键帧/拖播放头即时可见)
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

    /** 旧协议 / AUI 接管编辑器内容时退出 WebUI 外驱，不改变当前播放 / 暂停状态。 */
    void leaveEditorClock() {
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
