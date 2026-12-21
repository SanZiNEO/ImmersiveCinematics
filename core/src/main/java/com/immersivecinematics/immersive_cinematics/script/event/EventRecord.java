package com.immersivecinematics.immersive_cinematics.script.event;

/**
 * 一条离散事件记录（编译后只读）。
 *
 * <p>EVENT 使用命令字符串；MOD_EVENT 使用 {@link #eventType} 和 {@link #data}。
 * 位置与朝向不属于离散事件记录。</p>
 *
 * @param time      片段局部时间（秒）
 * @param eventType 事件类型；EVENT 只接受 {@code command}，MOD_EVENT 必填（缺省取 value-only 默认值）
 * @param command   命令；{@code null} 或空串 = 占位（标记已触发但不执行）
 * @param data      MOD_EVENT 的任意数据；EVENT 为 {@code null}
 */
public final class EventRecord {

    private final double time;
    private final String eventType;
    private final String command;
    private final Object data;

    public EventRecord(double time, String eventType, String command, Object data) {
        this.time = time;
        this.eventType = eventType;
        this.command = command;
        this.data = data;
    }

    public double time() {
        return time;
    }

    public String eventType() {
        return eventType;
    }

    public String command() {
        return command;
    }

    public Object data() {
        return data;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof EventRecord)) {
            return false;
        }
        EventRecord that = (EventRecord) other;
        return Double.compare(time, that.time) == 0
                && java.util.Objects.equals(eventType, that.eventType)
                && java.util.Objects.equals(command, that.command)
                && java.util.Objects.equals(data, that.data);
    }

    @Override
    public int hashCode() {
        int result = Double.hashCode(time);
        result = 31 * result + java.util.Objects.hashCode(eventType);
        result = 31 * result + java.util.Objects.hashCode(command);
        result = 31 * result + java.util.Objects.hashCode(data);
        return result;
    }

    @Override
    public String toString() {
        return "EventRecord[time=" + time + ", eventType=" + eventType
                + ", command=" + command + ", data=" + data + "]";
    }
}
