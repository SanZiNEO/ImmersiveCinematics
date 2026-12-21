package com.immersivecinematics.immersive_cinematics.trigger.server.fact;

import java.util.Objects;

/**
 * 一条服务端事实：谁（玩家分片）、何时（服务端 tick）、关于哪个对象、发生了什么、结果如何。
 *
 * <p>只追加、不修改。字符串维度用空串表示「无」，{@link FactResult#NONE} 表示无结果参数。
 * {@code object} 的含义随类型约定（影子脚本 / 触发器身份 / 目标 id / 物品 id…）。
 */
public final class Fact {

    private final FactType type;
    private final String script;
    private final String object;
    private final String detail;
    private final String instance;
    private final int tick;
    private final FactResult result;
    private final FactScene scene;

    public Fact(FactType type, String script, String object, String detail,
                String instance, int tick, FactResult result, FactScene scene) {
        this.type = type;
        this.script = script == null ? "" : script;
        this.object = object == null ? "" : object;
        this.detail = detail == null ? "" : detail;
        this.instance = instance == null ? "" : instance;
        this.tick = tick;
        this.result = result == null ? FactResult.NONE : result;
        this.scene = scene;
    }

    public FactType type() {
        return type;
    }

    public String script() {
        return script;
    }

    public String object() {
        return object;
    }

    public String detail() {
        return detail;
    }

    public String instance() {
        return instance;
    }

    public int tick() {
        return tick;
    }

    public FactResult result() {
        return result;
    }

    public FactScene scene() {
        return scene;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof Fact)) {
            return false;
        }
        Fact other = (Fact) obj;
        return tick == other.tick
                && Objects.equals(type, other.type)
                && Objects.equals(script, other.script)
                && Objects.equals(object, other.object)
                && Objects.equals(detail, other.detail)
                && Objects.equals(instance, other.instance)
                && Objects.equals(result, other.result)
                && Objects.equals(scene, other.scene);
    }

    @Override
    public int hashCode() {
        int result = 0;
        result = 31 * result + Objects.hashCode(type);
        result = 31 * result + Objects.hashCode(script);
        result = 31 * result + Objects.hashCode(object);
        result = 31 * result + Objects.hashCode(detail);
        result = 31 * result + Objects.hashCode(instance);
        result = 31 * result + Integer.hashCode(tick);
        result = 31 * result + Objects.hashCode(this.result);
        result = 31 * result + Objects.hashCode(scene);
        return result;
    }

    @Override
    public String toString() {
        return "Fact[type=" + type + ", script=" + script + ", object=" + object
                + ", detail=" + detail + ", instance=" + instance + ", tick=" + tick
                + ", result=" + result + ", scene=" + scene + "]";
    }

    // ===== Factories =====

    /** 事件类事实：无脚本、无详情、无实例。 */
    public static Fact event(FactType type, String object, int tick) {
        return new Fact(type, "", object, "", "", tick, FactResult.NONE, null);
    }

    /** 事件类事实，带详情（如物品 id / 目标类型）。 */
    public static Fact event(FactType type, String object, String detail, int tick) {
        return new Fact(type, "", object, detail, "", tick, FactResult.NONE, null);
    }

    /** 事件类事实，带场景快照。 */
    public static Fact scene(FactType type, String object, FactScene scene, int tick) {
        return new Fact(type, "", object, "", "", tick, FactResult.NONE, scene);
    }

    public static Fact playbackStarted(String script, String instance, int tick) {
        return new Fact(FactType.PLAYBACK_STARTED, script, "", "", instance, tick, FactResult.NONE, null);
    }

    public static Fact playbackFinished(String script, String instance, FactResult result, int tick) {
        return new Fact(FactType.PLAYBACK_FINISHED, script, "", "", instance, tick, result, null);
    }

    public static Fact triggerFired(String script, String triggerId, int tick) {
        return new Fact(FactType.TRIGGER_FIRED, script, triggerId, "", "", tick, FactResult.NONE, null);
    }

    /** 区域进入 / 离开事实；{@code type} 应为 {@link FactType#REGION_ENTERED} 或 {@link FactType#REGION_LEFT}。 */
    public static Fact region(FactType type, String script, String triggerId, int tick) {
        return new Fact(type, script, triggerId, "", "", tick, FactResult.NONE, null);
    }

    public static Fact vote(String script, String instance, int tick) {
        return new Fact(FactType.SKIP_VOTE, script, "", "", instance, tick, FactResult.NONE, null);
    }
}
