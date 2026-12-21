package com.immersivecinematics.immersive_cinematics.script.schema;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.immersivecinematics.immersive_cinematics.script.object.ObjectFormatException;
import com.immersivecinematics.immersive_cinematics.script.track.TrackRegistry;
import com.immersivecinematics.immersive_cinematics.spi.Judgment;
import com.immersivecinematics.immersive_cinematics.spi.JudgmentContext;
import com.immersivecinematics.immersive_cinematics.spi.ObjectDef;
import com.immersivecinematics.immersive_cinematics.spi.PropertyMode;
import com.immersivecinematics.immersive_cinematics.spi.PropertyType;
import com.immersivecinematics.immersive_cinematics.spi.TrackTypeId;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import com.immersivecinematics.immersive_cinematics.util.FatalErrors;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 判定注册表：触发器与脚本级规则共用同一份第三方判定。
 *
 * <p>每条判定 = 命名空间 id（{@code modid:name}）+ {@link ObjectDef} 参数声明 + 求值回调。
 * 注册窗口与轨道注册共用 {@link TrackRegistry} 的冻结门（同一监视器），首个脚本解析后不可再注册。
 * 参数按对象 schema 的同一套 codec / 约束 / 默认值归一为不可变 {@code Map<String,Object>}：
 * 数值解码为 {@link Integer} 或 {@link Float}，枚举 / 引用 / 结构值原样按 {@code ObjectCodec} 口径解码；
 * 参数只能是 {@link PropertyMode#VALUE}（判定没有时间轴，不接受关键帧 / 事件）。</p>
 *
 * <p>脚本引用写法：{@code {"type":"judgment","conditions":{"id":"modid:name","args":{...}}}}。
 * 触发器顶层、{@code all_of} / {@code any} 子项和规则条件树（顶层或组合器子项）共用该结构。
 * 参数归一在注册 / 校验 / 播放开始时一次完成，结果由 {@link Prepared} 携带进运行时计划；
 * 稳态求值不解析 JSON、不重建集合、不查全局缓存。</p>
 *
 * <p>线程契约：注册只在模组初始化期（服务端 / 客户端各自的初始化线程）；求值随触发器轮询（服务端主线程）
 * 或规则帧（客户端主线程）。回调异常在 {@link Prepared#test} 内隔离（致命错误照常上抛）。</p>
 */
public final class JudgmentRegistry {

    /** 判定节点的类型名：触发器 / 规则条件树里的 {@code type}。 */
    public static final String TYPE = "judgment";

    /** 组合器嵌套上限（含顶层）；与 {@code Evaluators} / {@code ClientConditions} 的运行时上限同值。 */
    private static final int MAX_COMBINATION_DEPTH = 8;

    /** {@code modid:name}：小写命名空间 + 小写路径，避免与内置触发器 / 前置条件撞名。 */
    private static final Pattern ID_PATTERN = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    private static final String TYPE_KEY = "type";
    private static final String CONDITIONS_KEY = "conditions";
    private static final String LIST_KEY = "list";
    private static final String ID_KEY = "id";
    private static final String ARGS_KEY = "args";

    /** 注册表：只在初始化期写；{@link #READ} / {@link #SCHEMAS} 是安全发布的只读快照。 */
    private static final Map<String, Entry> ENTRIES = new LinkedHashMap<>();
    private static volatile Map<String, Entry> READ = Collections.emptyMap();
    private static volatile Map<String, Map<String, ObjectDef>> SCHEMAS = Collections.emptyMap();

    private static final String LOG_CATEGORY = "Judgment";
    private static final long LOG_INTERVAL_MS = 5000L;

    private static final class Entry {
        private final Map<String, ObjectDef> declarations;
        private final Judgment judgment;

        Entry(Map<String, ObjectDef> declarations, Judgment judgment) {
            this.declarations = declarations;
            this.judgment = judgment;
        }

        Map<String, ObjectDef> declarations() {
            return declarations;
        }

        Judgment judgment() {
            return judgment;
        }
    }

    private JudgmentRegistry() {}

    /**
     * 一个已归一的条件节点：id + 回调 + 不可变参数表。由 {@link #prepare} 在解析 / 注册期创建，
     * 运行期只调用 {@link #test}；不再解析 JSON、不再查表。
     */
    public static final class Prepared {
        private final String id;
        private final Judgment judgment;
        private final Map<String, Object> arguments;

        private Prepared(String id, Judgment judgment, Map<String, Object> arguments) {
            this.id = id;
            this.judgment = judgment;
            this.arguments = arguments;
        }

        /** 已注册判定 id。 */
        public String id() {
            return id;
        }

        /**
         * 执行回调。非致命异常隔离为 {@code false}（只跳过本次判定）；致命错误照常上抛。
         */
        public boolean test(JudgmentContext context) {
            try {
                return judgment.test(context, arguments);
            } catch (Throwable t) {
                FatalErrors.rethrowIfFatal(t);
                ErrorLog.logRateLimited(LOG_CATEGORY, "test:" + id, LOG_INTERVAL_MS,
                        "判定回调异常（id=" + id + "）：本次按不满足处理", t);
                return false;
            }
        }
    }

    /**
     * 触发器条件树的判定计划：顶层判定 + 组合器内每个判定叶子的已归一参数。
     * 由 {@link #compileTrigger} 在触发器注册时编译一次；只有含判定的触发器才持有计划。
     */
    public static final class Plan {
        private final Prepared direct;
        private final Map<JsonObject, Prepared> leaves;

        private Plan(Prepared direct, Map<JsonObject, Prepared> leaves) {
            this.direct = direct;
            this.leaves = leaves == null
                    ? Collections.emptyMap()
                    : Collections.unmodifiableMap(new IdentityHashMap<>(leaves));
        }

        /** 顶层 {@code type=judgment} 的已归一节点；组合器计划为 {@code null}。 */
        public Prepared direct() {
            return direct;
        }

        /** 组合器子项的已归一节点（按条件节点身份查找）；非判定叶子返回 {@code null}。 */
        public Prepared leaf(JsonObject judgmentNode) {
            return leaves.get(judgmentNode);
        }

        /** 是否没有任何可求值的判定（组合器里没有判定叶子）。 */
        public boolean isEmpty() {
            return direct == null && leaves.isEmpty();
        }
    }

    /**
     * 登记一条判定。
     *
     * @param id       命名空间 id（{@code modid:name}）
     * @param objects  参数声明（{@link PropertyMode#VALUE}；可为空表 = 无参数）
     * @param judgment 求值回调
     * @throws IllegalStateException    注册表已冻结（首个脚本解析后）
     * @throws IllegalArgumentException id / 声明 / 回调非法，或 id 重复
     */
    public static void register(String id, List<ObjectDef> objects, Judgment judgment) {
        // 与 TrackRegistry.freeze() 同一监视器：冻结与注册互斥，保证「首个脚本解析后不可注册」原子成立。
        synchronized (TrackRegistry.class) {
            TrackRegistry.requireRegistrationOpen();
            if (id == null || !ID_PATTERN.matcher(id).matches()) {
                throw new IllegalArgumentException("判定 id 必须是 modid:name 形式: " + id);
            }
            if (judgment == null) {
                throw new IllegalArgumentException("判定回调不能为 null: " + id);
            }
            if (objects == null) {
                throw new IllegalArgumentException("判定参数声明不能为 null: " + id);
            }
            Map<String, ObjectDef> declarations = ObjectSchemaValidator.indexDeclarations(objects);
            for (ObjectDef def : declarations.values()) {
                if (def.mode() != PropertyMode.VALUE) {
                    throw new IllegalArgumentException("判定参数只支持 mode=value（不接受关键帧 / 事件）: "
                            + id + "." + def.path() + " = " + def.mode());
                }
                if (def.type() == PropertyType.EVENT_RECORD) {
                    throw new IllegalArgumentException("判定参数不支持 event_record: " + id + "." + def.path());
                }
            }
            TrackTypeSchema schema = new TrackTypeSchema(declarations, Collections.emptyMap());
            List<String> issues = ObjectSchemaValidator.validateEntry(
                    TrackTypeId.of("judgment/" + id), schema);
            if (!issues.isEmpty()) {
                throw new IllegalArgumentException("判定参数 schema 自检失败: " + id + "\n"
                        + String.join("\n", issues));
            }
            ObjectSchemaValidator.validateDefaults(declarations);
            if (ENTRIES.putIfAbsent(id, new Entry(declarations, judgment)) != null) {
                throw new IllegalArgumentException("判定 id 已注册: " + id);
            }
            Map<String, Entry> read = new LinkedHashMap<>(ENTRIES);
            Map<String, Map<String, ObjectDef>> schemas = new LinkedHashMap<>(ENTRIES.size());
            for (Map.Entry<String, Entry> entry : read.entrySet()) {
                schemas.put(entry.getKey(), entry.getValue().declarations());
            }
            READ = Collections.unmodifiableMap(read);
            SCHEMAS = Collections.unmodifiableMap(schemas);
        }
    }

    /** 该 id 是否已注册。 */
    public static boolean isRegistered(String id) {
        return id != null && READ.containsKey(id);
    }

    /**
     * 已注册判定的参数声明快照（插入顺序 = 注册顺序）。
     *
     * @return 外层 / 内层均不可变；内层 key = 参数路径
     */
    public static Map<String, Map<String, ObjectDef>> schemas() {
        return SCHEMAS;
    }

    // ======================================================================
    // 编译 / 校验
    // ======================================================================

    /**
     * 编译触发器条件树：校验每个判定引用并归一参数。
     *
     * @param type       触发器类型
     * @param conditions 触发器 {@code conditions}
     * @param path       路径前缀（错误定位）
     * @return 含判定的计划；该触发器没有判定时返回 {@code null}
     * @throws ObjectFormatException 判定 id 未知 / 结构或参数非法
     */
    public static Plan compileTrigger(String type, JsonObject conditions, String path) {
        if (TYPE.equals(type)) {
            requireObject(conditions, path);
            return new Plan(prepare(conditions, path), null);
        }
        if (!"all_of".equals(type) && !"any".equals(type) || conditions == null) return null;
        Map<JsonObject, Prepared> leaves = new IdentityHashMap<>();
        boolean found = walkTriggerLeaves(conditions, path, 1, leaves);
        return found ? new Plan(null, leaves) : null;
    }

    /**
     * 校验触发器条件树里的判定引用，并报告树中是否含判定（ScriptParser 用同一次遍历决定是否携带原始 JSON）。
     *
     * @param type       触发器类型
     * @param conditions 触发器 {@code conditions}
     * @param path       {@code conditions} 的路径
     * @return {@code true} = 条件树含至少一个判定引用
     * @throws ObjectFormatException id 未知 / 结构非法 / 参数越界或缺失（路径精确到字段）
     */
    public static boolean validateTrigger(String type, JsonElement conditions, String path) {
        if (TYPE.equals(type)) {
            requireObject(conditions, path);
            prepare(conditions.getAsJsonObject(), path);
            return true;
        }
        if (!"all_of".equals(type) && !"any".equals(type)) return false;
        if (conditions == null || !conditions.isJsonObject()) return false;
        return walkTriggerLeaves(conditions.getAsJsonObject(), path, 1, null);
    }

    /** 校验规则条件树（顶层 + 任意组合器层）里的全部判定引用。 */
    public static void validateRule(JsonObject condition, String path) {
        validateRuleNode(condition, path, 1);
    }

    /** 规则条件树是否含判定引用（RuleDefinition 用它选择求值路径）。 */
    public static boolean containsRuleJudgment(JsonObject condition) {
        return scanRule(condition, 1);
    }

    /**
     * 把一条判定节点归一为可复用的 {@link Prepared}（解析 / 注册 / 播放开始时调用一次）。
     *
     * @throws ObjectFormatException id 未知 / 参数非法
     */
    public static Prepared prepare(JsonObject judgmentNode, String path) {
        if (judgmentNode == null) {
            throw new ObjectFormatException(path, "判定条件不能为空");
        }
        for (Map.Entry<String, JsonElement> entry : judgmentNode.entrySet()) {
            String key = entry.getKey();
            if (!ID_KEY.equals(key) && !ARGS_KEY.equals(key)) {
                throw new ObjectFormatException(path + "." + key, "未知键（判定只有 id / args）");
            }
        }
        String id = string(judgmentNode, ID_KEY);
        Entry entry = id == null ? null : READ.get(id);
        if (entry == null) {
            throw new ObjectFormatException(path + "." + ID_KEY, "未知判定: " + id);
        }
        Map<String, Object> arguments = decodeArguments(entry.declarations(),
                judgmentNode.get(ARGS_KEY), path + "." + ARGS_KEY);
        return new Prepared(id, entry.judgment(), arguments);
    }

    /**
     * 求值一个未编译的判定节点（直接调用 / 兜底路径）：每次调用都会归一参数。
     * 触发器正常运行与规则帧使用 {@link Prepared}，不经过这里。
     */
    public static boolean test(JsonObject judgmentNode, JudgmentContext context, String path) {
        Prepared prepared;
        try {
            prepared = prepare(judgmentNode, path);
        } catch (RuntimeException e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited(LOG_CATEGORY, "prepare:" + path, LOG_INTERVAL_MS,
                    "判定条件非法（" + path + "）：" + e.getMessage() + "；本次按不满足处理");
            return false;
        }
        return prepared.test(context);
    }

    // ======================================================================
    // 校验内部
    // ======================================================================

    /**
     * 沿触发器组合器结构遍历判定叶子；{@code out != null} 时收集计划，否则只校验。
     * 嵌套深度与 {@code Evaluators} 的运行时上限一致：父组合器深度用尽后不再下钻。
     */
    private static boolean walkTriggerLeaves(JsonObject combination, String path, int depth,
                                             Map<JsonObject, Prepared> out) {
        JsonElement listElement = combination.get(LIST_KEY);
        if (listElement == null || !listElement.isJsonArray()) return false;
        JsonArray list = listElement.getAsJsonArray();
        boolean found = false;
        for (int i = 0; i < list.size(); i++) {
            String childPath = path + "." + LIST_KEY + "[" + i + "]";
            JsonElement child = list.get(i);
            if (child == null || !child.isJsonObject()) continue;
            JsonObject node = child.getAsJsonObject();
            String type = string(node, TYPE_KEY);
            if (TYPE.equals(type)) {
                JsonObject data = object(node.get(CONDITIONS_KEY));
                if (data == null) {
                    throw new ObjectFormatException(childPath + "." + CONDITIONS_KEY,
                            "缺失或不是对象（判定条件 {id, args}）");
                }
                Prepared prepared = prepare(data, childPath + "." + CONDITIONS_KEY);
                if (out != null) out.put(data, prepared);
                found = true;
            } else if ("all_of".equals(type) || "any".equals(type)) {
                if (depth >= MAX_COMBINATION_DEPTH) continue;
                JsonObject data = object(node.get(CONDITIONS_KEY));
                if (data != null && walkTriggerLeaves(data, childPath + "." + CONDITIONS_KEY, depth + 1, out)) {
                    found = true;
                }
            }
        }
        return found;
    }

    private static void validateRuleNode(JsonObject node, String path, int depth) {
        if (node == null) return;
        String type = string(node, TYPE_KEY);
        if (TYPE.equals(type)) {
            JsonObject data = object(node.get(CONDITIONS_KEY));
            if (data == null) {
                throw new ObjectFormatException(path + "." + CONDITIONS_KEY,
                        "缺失或不是对象（判定条件 {id, args}）");
            }
            prepare(data, path + "." + CONDITIONS_KEY);
            return;
        }
        if (!"all_of".equals(type) && !"any".equals(type)) return;
        if (depth > MAX_COMBINATION_DEPTH) return;
        // 顶层组合器：list 在节点上；嵌套组合器：list 在 conditions 内。非 judgment 的结构
        // 继续交给既有校验器；这里只沿能到达判定的那一层扫描，避免改变内置条件的解析宽容度。
        JsonElement rootList = node.get(LIST_KEY);
        if (rootList != null && rootList.isJsonArray()) {
            validateRuleList(rootList.getAsJsonArray(), path + "." + LIST_KEY, depth);
        }
        JsonObject data = object(node.get(CONDITIONS_KEY));
        if (data != null) {
            JsonElement nestedList = data.get(LIST_KEY);
            if (nestedList != null && nestedList.isJsonArray()) {
                validateRuleList(nestedList.getAsJsonArray(),
                        path + "." + CONDITIONS_KEY + "." + LIST_KEY, depth);
            }
        }
    }

    private static void validateRuleList(JsonArray list, String path, int depth) {
        for (int i = 0; i < list.size(); i++) {
            JsonElement child = list.get(i);
            String childPath = path + "[" + i + "]";
            if (child == null || !child.isJsonObject()) continue;
            JsonObject node = child.getAsJsonObject();
            String type = string(node, TYPE_KEY);
            if (TYPE.equals(type)) {
                JsonObject data = object(node.get(CONDITIONS_KEY));
                if (data == null) {
                    throw new ObjectFormatException(childPath + "." + CONDITIONS_KEY,
                            "缺失或不是对象（判定条件 {id, args}）");
                }
                prepare(data, childPath + "." + CONDITIONS_KEY);
            } else if ("all_of".equals(type) || "any".equals(type)) {
                if (depth >= MAX_COMBINATION_DEPTH) continue;
                JsonObject data = object(node.get(CONDITIONS_KEY));
                if (data == null) continue;
                JsonElement nestedList = data.get(LIST_KEY);
                if (nestedList != null && nestedList.isJsonArray()) {
                    validateRuleList(nestedList.getAsJsonArray(),
                            childPath + "." + CONDITIONS_KEY + "." + LIST_KEY, depth + 1);
                }
            }
        }
    }

    // ======================================================================
    // 参数归一
    // ======================================================================

    /**
     * 参数归一：未知键 / 类型 / 枚举 / 范围 / requires / 必填 / 默认值一次算清。
     * 返回声明顺序的不可变表；未提供且无默认的可选参数不出现。
     */
    private static Map<String, Object> decodeArguments(Map<String, ObjectDef> declarations,
                                                       JsonElement argsElement, String path) {
        JsonObject args = new JsonObject();
        if (argsElement != null && !argsElement.isJsonNull()) {
            if (!argsElement.isJsonObject()) {
                throw new ObjectFormatException(path, "需要对象（判定参数）");
            }
            args = argsElement.getAsJsonObject();
        }
        for (Map.Entry<String, JsonElement> entry : args.entrySet()) {
            String key = entry.getKey();
            if (!declarations.containsKey(key)) {
                throw new ObjectFormatException(path + "." + key, "未知参数（可用: "
                        + String.join(", ", declarations.keySet()) + "）");
            }
        }

        Map<String, Object> resolved = new LinkedHashMap<>();
        Set<String> done = new LinkedHashSet<>();
        Set<String> absent = new LinkedHashSet<>();
        Set<String> visiting = new LinkedHashSet<>();
        for (String name : declarations.keySet()) {
            resolveArgument(name, declarations, args, path, resolved, done, absent, visiting);
        }

        Map<String, Object> ordered = new LinkedHashMap<>(declarations.size());
        for (String name : declarations.keySet()) {
            if (resolved.containsKey(name)) ordered.put(name, resolved.get(name));
        }
        return Collections.unmodifiableMap(ordered);
    }

    private static void resolveArgument(String name, Map<String, ObjectDef> declarations, JsonObject args,
                                        String path, Map<String, Object> resolved, Set<String> done,
                                        Set<String> absent, Set<String> visiting) {
        if (done.contains(name) || absent.contains(name)) return;
        if (!visiting.add(name)) {
            throw new ObjectFormatException(path + "." + name, "requires 形成循环依赖");
        }
        ObjectDef def = declarations.get(name);
        String valuePath = path + "." + name;

        if (def.requires() != null) {
            String required = requiresTarget(def.requires(), valuePath);
            if (declarations.containsKey(required)) {
                resolveArgument(required, declarations, args, path, resolved, done, absent, visiting);
            }
            boolean satisfied = ObjectSchemaValidator.requirementMet(def, resolved::get);
            if (!satisfied) {
                if (args.has(name)) {
                    throw new ObjectFormatException(valuePath,
                            "写了但前置条件不满足（requires=" + def.requires() + "）");
                }
                visiting.remove(name);
                absent.add(name);
                return;
            }
        }

        boolean present = args.has(name);
        Object value;
        if (present) {
            value = ObjectSchemaValidator.readValue(def, args.get(name), valuePath);
        } else if (def.defaultValue() != null) {
            value = ObjectSchemaValidator.defaultValue(def, valuePath);
            present = true;
        } else if (def.required()) {
            throw new ObjectFormatException(valuePath, "缺失必填参数（无默认值）");
        } else {
            value = null;
        }

        visiting.remove(name);
        if (present) {
            resolved.put(name, value);
        } else {
            absent.add(name);
        }
        done.add(name);
    }

    /** {@code requires} 引用的目标路径；语法非法时给出字段错误（注册期 schema 自检已拦）。 */
    private static String requiresTarget(String expression, String path) {
        int equals = expression.indexOf('=');
        if (equals <= 0) {
            throw new ObjectFormatException(path, "requires 表达式非法: " + expression);
        }
        int end = expression.charAt(equals - 1) == '!' ? equals - 1 : equals;
        String target = expression.substring(0, end).trim();
        if (target.isEmpty()) {
            throw new ObjectFormatException(path, "requires 表达式非法: " + expression);
        }
        return target;
    }

    // ======================================================================
    // 扫描 / 小工具
    // ======================================================================

    private static boolean scanRule(JsonObject node, int depth) {
        if (node == null || depth > MAX_COMBINATION_DEPTH) return false;
        String type = string(node, TYPE_KEY);
        if (TYPE.equals(type)) return true;
        if (!"all_of".equals(type) && !"any".equals(type)) return false;
        if (scanList(node.get(LIST_KEY), depth)) return true;
        JsonObject data = object(node.get(CONDITIONS_KEY));
        return data != null && scanList(data.get(LIST_KEY), depth);
    }

    private static boolean scanList(JsonElement listElement, int depth) {
        if (listElement == null || !listElement.isJsonArray()) return false;
        JsonArray list = listElement.getAsJsonArray();
        for (int i = 0; i < list.size(); i++) {
            JsonElement element = list.get(i);
            if (element == null || !element.isJsonObject()) continue;
            if (scanRule(element.getAsJsonObject(), depth + 1)) return true;
        }
        return false;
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

    private static void requireObject(JsonElement element, String path) {
        if (element == null || !element.isJsonObject()) {
            throw new ObjectFormatException(path, "需要对象（判定条件 {id, args}）");
        }
    }
}
