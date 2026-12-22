package com.immersivecinematics.immersive_cinematics.trigger.server;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import com.immersivecinematics.immersive_cinematics.script.ContinuitySpec;
import com.immersivecinematics.immersive_cinematics.script.ScriptParser;
import com.immersivecinematics.immersive_cinematics.script.TriggerRequirement;
import com.immersivecinematics.immersive_cinematics.script.schema.JudgmentRegistry;
import com.immersivecinematics.immersive_cinematics.spi.TriggerType;
import com.immersivecinematics.immersive_cinematics.trigger.server.action.TriggerAction;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;

import java.util.Collections;
import java.util.List;

/**
 * 一条已注册的触发器：脚本 + 触发器 id + 类型 + 条件 + 动作，是 {@code TriggerEngine} 索引与调度的单位。
 * 不可变快照：脚本重载时整体重建，运行期只读。
 */
public class TriggerRegistration {

    private final String scriptId;
    private final String triggerId;
    private final TriggerType type;
    private final JsonObject conditions;
    private final JsonObject exitConditions;
    private final List<TriggerAction> actions;
    private final boolean repeatable;
    private final int delayMs;
    private final boolean onEnter;
    private final float exitBuffer;
    /** 前置条件：AND 语义，全部满足才允许触发；空 = 无前置 */
    private final List<TriggerRequirement> requires;
    /** 生效轮询间隔（tick）：轮询类 ≥ 1，事件驱动类 = 0（不入桶） */
    private final int effectivePollInterval;
    /** 连续语义开关（扫掠 / 停留 / 事件子条件窗口）；{@link ContinuitySpec#DEFAULT} = 关闭，走旧点判定路径 */
    private final ContinuitySpec continuity;
    /** 判定计划：只对含判定的触发器存在（注册期编译一次，运行期零 JSON 解析） */
    private final JudgmentRegistry.Plan judgmentPlan;
    /**
     * 判定计划绑定失败：程序化构造的非法判定 / 非法传输键。为 {@code true} 时整个触发器必须永不命中，
     * 运行期不得回落到类型求值器（否则 {@code any} 的健康兄弟条件会把「永不命中」变成命中）。
     */
    private final boolean judgmentPlanInvalid;

    /** 最简构造：无延迟、非 on_enter、无外扩、无退出条件、无前置。 */
    public TriggerRegistration(String scriptId, String triggerId, TriggerType type,
                                JsonObject conditions, List<TriggerAction> actions,
                                boolean repeatable) {
        this(scriptId, triggerId, type, conditions, actions, repeatable, 0, false, 0f, null, null);
    }

    /** 增加命中后的延迟（毫秒）。 */
    public TriggerRegistration(String scriptId, String triggerId, TriggerType type,
                                JsonObject conditions, List<TriggerAction> actions,
                                boolean repeatable, int delayMs) {
        this(scriptId, triggerId, type, conditions, actions, repeatable, delayMs, false, 0f, null, null);
    }

    /** 增加 on_enter 语义（只在进入瞬间触发）。 */
    public TriggerRegistration(String scriptId, String triggerId, TriggerType type,
                                JsonObject conditions, List<TriggerAction> actions,
                                boolean repeatable, int delayMs, boolean onEnter) {
        this(scriptId, triggerId, type, conditions, actions, repeatable, delayMs, onEnter, 0f, null, null);
    }

    /** 增加离开外扩与退出条件（离开复位判定用）。 */
    public TriggerRegistration(String scriptId, String triggerId, TriggerType type,
                                JsonObject conditions, List<TriggerAction> actions,
                                boolean repeatable, int delayMs, boolean onEnter, float exitBuffer, JsonObject exitConditions) {
        this(scriptId, triggerId, type, conditions, actions, repeatable, delayMs, onEnter, exitBuffer, exitConditions, null);
    }

    /** 增加前置条件；生效间隔缺省 = 类型级默认（{@link TriggerType#getPollInterval()}）。 */
    public TriggerRegistration(String scriptId, String triggerId, TriggerType type,
                                JsonObject conditions, List<TriggerAction> actions,
                                boolean repeatable, int delayMs, boolean onEnter, float exitBuffer, JsonObject exitConditions,
                                List<TriggerRequirement> requires) {
        this(scriptId, triggerId, type, conditions, actions, repeatable, delayMs, onEnter, exitBuffer, exitConditions,
                requires, type.getPollInterval());
    }

    /** 全参构造：{@code effectivePollInterval} 由脚本级 / 触发器级覆盖解析后传入。 */
    public TriggerRegistration(String scriptId, String triggerId, TriggerType type,
                                JsonObject conditions, List<TriggerAction> actions,
                                boolean repeatable, int delayMs, boolean onEnter, float exitBuffer, JsonObject exitConditions,
                                List<TriggerRequirement> requires, int effectivePollInterval) {
        this(scriptId, triggerId, type, conditions, actions, repeatable, delayMs, onEnter, exitBuffer, exitConditions,
                requires, effectivePollInterval, ContinuitySpec.DEFAULT);
    }

    /** 全参构造 + 连续语义：{@code continuity} 由触发器声明的 {@code continuity} 对象解析而来。 */
    public TriggerRegistration(String scriptId, String triggerId, TriggerType type,
                                JsonObject conditions, List<TriggerAction> actions,
                                boolean repeatable, int delayMs, boolean onEnter, float exitBuffer, JsonObject exitConditions,
                                List<TriggerRequirement> requires, int effectivePollInterval, ContinuitySpec continuity) {
        this.scriptId = scriptId;
        this.triggerId = triggerId;
        this.type = type;
        UnwrappedConditions unwrapped = unwrapConditions(type, conditions);
        this.conditions = unwrapped.conditions();
        CompiledJudgmentPlan compiled = compileJudgmentPlan(type, this.conditions);
        this.judgmentPlan = compiled.plan();
        this.judgmentPlanInvalid = unwrapped.invalid() || compiled.invalid();
        this.exitConditions = exitConditions;
        this.actions = actions;
        this.repeatable = repeatable;
        this.delayMs = delayMs;
        this.onEnter = onEnter;
        this.exitBuffer = exitBuffer;
        this.requires = requires != null ? requires : Collections.<TriggerRequirement>emptyList();
        this.effectivePollInterval = effectivePollInterval;
        this.continuity = continuity != null ? continuity : ContinuitySpec.DEFAULT;
    }

    /** 触发器所属脚本 id。 */
    public String getScriptId() { return scriptId; }
    /** 脚本内唯一的触发器 id（non-repeatable 去重键的一半）。 */
    public String getTriggerId() { return triggerId; }
    /** 触发器类型：提供求值器与监听策略。 */
    public TriggerType getType() { return type; }
    /** 触发条件 JSON，原样交给类型求值器。 */
    public JsonObject getConditions() { return conditions; }
    /** 离开复位条件；{@code null} = 直接用 inOriginal 布尔复位。 */
    public JsonObject getExitConditions() { return exitConditions; }
    /** 命中后依次执行的动作。 */
    public List<TriggerAction> getActions() { return actions; }
    /** 是否可重复触发；{@code false} 时按 (脚本, 触发器) 去重。 */
    public boolean isRepeatable() { return repeatable; }
    /** 命中后延迟执行动作的毫秒数；0 = 立即。 */
    public int getDelayMs() { return delayMs; }
    /** 是否只在“进入”瞬间触发（离开需复位后才可再次触发）。 */
    public boolean isOnEnter() { return onEnter; }
    /** 离开判定的区域外扩格数；0 = 不外扩。 */
    public float getExitBuffer() { return exitBuffer; }
    /** 前置条件（AND）；空 = 无前置。 */
    public List<TriggerRequirement> getRequires() { return requires; }
    /** 生效轮询间隔（tick）：轮询类 ≥ 1；事件驱动 = 0（不入桶） */
    public int getEffectivePollInterval() { return effectivePollInterval; }
    /** 连续语义开关；{@link ContinuitySpec#DEFAULT} = 未声明（旧点判定路径） */
    public ContinuitySpec getContinuity() { return continuity; }

    /** 判定计划；{@code null} = 该触发器不含判定（走原类型求值器）。绑定失败时同样为 {@code null}，见 {@link #isJudgmentPlanInvalid()}。 */
    public JudgmentRegistry.Plan getJudgmentPlan() { return judgmentPlan; }

    /** 判定计划绑定是否失败（程序化构造的非法判定 / 非法传输键）：为 {@code true} 时触发器必须永不命中。 */
    public boolean isJudgmentPlanInvalid() { return judgmentPlanInvalid; }

    /**
     * 还原判定条件树的原始 JSON：{@code ScriptParser} 在条件树含判定时额外携带
     * {@link ScriptParser#JUDGMENT_CONDITIONS_KEY}（完整 conditions 的字符串），因为
     * {@code ScriptManager} 的 Map 往返会丢 JSON null 与嵌套数组。只在绑定期解析一次；
     * 不含该键的普通触发器原样使用传入对象（既有行为不变）。键存在但不可用时返回空条件并标记
     * {@code invalid}，由调用方按永不命中处理。
     *
     * <p>1.12.2 适配：Gson 2.8 无 {@code JsonParser.parseString}，改用 {@code new JsonParser().parse}。</p>
     */
    private static UnwrappedConditions unwrapConditions(TriggerType type, JsonObject conditions) {
        if (conditions == null) return new UnwrappedConditions(new JsonObject(), false);
        // 传输键只在 judgment / 组合器上有效；其他类型即使作者误写同名键也保持原条件不动。
        String typeId = type != null ? type.getId() : null;
        if (!JudgmentRegistry.TYPE.equals(typeId) && !"all_of".equals(typeId) && !"any".equals(typeId)) {
            return new UnwrappedConditions(conditions, false);
        }
        JsonElement raw = conditions.get(ScriptParser.JUDGMENT_CONDITIONS_KEY);
        if (raw == null) return new UnwrappedConditions(conditions, false);
        if (!raw.isJsonPrimitive() || !raw.getAsJsonPrimitive().isString()) {
            ErrorLog.logRateLimited("Trigger", "judgment:transport", 5000L,
                    "判定条件传输键不是字符串，该触发器按永不命中处理（trigger=" + typeId + "）");
            return new UnwrappedConditions(new JsonObject(), true);
        }
        try {
            JsonElement parsed = new JsonParser().parse(raw.getAsString());
            if (parsed != null && parsed.isJsonObject()) {
                return new UnwrappedConditions(parsed.getAsJsonObject(), false);
            }
            ErrorLog.logRateLimited("Trigger", "judgment:transport", 5000L,
                    "判定条件传输键不是 JSON 对象，该触发器按永不命中处理（trigger=" + typeId + "）");
            return new UnwrappedConditions(new JsonObject(), true);
        } catch (JsonSyntaxException e) {
            ErrorLog.logRateLimited("Trigger", "judgment:transport", 5000L,
                    "判定条件传输键不是合法 JSON，该触发器按永不命中处理（trigger=" + typeId + "）", e);
            return new UnwrappedConditions(new JsonObject(), true);
        }
    }

    /**
     * 绑定期编译判定计划：校验 + 归一参数（只发生在脚本装载 / 重载，不在 tick 热路径）。
     * 解析层已校验同一棵树；这里针对传输后重新解析的节点再确认，并把结果带进运行期。
     * 编译失败时返回空计划并标记 {@code invalid}（触发器永不命中），而不是与「无判定」共用 null。
     */
    private static CompiledJudgmentPlan compileJudgmentPlan(TriggerType type, JsonObject conditions) {
        if (type == null) return new CompiledJudgmentPlan(null, false);
        try {
            return new CompiledJudgmentPlan(
                    JudgmentRegistry.compileTrigger(type.getId(), conditions, "trigger.conditions"), false);
        } catch (RuntimeException e) {
            // 解析 / 校验层已拦非法脚本；这里是程序化构造的兜底：只让该触发器永不命中，
            // 不抛到 ScriptManager（否则一颗坏触发器会拖垮同批所有健康触发器）。
            ErrorLog.logRateLimited("Trigger", "judgment:compile:" + type.getId(), 5000L,
                    "判定计划编译失败，该触发器按永不命中处理（type=" + type.getId() + "）: "
                            + e.getMessage(), e);
            return new CompiledJudgmentPlan(null, true);
        }
    }

    /** 传输键解码结果：{@code invalid} = 键存在但不可用，必须按永不命中处理。 */
    private static final class UnwrappedConditions {
        private final JsonObject conditions;
        private final boolean invalid;

        private UnwrappedConditions(JsonObject conditions, boolean invalid) {
            this.conditions = conditions;
            this.invalid = invalid;
        }

        private JsonObject conditions() {
            return conditions;
        }

        private boolean invalid() {
            return invalid;
        }
    }

    /** 判定计划编译结果：{@code invalid} = 条件树非法，计划为空且必须永不命中。 */
    private static final class CompiledJudgmentPlan {
        private final JudgmentRegistry.Plan plan;
        private final boolean invalid;

        private CompiledJudgmentPlan(JudgmentRegistry.Plan plan, boolean invalid) {
            this.plan = plan;
            this.invalid = invalid;
        }

        private JudgmentRegistry.Plan plan() {
            return plan;
        }

        private boolean invalid() {
            return invalid;
        }
    }
}
