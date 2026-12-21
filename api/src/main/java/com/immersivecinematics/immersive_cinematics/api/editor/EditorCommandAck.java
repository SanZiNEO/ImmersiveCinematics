package com.immersivecinematics.immersive_cinematics.api.editor;

/**
 * 编辑器命令回执。属于编辑器稳定合同（{@code api/editor}），纯 Java 记录，
 * 无传输层与游戏依赖。
 *
 * <p>字段语义：{@code op} 是命令名（如 {@code seek}、{@code play}、{@code enter_flight_mode}）；
 * {@code ok} 是执行结果；{@code reason} 仅在 {@code ok == false} 时非 {@code null}，
 * 取值为固定短句（如 {@code missing time}、{@code not flight owner}）。</p>
 *
 * <p>序列化边界：本类型不自带 JSON 语义——{@code editor.ack} 的报文由
 * {@code WebEditorApi} 手工拼装；本包不依赖 Gson，也不引用任何 Minecraft 类型。</p>
 */
public final class EditorCommandAck {

    private final String op;
    private final boolean ok;
    private final String reason;

    public EditorCommandAck(String op, boolean ok, String reason) {
        this.op = op;
        this.ok = ok;
        this.reason = reason;
    }

    public String op() {
        return op;
    }

    public boolean ok() {
        return ok;
    }

    public String reason() {
        return reason;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof EditorCommandAck)) return false;
        EditorCommandAck that = (EditorCommandAck) o;
        return ok == that.ok
                && java.util.Objects.equals(op, that.op)
                && java.util.Objects.equals(reason, that.reason);
    }

    @Override
    public int hashCode() {
        int result = java.util.Objects.hashCode(op);
        result = 31 * result + Boolean.hashCode(ok);
        result = 31 * result + java.util.Objects.hashCode(reason);
        return result;
    }

    @Override
    public String toString() {
        return "EditorCommandAck[op=" + op + ", ok=" + ok + ", reason=" + reason + "]";
    }
}
