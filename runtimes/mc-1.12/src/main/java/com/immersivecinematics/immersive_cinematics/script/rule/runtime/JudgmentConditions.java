package com.immersivecinematics.immersive_cinematics.script.rule.runtime;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.immersivecinematics.immersive_cinematics.client.rule.ClientConditions;
import com.immersivecinematics.immersive_cinematics.client.rule.FactSource;
import com.immersivecinematics.immersive_cinematics.script.object.ObjectFormatException;
import com.immersivecinematics.immersive_cinematics.script.rule.RuleDefinition;
import com.immersivecinematics.immersive_cinematics.script.schema.JudgmentRegistry;
import com.immersivecinematics.immersive_cinematics.spi.JudgmentContext;

import java.util.Map;

/**
 * 规则条件树的判定感知求值：只接管含 {@code type=judgment} 的条件树。
 *
 * <p>编译期（{@link RuleRuntime#sync}）把条件树拆成组合器节点 + 叶子节点：判定叶子走
 * {@link JudgmentRegistry}；其余叶子预先生成「顶层形态」的只读对象，求值时整叶委托
 * {@link ClientConditions#evaluate}——内置判定源的类型 / 区间 / 短路语义仍由同一实现负责。
 * 不含判定的条件树不会进入本类（{@link RuleDefinition#hasJudgmentConditions()} 为 false），
 * 帧内路径与改造前逐位一致。</p>
 *
 * <p>分配契约：编译只在 {@code sync}（脚本装载 / 实例重建）发生；稳态帧不解析 JSON、不建集合。
 * 编译失败（只可能是程序化构造的非法判定树，解析期已拒绝）由 {@link RuleRuntime#sync} 捕获并
 * 写入 {@link #NEVER}：整条条件树永不成立，不回落 {@link ClientConditions} 的内置求值。
 * 线程契约：仅客户端主线程（与 {@link RuleRuntime} 相同）。</p>
 */
final class JudgmentConditions {

    /** 编译后的条件树；{@code rule} 携带绑定 / 片段局部时间 / 实例事实。 */
    interface Plan {
        boolean test(ClientConditions.Context context, double localTime, FactSource facts,
                     JudgmentContext.Rule rule);

        /**
         * 是否为编译失败的占位计划（{@link #NEVER}）：恒不满足，且帧内不需要判定上下文。
         * 正常编译的计划一律 {@code false}。
         */
        default boolean never() {
            return false;
        }
    }

    private interface Node {
        boolean test(ClientConditions.Context context, double localTime, FactSource facts,
                     JudgmentContext.Rule rule);
    }

    private static final Node FALSE = (context, localTime, facts, rule) -> false;

    /**
     * 编译失败（程序化构造的非法判定树）的占位计划：整条条件树恒不满足。
     *
     * <p>不能退回 {@link ClientConditions} 的内置求值：{@code any} 的内置兄弟会把非法判定树变真，
     * 与「非法判定按永不成立处理」的契约相悖。计划不读上下文，{@link #never()} 让帧内连
     * {@link JudgmentContext.Rule} 都不新建（稳态零分配）。</p>
     */
    private static final class Never implements Plan {
        @Override
        public boolean test(ClientConditions.Context context, double localTime, FactSource facts,
                            JudgmentContext.Rule rule) {
            return false;
        }

        @Override
        public boolean never() {
            return true;
        }
    }

    /** 可复用单例：{@link RuleRuntime#sync} 编译失败时写入（每绑定一个槽位，不按帧分配）。 */
    static final Plan NEVER = new Never();

    private static final int MAX_DEPTH = ClientConditions.MAX_COMBINATION_DEPTH;

    private JudgmentConditions() {}

    /** 编译规则条件根；{@code null} 树视为恒不满足。 */
    static Plan compile(JsonObject condition) {
        return new Compiled(compileRoot(condition));
    }

    private static final class Compiled implements Plan {
        private final Node root;

        Compiled(Node root) {
            this.root = root;
        }

        @Override
        public boolean test(ClientConditions.Context context, double localTime, FactSource facts,
                            JudgmentContext.Rule rule) {
            return root.test(context, localTime, facts, rule);
        }
    }

    /** 委托叶：{@code rootForm} 是顶层形态（{@code type} 与数据字段平级）的只读对象。 */
    private static final class Delegate implements Node {
        private final JsonObject rootForm;

        Delegate(JsonObject rootForm) {
            this.rootForm = rootForm;
        }

        @Override
        public boolean test(ClientConditions.Context context, double localTime, FactSource facts,
                            JudgmentContext.Rule rule) {
            return ClientConditions.evaluate(rootForm, context, localTime, facts);
        }
    }

    /** 判定叶：编译期已归一为 {@link JudgmentRegistry.Prepared}，帧内直接调用回调。 */
    private static final class JudgmentLeaf implements Node {
        private final JudgmentRegistry.Prepared prepared;

        JudgmentLeaf(JudgmentRegistry.Prepared prepared) {
            this.prepared = prepared;
        }

        @Override
        public boolean test(ClientConditions.Context context, double localTime, FactSource facts,
                            JudgmentContext.Rule rule) {
            return prepared.test(rule);
        }
    }

    /** 组合器：{@code all_of} 首个不满足短路，{@code any} 首个满足短路（与内置实现同口径）。 */
    private static final class Combination implements Node {
        private final Node[] nodes;
        private final boolean allOf;

        Combination(Node[] nodes, boolean allOf) {
            this.nodes = nodes;
            this.allOf = allOf;
        }

        @Override
        public boolean test(ClientConditions.Context context, double localTime, FactSource facts,
                            JudgmentContext.Rule rule) {
            for (Node node : nodes) {
                boolean hit = node.test(context, localTime, facts, rule);
                if (allOf && !hit) return false;
                if (!allOf && hit) return true;
            }
            return allOf;
        }
    }

    // ======================================================================
    // 编译
    // ======================================================================

    private static Node compileRoot(JsonObject node) {
        if (node == null) return FALSE;
        String type = string(node, "type");
        if (type == null) return FALSE;
        if (JudgmentRegistry.TYPE.equals(type)) {
            return judgmentLeaf(node);
        }
        if ("all_of".equals(type) || "any".equals(type)) {
            return combination(node.get("list"), "all_of".equals(type), 1);
        }
        return new Delegate(node);
    }

    private static Node compileChild(JsonObject node, int depth) {
        if (node == null) return FALSE;
        String type = string(node, "type");
        if (type == null) return FALSE;
        if (JudgmentRegistry.TYPE.equals(type)) {
            return judgmentLeaf(node);
        }
        if ("all_of".equals(type) || "any".equals(type)) {
            if (depth >= MAX_DEPTH) return FALSE;
            JsonObject data = object(node.get("conditions"));
            if (data == null) return FALSE;
            return combination(data.get("list"), "all_of".equals(type), depth + 1);
        }
        JsonObject data = object(node.get("conditions"));
        return new Delegate(data == null ? typeOnly(type) : rootForm(type, data));
    }

    private static Node judgmentLeaf(JsonObject node) {
        JsonObject data = object(node.get("conditions"));
        if (data == null) {
            // 结构非法（解析期已拒绝；程序化构造才会到）→ 整条树按编译失败处理，不静默当 false 叶。
            throw new ObjectFormatException("rule.condition.conditions",
                    "缺失或不是对象（判定条件 {id, args}）");
        }
        return new JudgmentLeaf(JudgmentRegistry.prepare(data, "rule.condition"));
    }

    private static Node combination(JsonElement listElement, boolean allOf, int depth) {
        if (listElement == null || !listElement.isJsonArray()) return FALSE;
        JsonArray list = listElement.getAsJsonArray();
        if (list.size() == 0) return FALSE;
        Node[] nodes = new Node[list.size()];
        for (int i = 0; i < list.size(); i++) {
            JsonElement element = list.get(i);
            nodes[i] = element != null && element.isJsonObject()
                    ? compileChild(element.getAsJsonObject(), depth)
                    : FALSE;
        }
        return new Combination(nodes, allOf);
    }

    /** 嵌套叶的数据体 → 顶层形态（{@code type} + 数据字段），只在编译期分配一次。 */
    private static JsonObject rootForm(String type, JsonObject data) {
        JsonObject root = new JsonObject();
        for (Map.Entry<String, JsonElement> entry : data.entrySet()) {
            root.add(entry.getKey(), entry.getValue());
        }
        root.addProperty("type", type);
        return root;
    }

    /** 缺失数据体的嵌套叶：与内置实现「空数据对象」等价（所有内置叶均不满足）。 */
    private static JsonObject typeOnly(String type) {
        JsonObject root = new JsonObject();
        root.addProperty("type", type);
        return root;
    }

    private static String string(JsonObject object, String key) {
        if (object == null || !object.has(key)) return null;
        JsonElement element = object.get(key);
        return element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()
                ? element.getAsString() : null;
    }

    private static JsonObject object(JsonElement element) {
        return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
    }
}
