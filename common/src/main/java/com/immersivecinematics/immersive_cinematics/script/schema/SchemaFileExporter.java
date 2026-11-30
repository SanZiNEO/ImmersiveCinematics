package com.immersivecinematics.immersive_cinematics.script.schema;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** 将 {@code schema.get} 的 schema 对象导出到游戏目录，不依赖编辑器或客户端。 */
public final class SchemaFileExporter {
    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/SchemaExport");
    // 与 WebEditorApi 使用的 JsonObject.toString() 保持相同的 null 和 HTML 转义语义。
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().serializeNulls().disableHtmlEscaping().create();

    private SchemaFileExporter() {}

    public static ExportResult export(Path gameDir) {
        Path outputPath = null;
        Path tempFile = null;
        try {
            outputPath = gameDir.resolve("immersive_cinematics").resolve("exports").resolve("schema.json")
                    .toAbsolutePath().normalize();
            Path parent = outputPath.getParent();
            Files.createDirectories(parent);
            tempFile = Files.createTempFile(parent, "schema-", ".tmp");
            try (BufferedWriter writer = Files.newBufferedWriter(tempFile, StandardCharsets.UTF_8)) {
                GSON.toJson(SchemaExporter.exportAll(), writer);
            }
            try {
                Files.move(tempFile, outputPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tempFile, outputPath, StandardCopyOption.REPLACE_EXISTING);
            }
            return new ExportResult(true, outputPath, null);
        } catch (IOException | RuntimeException e) {
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException | RuntimeException cleanupError) {
                    e.addSuppressed(cleanupError);
                }
            }
            LOGGER.error("导出脚本 schema 失败: {}", outputPath, e);
            String message = e.getMessage();
            return new ExportResult(false, outputPath,
                    message == null || message.isBlank() ? e.getClass().getSimpleName() : message);
        }
    }

    /** 仅在无法解析目标路径时 {@code outputPath} 为 null；成功时 {@code errorMessage} 为 null。 */
    public record ExportResult(boolean success, Path outputPath, String errorMessage) {}
}
