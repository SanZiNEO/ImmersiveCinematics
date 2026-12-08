package com.immersivecinematics.immersive_cinematics.api.editor;

/**
 * 编辑器形态。属于编辑器稳定合同（{@code api/editor}）：纯 Java 枚举，无传输层与游戏依赖。
 *
 * <p>本轮只实现 {@link #WEBUI}；{@link #INGAME} 仅为 AUI 轮次预留名称，不写任何实现类。
 * 新增常量属于向后兼容的增量，既有常量名不得改名或删除。</p>
 */
public enum EditorMode {

    /** 浏览器 WebUI 编辑器：本地 WebSocket 服务 + 游戏内预览屏。 */
    WEBUI,

    /** 游戏内编辑器（AUI）。本轮不实现，仅保留名称。 */
    INGAME
}
