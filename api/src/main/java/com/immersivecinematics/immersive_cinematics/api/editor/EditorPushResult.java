package com.immersivecinematics.immersive_cinematics.api.editor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 编辑器脚本推送结果。属于编辑器稳定合同（{@code api/editor}），纯 Java 记录，
 * 无传输层与游戏依赖。
 *
 * <p>字段语义：{@code ok} 表示脚本已成功装载并替换编辑器播放脚本；{@code issues} 是
 * {@code ScriptValidator.validate} 返回的原文清单（警告项保留 {@code [警告] } 前缀），
 * 成功时可能非空（仅有警告），失败时包含全部校验问题；{@code reason} 是失败短句，
 * 仅在 {@code ok == false} 时非 {@code null}。</p>
 *
 * <p>序列化边界：本类型不自带 JSON 语义——{@code editor.ack} 的报文由
 * {@code WebEditorApi} 手工拼装；本包不依赖 Gson，也不引用任何 Minecraft 类型。</p>
 */
public final class EditorPushResult {

    private final boolean ok;
    private final List<String> issues;
    private final String reason;

    public EditorPushResult(boolean ok, List<String> issues, String reason) {
        this.ok = ok;
        this.issues = issues == null ? Collections.<String>emptyList() : copyOf(issues);
        this.reason = ok ? null : (reason == null || isBlank(reason) ? "push failed" : reason);
    }

    private static List<String> copyOf(List<String> source) {
        List<String> copy = new ArrayList<>(source);
        for (String issue : copy) {
            if (issue == null) {
                throw new NullPointerException();
            }
        }
        return Collections.unmodifiableList(copy);
    }

    private static boolean isBlank(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isWhitespace(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    public boolean ok() {
        return ok;
    }

    public List<String> issues() {
        return issues;
    }

    public String reason() {
        return reason;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof EditorPushResult)) return false;
        EditorPushResult that = (EditorPushResult) o;
        return ok == that.ok
                && Objects.equals(issues, that.issues)
                && Objects.equals(reason, that.reason);
    }

    @Override
    public int hashCode() {
        int result = Boolean.hashCode(ok);
        result = 31 * result + Objects.hashCode(issues);
        result = 31 * result + Objects.hashCode(reason);
        return result;
    }

    @Override
    public String toString() {
        return "EditorPushResult[ok=" + ok + ", issues=" + issues + ", reason=" + reason + "]";
    }

    /** 推送成功；{@code issues} 可含警告。 */
    public static EditorPushResult success(List<String> issues) {
        return new EditorPushResult(true, issues, null);
    }

    /** 推送失败；{@code reason} 为短句，{@code issues} 为全部校验问题（可为空）。 */
    public static EditorPushResult failure(List<String> issues, String reason) {
        return new EditorPushResult(false, issues, reason);
    }
}
