package com.immersivecinematics.immersive_cinematics.script.schema;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.immersivecinematics.immersive_cinematics.script.object.ObjectCodec;
import com.immersivecinematics.immersive_cinematics.script.object.ObjectFormatException;
import com.immersivecinematics.immersive_cinematics.script.object.PropertyPath;
import com.immersivecinematics.immersive_cinematics.spi.Interp;
import com.immersivecinematics.immersive_cinematics.spi.ObjectDef;
import com.immersivecinematics.immersive_cinematics.spi.PropertyMode;
import com.immersivecinematics.immersive_cinematics.spi.PropertyType;
import com.immersivecinematics.immersive_cinematics.spi.TrackTypeId;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * 对象声明的静态自检：路径合法性 / 唯一性、形态与类型兼容、缺省值类型、枚举、数值区间、
 * 可空约束与 {@code requires} 引用（存在 + 无环）。
 *
 * 只检查 schema 声明，不读脚本数据；返回中文 issue 列表，空表 = 通过。
 * {@code TrackRegistry#ensureBuiltins()} 在首次登记内置轨道时调用 {@link #validateOrThrow(Map)}，
 * 第三方注册走 {@link #validateEntry}，声明错误在注册期暴露。</p>
 */
public final class ObjectSchemaValidator {

    private ObjectSchemaValidator() {}

    /**
     * 校验全部轨道的对象声明。
     *
     * @param schemas 轨道类型 → schema；{@code null} 视为无声明
     * @return issue 列表（中文）；空 = 通过
     */
    public static List<String> validate(Map<TrackTypeId, TrackTypeSchema> schemas) {
        List<String> issues = new ArrayList<>();
        if (schemas == null) {
            return issues;
        }
        for (Map.Entry<TrackTypeId, TrackTypeSchema> entry : schemas.entrySet()) {
            validateTrack(entry.getKey(), entry.getValue(), issues);
        }
        return issues;
    }

    /**
     * 校验单条轨道声明（第三方注册入口）：把一条 entry 包成单条 map 复用 {@link #validate(Map)} 的逻辑。
     *
     * @param id     轨道类型 id（issue 前缀）
     * @param schema 该轨道的 schema
     * @return issue 列表（中文）；空 = 通过
     */
    public static List<String> validateEntry(TrackTypeId id, TrackTypeSchema schema) {
        Map<TrackTypeId, TrackTypeSchema> single = new LinkedHashMap<>(2);
        single.put(id, schema);
        return validate(single);
    }

    /**
     * 校验并在失败时抛异常。
     *
     * @param schemas 轨道类型 → schema
     * @throws IllegalStateException 任一声明不合法
     */
    public static void validateOrThrow(Map<TrackTypeId, TrackTypeSchema> schemas) {
        List<String> issues = validate(schemas);
        if (!issues.isEmpty()) {
            throw new IllegalStateException("对象 schema 自检失败:\n" + String.join("\n", issues));
        }
    }

    /** Index a declaration batch in author order without silently dropping duplicates. */
    public static Map<String, ObjectDef> indexDeclarations(List<ObjectDef> declarations) {
        if (declarations == null) {
            throw new IllegalArgumentException("Object declarations cannot be null");
        }
        Map<String, ObjectDef> indexed = new LinkedHashMap<>();
        for (ObjectDef def : declarations) {
            if (def == null) throw new IllegalArgumentException("Object declaration cannot be null");
            if (indexed.putIfAbsent(def.path(), def) != null) {
                throw new IllegalArgumentException("Duplicate object path: " + def.path());
            }
        }
        return Collections.unmodifiableMap(indexed);
    }

    /** Check registered defaults using the same codec and constraints as authored values. */
    public static void validateDefaults(Map<String, ObjectDef> declarations) {
        for (ObjectDef def : declarations.values()) {
            if (def.requires() != null) {
                int split = def.requires().indexOf('=');
                if (split < 0 || isBlank(def.requires().substring(split + 1))) {
                    throw new IllegalArgumentException("Missing literal in requires for " + def.path());
                }
            }
            if (def.type() == PropertyType.ENUM && (def.enumValues().contains(null)
                    || new HashSet<>(def.enumValues()).size() != def.enumValues().size())) {
                throw new IllegalArgumentException("Null or duplicate enum value: " + def.path());
            }
            if ((def.min() != null || def.max() != null) && def.type() != PropertyType.FLOAT
                    && def.type() != PropertyType.INT && def.type() != PropertyType.NULLABLE_FLOAT) {
                throw new IllegalArgumentException("Range is only valid for numeric objects: " + def.path());
            }
            try {
                defaultValue(def, def.path());
            } catch (ObjectFormatException e) {
                throw new IllegalArgumentException(e.getMessage(), e);
            }
        }
    }

    public static Object defaultValue(ObjectDef def, String path) {
        return def.defaultValue() == null ? null : readValue(def, encodeValue(def.defaultValue()), path);
    }

    /**
     * 将已声明的默认值 / 常量编码为 JSON（与脚本值同一值模型）。
     *
     * <p>schema 导出与缺省值自检共用本方法，避免校验器反向依赖导出器。支持 null / 布尔 / 数字 /
     * 字符串 / Map / Collection；其它对象按字符串编码（与既有导出语义一致）。</p>
     */
    public static JsonElement encodeValue(Object value) {
        if (value == null) {
            return JsonNull.INSTANCE;
        }
        if (value instanceof JsonElement) {
            return (JsonElement) value;
        }
        if (value instanceof Boolean) {
            return new JsonPrimitive((Boolean) value);
        }
        if (value instanceof Number) {
            return new JsonPrimitive((Number) value);
        }
        if (value instanceof String) {
            return new JsonPrimitive((String) value);
        }
        if (value instanceof Map<?, ?>) {
            Map<?, ?> map = (Map<?, ?>) value;
            JsonObject object = new JsonObject();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                object.add(String.valueOf(entry.getKey()), encodeValue(entry.getValue()));
            }
            return object;
        }
        if (value instanceof Collection<?>) {
            Collection<?> collection = (Collection<?>) value;
            JsonArray array = new JsonArray();
            for (Object element : collection) {
                array.add(encodeValue(element));
            }
            return array;
        }
        return new JsonPrimitive(String.valueOf(value));
    }

    public static Object readValue(ObjectDef def, JsonElement value, String path) {
        Object decoded = ObjectCodec.fromJson(def.type(), value, path);
        if (def.type() == PropertyType.ENUM && !def.enumValues().contains(decoded)) {
            throw new ObjectFormatException(path, "Expected one of: " + String.join(", ", def.enumValues()));
        }
        checkValueRange(def, decoded, path);
        return decoded;
    }

    /** Evaluate a validated path=value / path!=value requirement. */
    public static boolean requirementMet(ObjectDef def, Function<String, Object> values) {
        if (def.requires() == null) return true;
        String expression = def.requires();
        int split = expression.indexOf('=');
        if (split < 0) {
            throw new IllegalArgumentException("Invalid requires expression: " + expression);
        }
        boolean negated = split > 0 && expression.charAt(split - 1) == '!';
        String target = expression.substring(0, negated ? split - 1 : split).trim();
        String literal = expression.substring(split + 1).trim();
        Object actual = values.apply(target);
        boolean equals;
        if (actual instanceof Number) {
            equals = numericEquals((Number) actual, literal);
        } else {
            equals = actual != null && actual.toString().equals(literal);
        }
        return negated != equals;
    }

    private static boolean numericEquals(Number number, String literal) {
        try {
            return number instanceof Float ? number.floatValue() == Float.parseFloat(literal)
                    : number.doubleValue() == Double.parseDouble(literal);
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    public static void checkValueRange(ObjectDef def, Object value, String path) {
        if (value instanceof Number) {
            double n = ((Number) value).doubleValue();
            // Floats are rounded by the codec. Use bounds at the same precision as the property.
            if ((def.min() != null && n < rangeBound(def, def.min()))
                    || (def.max() != null && n > rangeBound(def, def.max()))) {
                throw new ObjectFormatException(path, "Out of range ["
                        + (def.min() == null ? "-∞" : def.min()) + ", "
                        + (def.max() == null ? "+∞" : def.max()) + "]");
            }
        }
    }

    private static double rangeBound(ObjectDef def, double value) {
        return def.type() == PropertyType.INT ? value : (float) value;
    }

    private static void validateTrack(TrackTypeId track, TrackTypeSchema schema, List<String> issues) {
        if (track == null || schema == null) {
            return;
        }
        String prefix = track.id() + ".objects";
        Map<String, ObjectDef> objects = schema.objects();
        Set<String> seen = new HashSet<>();
        Map<String, String> requiresEdges = new LinkedHashMap<>();
        for (Map.Entry<String, ObjectDef> entry : objects.entrySet()) {
            String key = entry.getKey();
            ObjectDef def = entry.getValue();
            if (def == null) {
                issues.add(prefix + "[" + key + "]: 声明不能为 null");
                continue;
            }
            String where = prefix + "[" + def.path() + "]";
            if (key == null || !PropertyPath.isValid(key)) {
                issues.add(prefix + "[" + key + "]: 非法对象路径");
            } else if (!key.equals(def.path())) {
                issues.add(where + ": path 与键不一致（键 = " + key + "）");
            }
            if (def.path() == null || !PropertyPath.isValid(def.path())) {
                issues.add(prefix + "[" + key + "]: 非法对象路径");
            } else if (!seen.add(def.path())) {
                issues.add(where + ": 重复对象路径");
            }

            validateMode(where, def, issues);
            if (!defaultMatches(def.type(), def.defaultValue())) {
                issues.add(where + ": default 类型与 type=" + scriptName(def.type()) + " 不匹配");
            }
            if (def.type() == PropertyType.ENUM) {
                if (def.enumValues().isEmpty()) {
                    issues.add(where + ": type=enum 需要非空 enumValues");
                } else if (def.defaultValue() != null && !def.enumValues().contains(def.defaultValue())) {
                    issues.add(where + ": default 不在 enumValues 内");
                }
            }
            if (def.nullable() && def.type() != PropertyType.NULLABLE_FLOAT) {
                issues.add(where + ": nullable 仅允许 type=nullable_float");
            }
            validateRange(where, def, issues);

            String required = requiresPath(def.requires());
            if (def.requires() != null) {
                if (required == null || !PropertyPath.isValid(required)) {
                    issues.add(where + ": requires 格式非法（需要 <路径>=<值> 或 <路径>!=<值>）");
                } else if (!objects.containsKey(required)) {
                    issues.add(where + ": requires 引用未知路径 " + required);
                } else {
                    requiresEdges.put(def.path(), required);
                }
            }
        }
        reportCycles(prefix, requiresEdges, objects, issues);
    }

    private static void validateMode(String where, ObjectDef def, List<String> issues) {
        PropertyMode mode = def.mode();
        PropertyType type = def.type();
        if (mode == null || type == null) {
            return;
        }
        if (type == PropertyType.STRUCT && mode != PropertyMode.VALUE) {
            issues.add(where + ": struct 只允许 mode=value");
        }
        switch (mode) {
            case VALUE:
                if (def.interp() != Interp.NONE) {
                    issues.add(where + ": mode=value 时 interp 必须为 none");
                }
                if (type == PropertyType.EVENT_RECORD) {
                    issues.add(where + ": event_record 只能用于 mode=event");
                }
                break;
            case ANIMATED:
                if (def.interp() == Interp.NONE) {
                    issues.add(where + ": mode=animated 需要非 none 的 interp");
                } else if (!def.interp().accepts(type)) {
                    issues.add(where + ": interp=" + scriptName(def.interp())
                            + " 不适用于 type=" + scriptName(type));
                }
                if (type == PropertyType.EVENT_RECORD) {
                    issues.add(where + ": event_record 只能用于 mode=event");
                }
                break;
            case EVENT:
                if (type != PropertyType.STRING && type != PropertyType.EVENT_RECORD) {
                    issues.add(where + ": mode=event 的 type 必须是 string 或 event_record");
                }
                if (def.interp() != Interp.NONE) {
                    issues.add(where + ": mode=event 时 interp 必须为 none");
                }
                break;
            default:
                break;
        }
    }

    private static void validateRange(String where, ObjectDef def, List<String> issues) {
        if (def.min() != null && !Double.isFinite(def.min())) {
            issues.add(where + ": min 必须为有限数字");
        }
        if (def.max() != null && !Double.isFinite(def.max())) {
            issues.add(where + ": max 必须为有限数字");
        }
        if (def.min() != null && def.max() != null && def.min() > def.max()) {
            issues.add(where + ": min 不能大于 max");
        }
    }

    private static boolean defaultMatches(PropertyType type, Object value) {
        if (value == null) {
            return true;
        }
        if (type == null) {
            return false;
        }
        switch (type) {
            case FLOAT:
            case NULLABLE_FLOAT:
                return value instanceof Number && Float.isFinite(((Number) value).floatValue());
            case INT:
                return value instanceof Number && isIntegral((Number) value);
            case BOOL:
                return value instanceof Boolean;
            case STRING:
            case ENUM:
            case REF:
                return value instanceof String;
            case EVENT_RECORD:
                return value instanceof Map<?, ?>;
            case STRUCT:
                return isStructValue(value);
            default:
                return false;
        }
    }

    private static boolean isIntegral(Number number) {
        double value = number.doubleValue();
        return Double.isFinite(value) && value == Math.floor(value)
                && value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE;
    }

    private static boolean isStructValue(Object value) {
        if (value == null || value instanceof String || value instanceof Boolean) {
            return true;
        }
        if (value instanceof Number) {
            Number number = (Number) value;
            return Double.isFinite(number.doubleValue()) && Float.isFinite(number.floatValue());
        }
        if (value instanceof Map<?, ?>) {
            Map<?, ?> map = (Map<?, ?>) value;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String) || !isStructValue(entry.getValue())) {
                    return false;
                }
            }
            return true;
        }
        if (value instanceof List<?>) {
            List<?> list = (List<?>) value;
            for (Object element : list) {
                if (!isStructValue(element)) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    private static String requiresPath(String requires) {
        if (requires == null) {
            return null;
        }
        String text = requires.trim();
        int notEquals = text.indexOf("!=");
        if (notEquals > 0) {
            return text.substring(0, notEquals).trim();
        }
        int equals = text.indexOf('=');
        if (equals > 0) {
            return text.substring(0, equals).trim();
        }
        return null;
    }

    private static void reportCycles(String prefix, Map<String, String> edges,
                                     Map<String, ObjectDef> objects, List<String> issues) {
        Map<String, Integer> state = new HashMap<>();
        for (String start : edges.keySet()) {
            List<String> stack = new ArrayList<>();
            String current = start;
            while (current != null && edges.containsKey(current)) {
                Integer mark = state.get(current);
                if (mark != null && mark == 2) {
                    break;
                }
                int index = stack.indexOf(current);
                if (index >= 0) {
                    List<String> cycle = new ArrayList<>(stack.subList(index, stack.size()));
                    cycle.add(current);
                    issues.add(prefix + ": requires 环 " + String.join(" -> ", cycle));
                    break;
                }
                if (mark != null && mark == 1) {
                    break;
                }
                state.put(current, 1);
                stack.add(current);
                current = edges.get(current);
            }
            for (String path : stack) {
                state.put(path, 2);
            }
        }
    }

    private static boolean isBlank(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isWhitespace(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static String scriptName(Enum<?> value) {
        return value == null ? "null" : value.name().toLowerCase(java.util.Locale.ROOT);
    }
}
