package com.immersivecinematics.immersive_cinematics.script.track;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.immersivecinematics.immersive_cinematics.script.Clip;
import com.immersivecinematics.immersive_cinematics.script.execution.LoopMode;
import com.immersivecinematics.immersive_cinematics.script.object.ClipObjects;
import com.immersivecinematics.immersive_cinematics.script.object.ObjectFormatException;
import com.immersivecinematics.immersive_cinematics.script.object.ObjectKeyframe;
import com.immersivecinematics.immersive_cinematics.script.object.ObjectParser;
import com.immersivecinematics.immersive_cinematics.script.object.SampledProperty;
import com.immersivecinematics.immersive_cinematics.script.schema.ObjectSchemaValidator;
import com.immersivecinematics.immersive_cinematics.spi.ObjectDef;
import com.immersivecinematics.immersive_cinematics.spi.TrackTypeId;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 一个片段上的命名片段类型 / 可选对象扩展：脚本加载期解析，运行期只读。
 *
 * <p>脚本形态：</p>
 * <pre>{@code
 * "clip_type": "mymod:handheld",                  // 可选；null = 普通片段
 * "extensions": {
 *   "mymod:handheld": { "shake": {"value": 0.4} }, // 片段类型载荷（键 = clip_type）
 *   "mymod:shake":    { "shake": {"value": 0.2} }  // 对象 / 对象组扩展
 * }
 * }</pre>
 *
 * <p>片段类型与扩展共用同一条宿主轨道的 id 命名空间；未登记的键、作用到错误片段类型的扩展、
 * 未声明的对象路径与声明约束（类型 / 枚举 / 范围 / {@code requires} / 必填）都在加载期失败。
 * 附件是<b>加法</b>的：宿主片段仍按宿主轨道正常播放，附件只是并行采样自己的作用域。</p>
 *
 * <p>本类只在脚本加载 / 静态校验期使用；运行期不重新解析 JSON，也不分配。</p>
 */
public final class ClipExtensions {
    private static final ClipExtensions EMPTY = new ClipExtensions(null, Collections.emptyList());

    private final String clipType;
    private final List<Content> contents;

    public ClipExtensions(String clipType, List<Content> contents) {
        Objects.requireNonNull(contents, "contents");
        for (Content content : contents) {
            Objects.requireNonNull(content, "contents contains null");
        }
        this.clipType = clipType;
        this.contents = Collections.unmodifiableList(new ArrayList<>(contents));
    }

    public String clipType() {
        return clipType;
    }

    public List<Content> contents() {
        return contents;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ClipExtensions)) {
            return false;
        }
        ClipExtensions that = (ClipExtensions) other;
        return Objects.equals(clipType, that.clipType)
                && Objects.equals(contents, that.contents);
    }

    @Override
    public int hashCode() {
        int result = Objects.hashCode(clipType);
        result = 31 * result + Objects.hashCode(contents);
        return result;
    }

    @Override
    public String toString() {
        return "ClipExtensions[clipType=" + clipType + ", contents=" + contents + "]";
    }

    static final class Content {
        private final TrackRegistry.ClipRegistration registration;
        private final ClipObjects objects;

        Content(TrackRegistry.ClipRegistration registration, ClipObjects objects) {
            this.registration = registration;
            this.objects = objects;
        }

        public TrackRegistry.ClipRegistration registration() {
            return registration;
        }

        public ClipObjects objects() {
            return objects;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof Content)) {
                return false;
            }
            Content that = (Content) other;
            return Objects.equals(registration, that.registration)
                    && Objects.equals(objects, that.objects);
        }

        @Override
        public int hashCode() {
            int result = Objects.hashCode(registration);
            result = 31 * result + Objects.hashCode(objects);
            return result;
        }

        @Override
        public String toString() {
            return "Content[registration=" + registration + ", objects=" + objects + "]";
        }

        /** Sampling uses the existing clip sampler with this registration's slot layout. */
        Clip samplingClip(Clip host) {
            return new Clip(host.getStartTime(), host.getDuration(), registration.schemaId(),
                    false, 1, LoopMode.REPEAT, objects, null, null);
        }
    }

    public boolean isEmpty() {
        return contents.isEmpty();
    }

    /** 片段是否声明了 {@code clip_type} 或 {@code extensions}（键存在即算，含显式 null）。 */
    public static boolean isDeclared(JsonObject clip) {
        return clip.has("clip_type") || clip.has("extensions");
    }

    /**
     * 去掉附件字段后的宿主片段视图。
     *
     * @param clip       原始片段
     * @param standalone 独立片段：同时去掉只属于独立片段表的 {@code track} / {@code start_time}
     * @return 原对象（未声明附件且非独立片段）或浅拷贝；值仍引用原 JSON 节点，只读
     */
    public static JsonObject hostFields(JsonObject clip, boolean standalone) {
        if (!isDeclared(clip) && !standalone) return clip;
        JsonObject host = new JsonObject();
        for (Map.Entry<String, JsonElement> field : clip.entrySet()) {
            String key = field.getKey();
            if (!"clip_type".equals(key) && !"extensions".equals(key)
                    && !(standalone && ("track".equals(key) || "start_time".equals(key)))) {
                host.add(key, field.getValue());
            }
        }
        return host;
    }

    /**
     * 解析并校验片段上的命名片段类型 / 对象扩展。
     *
     * <p>返回 {@link #isEmpty()} 表示没有附件载荷（未声明，或只声明了空的 {@code extensions}）。
     * 片段类型必须已登记且声明为片段类型；{@code extensions} 的每个键必须是该轨道上已登记、
     * 且适用于当前 {@code clip_type} 的扩展。载荷按该登记的 schema 走与宿主对象相同的属性读取器
     * （形态 / 类型 / 枚举 / 插值 / 关键帧顺序 / 未知路径 / 必填），随后再校验缺省、范围与
     * {@code requires}。</p>
     *
     * @param clip       原始片段
     * @param path       片段字段路径（错误信息前缀）
     * @param track      宿主轨道
     * @param duration   片段时长（负 = 无限；关键帧范围过滤用）
     * @param standalone 是否脚本级独立片段（EVENT 独立片段没有隐式驱动，附件直接拒绝）
     * @return 附件视图；无载荷时 {@link #EMPTY}
     * @throws ObjectFormatException 选择 / 扩展 / 载荷不合法
     */
    public static ClipExtensions parse(JsonObject clip, String path, TrackTypeId track, float duration,
                                       boolean standalone) {
        if (!isDeclared(clip)) return EMPTY;
        if (standalone && TrackTypeId.EVENT.equals(track)) {
            throw new ObjectFormatException(path, "Playback extensions on EVENT require an inline clip");
        }
        JsonElement selected = clip.get("clip_type");
        String clipType = null;
        TrackRegistry.ClipRegistration variant = null;
        if (selected != null) {
            if (!selected.isJsonPrimitive() || !selected.getAsJsonPrimitive().isString()) {
                throw new ObjectFormatException(path + ".clip_type", "Expected a registered clip type id");
            }
            clipType = selected.getAsString();
            variant = TrackRegistry.clipRegistration(track, clipType);
            if (variant == null || !variant.declaresClipType()) {
                throw new ObjectFormatException(path + ".clip_type", "Unknown clip type on " + track + ": " + clipType);
            }
        }

        JsonElement input = clip.get("extensions");
        if (input != null && !input.isJsonObject()) {
            throw new ObjectFormatException(path + ".extensions", "Expected an object keyed by extension id");
        }
        JsonObject supplied = input != null ? input.getAsJsonObject() : new JsonObject();
        List<Content> content = new ArrayList<>();
        if (variant != null) {
            content.add(parseContent(variant, supplied.get(clipType), path, duration));
        }
        for (Map.Entry<String, JsonElement> entry : supplied.entrySet()) {
            String id = entry.getKey();
            if (id.equals(clipType)) continue;
            TrackRegistry.ClipRegistration registration = TrackRegistry.clipRegistration(track, id);
            String extensionPath = path + ".extensions." + id;
            if (registration == null) {
                throw new ObjectFormatException(extensionPath, "Unknown clip extension on " + track);
            }
            if (registration.declaresClipType() || !Objects.equals(registration.clipType(), clipType)) {
                throw new ObjectFormatException(extensionPath, "Extension does not apply to this clip type");
            }
            content.add(parseContent(registration, supplied.get(id), path, duration));
        }
        return content.isEmpty() ? EMPTY : new ClipExtensions(clipType, content);
    }

    private static Content parseContent(TrackRegistry.ClipRegistration registration, JsonElement input,
                                        String clipPath, float duration) {
        String path = clipPath + ".extensions." + registration.id();
        // Reuse the same property reader (shape, enum, interpolation and keyframe ordering).
        JsonObject scoped = new JsonObject();
        scoped.addProperty("duration", duration);
        scoped.add("objects", input == null ? new JsonObject() : input);
        ClipObjects properties = ObjectParser.parse(scoped, path, registration.schemaId());
        validateValues(registration.schema().objects(), properties, path + ".objects");
        return new Content(registration, properties);
    }

    /** Enforce registered constraints for both the parser and static validator. */
    public static void validateValues(Map<String, ObjectDef> defs, ClipObjects objects, String path) {
        for (ObjectDef def : defs.values()) {
            String field = path + "." + def.path();
            SampledProperty property = objects.get(def.path());
            if (!requirementMet(defs, objects, def)) {
                if (property != null) {
                    throw new ObjectFormatException(field, "Unsatisfied requires: " + def.requires());
                }
                continue;
            }
            if (property == null) {
                if (def.required() && def.defaultValue() == null) {
                    throw new ObjectFormatException(field, "Required object is missing");
                }
                continue;
            }
            ObjectSchemaValidator.checkValueRange(def, property.value(), field + ".value");
            List<ObjectKeyframe> frames = property.keyframes();
            for (int i = 0; i < frames.size(); i++) {
                ObjectSchemaValidator.checkValueRange(def, frames.get(i).value(), field + ".keyframes[" + i + "].value");
            }
        }
    }

    static boolean requirementMet(Map<String, ObjectDef> defs, ClipObjects objects, ObjectDef def) {
        return def.requires() == null
                || requirementMet(defs, objects, def, new HashSet<>());
    }

    private static boolean requirementMet(Map<String, ObjectDef> defs, ClipObjects objects, ObjectDef def,
                                          Set<String> visiting) {
        return ObjectSchemaValidator.requirementMet(def, name -> initialValue(defs, objects, name, visiting));
    }

    /**
     * 被引用字段在 t=0 的有效初始值：显式值 / 首帧 &gt; schema 缺省。
     *
     * <p>字段自身的 {@code requires} 不满足时视为不存在（与校验器的「写了但前置条件不满足」一致），
     * 从而 {@code requires} 链式生效；{@code visiting} 防御 schema 已拒绝的环。</p>
     */
    private static Object initialValue(Map<String, ObjectDef> defs, ClipObjects objects, String name,
                                       Set<String> visiting) {
        ObjectDef def = defs.get(name);
        if (def == null || !visiting.add(name)) return null;
        try {
            if (!requirementMet(defs, objects, def, visiting)) return null;
            SampledProperty property = objects.get(name);
            if (property != null) {
                // An explicitly written null is a value ("unlocked"), not a request for the schema default.
                return property.keyframes().isEmpty()
                        ? property.value()
                        : property.keyframes().get(0).value();
            }
            return def.defaultValue();
        } finally {
            visiting.remove(name);
        }
    }
}
