package com.immersivecinematics.immersive_cinematics.trigger.server;

import com.immersivecinematics.immersive_cinematics.spi.ListenStrategy;
import com.immersivecinematics.immersive_cinematics.spi.TriggerType;
import com.immersivecinematics.immersive_cinematics.trigger.server.evaluator.Evaluators;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 触发器类型注册表：按 id 全局登记 {@link TriggerType}，脚本加载与规则求值都从这里查类型。
 * 静态表不加同步：只在服务端初始化阶段写，运行期只读。
 *
 * <p>内置 {@code judgment} 类型是本机单例（第三方判定的统一触发器入口），常驻且受保护：
 * {@link #register} 不能覆盖它，{@link #clear} 也不会移除它——注册表清空后判定触发器仍可加载。</p>
 */
public class TriggerRegistry {

    /** 第三方判定的触发器类型 id（与 {@code JudgmentRegistry.TYPE} 同值）。 */
    public static final String JUDGMENT = "judgment";

    /** 判定触发器是轮询类（服务端每 tick 按生效间隔求值），默认 5 tick；脚本 / 触发器可覆盖。 */
    private static final TriggerType JUDGMENT_TYPE = new TriggerType(JUDGMENT, ListenStrategy.POLLING, 5,
            (player, conditions, ctx) -> Evaluators.evaluateJudgment(player, conditions, ctx));

    private static final Map<String, TriggerType> TYPES = new HashMap<>();

    /** 登记一个类型；同 id 后注册者覆盖先注册者（内置 {@code judgment} 受保护，不可覆盖）。 */
    public static void register(TriggerType type) {
        if (type == null || JUDGMENT.equals(type.getId())) return;
        TYPES.put(type.getId(), type);
    }

    /** 按 id 取类型；未注册返回 {@code null}（调用方须按“该触发器永不命中”处理）。 */
    public static TriggerType get(String typeId) {
        if (JUDGMENT.equals(typeId)) return JUDGMENT_TYPE;
        return TYPES.get(typeId);
    }

    /** 全部已注册类型（不可变快照，内置 {@code judgment} 在前；遍历期间可安全注册）。 */
    public static Collection<TriggerType> getAll() {
        List<TriggerType> all = new ArrayList<>(TYPES.size() + 1);
        all.add(JUDGMENT_TYPE);
        all.addAll(TYPES.values());
        return Collections.unmodifiableList(all);
    }

    /** 清空第三方类型注册表；内置 {@code judgment} 始终可用（判定注册不受影响）。 */
    public static void clear() {
        TYPES.clear();
    }
}
