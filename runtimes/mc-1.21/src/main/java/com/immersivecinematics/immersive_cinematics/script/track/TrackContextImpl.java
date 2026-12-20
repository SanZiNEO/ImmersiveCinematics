package com.immersivecinematics.immersive_cinematics.script.track;

import com.immersivecinematics.immersive_cinematics.camera.PlaybackInstance;
import com.immersivecinematics.immersive_cinematics.script.Clip;
import com.immersivecinematics.immersive_cinematics.script.ScriptPlayer;
import com.immersivecinematics.immersive_cinematics.script.object.ClipObjects;
import com.immersivecinematics.immersive_cinematics.script.object.ClipSampler;
import com.immersivecinematics.immersive_cinematics.script.object.ObjectKeyframe;
import com.immersivecinematics.immersive_cinematics.script.object.SampledClip;
import com.immersivecinematics.immersive_cinematics.script.object.SampledProperty;
import com.immersivecinematics.immersive_cinematics.script.schema.ObjectSchemaValidator;
import com.immersivecinematics.immersive_cinematics.script.schema.SchemaRegistry;
import com.immersivecinematics.immersive_cinematics.spi.ObjectDef;
import com.immersivecinematics.immersive_cinematics.spi.PropertyMode;
import com.immersivecinematics.immersive_cinematics.spi.PropertyType;
import com.immersivecinematics.immersive_cinematics.spi.TrackContext;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * {@link TrackContext} 的实现：片段采样缓冲 + 注册期编译的路径槽位。
 *
 * <p>每帧由 {@link TrackPlayback} 调 {@link #refresh} 采样一次，随后回调读值只做数组下标访问。
 * 缓冲复用，稳态零分配。非线程安全：只在客户端渲染帧主线程使用。</p>
 *
 * <p>宿主片段与片段附件共用本实现：{@code clip} 是回调看到的片段身份（附件场景下是宿主片段），
 * 而 {@code sampledClip} 决定对象声明表与采样数据（附件场景下是注册作用域的采样片段）。
 * 已声明但未写的路径回落 schema 缺省；显式 {@code null} 的 {@code nullable_float} 不回落到缺省，
 * 而是按「本帧无值」处理（与 {@code ClipSampler} 的缺省回退区分开）。</p>
 */
final class TrackContextImpl implements TrackContext {

    private final Clip clip;
    private final ClipSampler sampler;
    private final SampledClip buffer;
    private final ClipObjects objects;
    private final Map<String, ObjectDef> defs;
    private final Map<String, Object> defaults;
    private final Object owner;
    private final String scriptId;
    private final String instanceId;

    /**
     * 已声明的 {@code nullable_float} 属性单独采样：显式 {@code null} 表示本帧无值，
     * 不能被 {@link ClipSampler} 的 schema 缺省回退覆盖。
     */
    private final List<NullableChannel> nullableChannels;
    private final boolean[] nullableSlots;
    private final boolean[] nullablePresent;
    private final float[] nullableValues;
    private final float[] nullableScratch;

    private double localTime;
    private int executionIndex;

    TrackContextImpl(Clip clip, Clip sampledClip, ScriptPlayer player) {
        this.clip = clip;
        this.sampler = new ClipSampler(sampledClip);
        this.buffer = sampler.newBuffer();
        this.objects = sampledClip.getObjects();
        this.defs = SchemaRegistry.getObjects(sampledClip.getTrackType());
        Map<String, Object> resolved = null;
        for (var def : defs.values()) {
            if (!objects.contains(def.path()) && def.defaultValue() != null
                    && ClipExtensions.requirementMet(defs, objects, def)) {
                if (resolved == null) resolved = new HashMap<>();
                resolved.put(def.path(), ObjectSchemaValidator.defaultValue(def, def.path()));
            }
        }
        this.defaults = resolved;
        this.owner = player.owner();
        this.scriptId = player.getScriptId();
        this.instanceId = player.owner() instanceof PlaybackInstance instance ? instance.instanceId() : "";

        List<NullableChannel> nullable = null;
        for (Map.Entry<String, SampledProperty> entry : objects.asMap().entrySet()) {
            SampledProperty property = entry.getValue();
            if (property.type() != PropertyType.NULLABLE_FLOAT) continue;
            int slot = sampler.slotOf(entry.getKey());
            if (slot < 0) continue;
            if (nullable == null) nullable = new ArrayList<>(2);
            nullable.add(new NullableChannel(slot,
                    property.compile(sampledClip.getDuration(), sampledClip.isInfinite())));
        }
        if (nullable == null) {
            this.nullableChannels = List.of();
            this.nullableSlots = null;
            this.nullablePresent = null;
            this.nullableValues = null;
            this.nullableScratch = null;
        } else {
            int slots = buffer.layout().size();
            this.nullableChannels = List.copyOf(nullable);
            this.nullableSlots = new boolean[slots];
            this.nullablePresent = new boolean[slots];
            this.nullableValues = new float[slots];
            this.nullableScratch = new float[1];
            for (NullableChannel channel : nullable) {
                this.nullableSlots[channel.slot()] = true;
            }
        }
    }

    /**
     * 在指定执行局部时间重采样本片段。
     *
     * @param localTime      执行局部时间（执行层已归一化）
     * @param executionIndex 本次执行序号
     */
    void refresh(double localTime, int executionIndex) {
        buffer.clear();
        sampler.sample(localTime, buffer);
        for (int i = 0; i < nullableChannels.size(); i++) {
            NullableChannel channel = nullableChannels.get(i);
            boolean present = channel.compiled().sampleNullableFloat(localTime, nullableScratch);
            nullablePresent[channel.slot()] = present;
            if (present) {
                nullableValues[channel.slot()] = nullableScratch[0];
            }
        }
        this.localTime = localTime;
        this.executionIndex = executionIndex;
    }

    @Override
    public Clip clip() {
        return clip;
    }

    @Override
    public double executionLocalTime() {
        return localTime;
    }

    @Override
    public int executionIndex() {
        return executionIndex;
    }

    @Override
    public Object owner() {
        return owner;
    }

    @Override
    public float f(String path) {
        int slot = slot(path);
        if (nullableDeclared(slot)) {
            return nullablePresent[slot] ? nullableValues[slot] : 0f;
        }
        if (slot >= 0 && buffer.present(slot)) return buffer.f(slot);
        return defaultOf(path) instanceof Number value ? value.floatValue() : 0f;
    }

    @Override
    public boolean present(String path) {
        int slot = slot(path);
        if (nullableDeclared(slot)) return nullablePresent[slot];
        return (slot >= 0 && buffer.present(slot)) || defaultOf(path) != null;
    }

    @Override
    public int i(String path) {
        int slot = slot(path);
        if (nullableDeclared(slot)) return 0;
        if (slot >= 0 && buffer.present(slot)) return buffer.i(slot);
        return defaultOf(path) instanceof Integer value ? value : 0;
    }

    @Override
    public boolean b(String path) {
        int slot = slot(path);
        if (nullableDeclared(slot)) return false;
        if (slot >= 0 && buffer.present(slot)) return buffer.b(slot);
        return defaultOf(path) instanceof Boolean value && value;
    }

    @Override
    public String s(String path) {
        int slot = slot(path);
        if (nullableDeclared(slot)) return null;
        if (slot >= 0 && buffer.present(slot)) return buffer.s(slot);
        return defaultOf(path) instanceof String value ? value : null;
    }

    @Override
    public Object struct(String path) {
        if (path == null) return null;
        var def = defs.get(path);
        if (def == null || def.type() != PropertyType.STRUCT) return null;
        var property = objects.get(path);
        return property == null ? defaultOf(path) : property.value();
    }

    @Override
    public List<ObjectKeyframe> eventKeyframes(String path) {
        var property = objects.get(path);
        return property != null && property.mode() == PropertyMode.EVENT ? property.keyframes() : List.of();
    }

    @Override
    public String scriptId() {
        return scriptId;
    }

    @Override
    public String instanceId() {
        return instanceId;
    }

    private int slot(String path) {
        return path == null ? -1 : sampler.slotOf(path);
    }

    private boolean nullableDeclared(int slot) {
        return slot >= 0 && nullableSlots != null && nullableSlots[slot];
    }

    private Object defaultOf(String path) {
        return defaults == null ? null : defaults.get(path);
    }

    /** 一条直接采样的 {@code nullable_float} 通道（槽位 + 已编译关键帧）。 */
    private record NullableChannel(int slot, SampledProperty.Compiled compiled) {}
}
