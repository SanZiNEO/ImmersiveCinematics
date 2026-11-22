package com.immersivecinematics.immersive_cinematics.api.editor;

import java.util.List;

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
public record EditorPushResult(boolean ok, List<String> issues, String reason) {

    public EditorPushResult {
        issues = issues == null ? List.of() : List.copyOf(issues);
        reason = ok ? null : (reason == null || reason.isBlank() ? "push failed" : reason);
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
