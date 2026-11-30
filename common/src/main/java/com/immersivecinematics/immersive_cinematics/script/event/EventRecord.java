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
public record EventRecord(double time, String eventType, String command, Object data) {
}
