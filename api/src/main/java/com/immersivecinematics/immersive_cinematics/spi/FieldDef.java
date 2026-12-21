package com.immersivecinematics.immersive_cinematics.spi;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 字段元数据定义。
 *
 * 单个字段的 Java 元数据；type/default/required/enum/section 全部在 Java 侧编译期可检查。
 *
 * {@code section} 为 WebUI 自动分组预留；Java 侧只做元数据声明，不消费该字段。
 *
 * @param type 字段类型标识（string / int / float / bool / enum / map / array / model ...）
 * @param defaultValue 缺省值；null = 无缺省，由消费方处理
 * @param required 是否必填；true = 缺失即校验失败
 * @param enumValues 可选值列表；仅 enum 类型非空，null 归一为空表
 * @param section WebUI 分组名；null 归一为 {@code info}
 */
public final class FieldDef {

    private final String type;
    private final Object defaultValue;
    private final boolean required;
    private final List<String> enumValues;
    private final String section;

    public FieldDef(String type, Object defaultValue, boolean required,
                    List<String> enumValues, String section) {
        this.type = type;
        this.defaultValue = defaultValue;
        this.required = required;
        this.enumValues = enumValues == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<>(enumValues));
        this.section = section == null ? "info" : section;
    }

    public String type() {
        return type;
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

    public String section() {
        return section;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof FieldDef)) return false;
        FieldDef that = (FieldDef) o;
        return required == that.required
                && Objects.equals(type, that.type)
                && Objects.equals(defaultValue, that.defaultValue)
                && Objects.equals(enumValues, that.enumValues)
                && Objects.equals(section, that.section);
    }

    @Override
    public int hashCode() {
        int result = Objects.hashCode(type);
        result = 31 * result + Objects.hashCode(defaultValue);
        result = 31 * result + Boolean.hashCode(required);
        result = 31 * result + Objects.hashCode(enumValues);
        result = 31 * result + Objects.hashCode(section);
        return result;
    }

    @Override
    public String toString() {
        return "FieldDef[type=" + type + ", defaultValue=" + defaultValue
                + ", required=" + required + ", enumValues=" + enumValues
                + ", section=" + section + "]";
    }

    public FieldDef(String type, Object defaultValue, boolean required, List<String> enumValues) {
        this(type, defaultValue, required, enumValues, "info");
    }

    public FieldDef(String type, Object defaultValue, boolean required) {
        this(type, defaultValue, required, Collections.emptyList(), "info");
    }

    public FieldDef(String type, Object defaultValue) {
        this(type, defaultValue, false, Collections.emptyList(), "info");
    }
}
