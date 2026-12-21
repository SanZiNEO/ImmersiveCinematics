package com.immersivecinematics.immersive_cinematics.spi;

import com.immersivecinematics.immersive_cinematics.script.schema.PathParamKind;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 路径曲线参数声明：一个已注册曲线类型接受的一个 JSON 键。
 *
 * 声明即契约：
 * {@link com.immersivecinematics.immersive_cinematics.script.schema.PathCurveRegistry#create}
 * 按 {@code kind} 严格读值（类型不符 = 报错），
 * {@link com.immersivecinematics.immersive_cinematics.script.schema.SchemaExporter}
 * 把同一份声明导出给编辑器（类型下拉 + 参数表单），Java 侧始终是唯一权威。
 *
 * @param name         参数名（JSON 键，不含保留键 {@code type}）
 * @param kind         取值形态
 * @param defaultValue 缺省值（{@code null} = 无缺省，由 {@link PathParams} 的取值方法给 fallback）
 * @param required     是否必填（true = JSON 里缺失即报错）
 * @param enumValues   可选值（仅 {@link PathParamKind#ENUM} 非空，null 归一为空表）
 * @param doc          面向作者 / 编辑器的说明（null 归一为空串）
 */
public final class PathParamDef {

    private final String name;
    private final PathParamKind kind;
    private final Object defaultValue;
    private final boolean required;
    private final List<String> enumValues;
    private final String doc;

    public PathParamDef(String name, PathParamKind kind, Object defaultValue, boolean required,
                        List<String> enumValues, String doc) {
        this.name = name;
        this.kind = kind;
        this.defaultValue = defaultValue;
        this.required = required;
        if (enumValues == null) {
            this.enumValues = Collections.emptyList();
        } else {
            List<String> copy = new ArrayList<>(enumValues.size());
            for (int i = 0; i < enumValues.size(); i++) {
                String value = enumValues.get(i);
                if (value == null) {
                    throw new NullPointerException("enumValues contains null");
                }
                copy.add(value);
            }
            this.enumValues = Collections.unmodifiableList(copy);
        }
        this.doc = doc == null ? "" : doc;
    }

    /** 可选参数（无缺省值、非必填）。 */
    public PathParamDef(String name, PathParamKind kind, Object defaultValue) {
        this(name, kind, defaultValue, false, null, null);
    }

    /** 无枚举域的参数（必填性由 {@code required} 指定）。 */
    public PathParamDef(String name, PathParamKind kind, Object defaultValue, boolean required) {
        this(name, kind, defaultValue, required, null, null);
    }

    public String name() {
        return name;
    }

    public PathParamKind kind() {
        return kind;
    }

    public Object defaultValue() {
        return defaultValue;
    }

    public boolean required() {
        return required;
    }

    public List<String> enumValues() {
        return enumValues;
    }

    public String doc() {
        return doc;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof PathParamDef)) {
            return false;
        }
        PathParamDef that = (PathParamDef) other;
        return required == that.required
                && Objects.equals(name, that.name)
                && Objects.equals(kind, that.kind)
                && Objects.equals(defaultValue, that.defaultValue)
                && Objects.equals(enumValues, that.enumValues)
                && Objects.equals(doc, that.doc);
    }

    @Override
    public int hashCode() {
        int result = Objects.hashCode(name);
        result = 31 * result + Objects.hashCode(kind);
        result = 31 * result + Objects.hashCode(defaultValue);
        result = 31 * result + (required ? 1 : 0);
        result = 31 * result + Objects.hashCode(enumValues);
        result = 31 * result + Objects.hashCode(doc);
        return result;
    }

    @Override
    public String toString() {
        return "PathParamDef[name=" + name + ", kind=" + kind + ", defaultValue=" + defaultValue
                + ", required=" + required + ", enumValues=" + enumValues + ", doc=" + doc + "]";
    }
}
