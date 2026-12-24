package com.docpilot.ingest;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * 文档解析组件，按文件类型从磁盘读取纯文本，并在内容为空时快速失败以阻止无效切片进入索引。
 */
@Component
public class DocumentParser {

    /**
     * 解析指定文档并返回纯文本内容。
     *
     * @param filePath 文档文件的本地路径
     * @param fileType 文件类型，支持 {@code MD}、{@code TXT} 和 {@code PDF}，不区分大小写
     * @return 文档的纯文本内容
     * @throws IllegalArgumentException 文件类型不支持，或提取结果为空或全空白时抛出
     * @throws UncheckedIOException 读取文本或 PDF 文件失败时抛出
     */
    public String parse(Path filePath, String fileType) {
        String normalizedType = fileType == null ? "" : fileType.trim().toUpperCase(Locale.ROOT);
        String text;
        try {
            text = switch (normalizedType) {
                case "MD", "TXT" -> Files.readString(filePath, StandardCharsets.UTF_8);
                case "PDF" -> {
                    // PDFBox 3 使用 Loader.loadPDF 加载文档，try-with-resources 确保底层随机访问缓存随文档关闭而释放。
                    try (PDDocument document = Loader.loadPDF(filePath.toFile())) {
                        yield new PDFTextStripper().getText(document);
                    }
                }
                // 仅解析白名单类型，防止其他二进制格式被误按文本读取后写入无意义的索引内容。
                default -> throw new IllegalArgumentException("不支持的文件类型: " + fileType);
            };
        } catch (IOException ex) {
            // parse 对外保持非受检异常接口，同时保留原始 IOException 作为 cause 便于定位文件读取或 PDF 解析故障。
            throw new UncheckedIOException("解析文档失败: " + filePath, ex);
        }

        // 空文档无法产出有效切片，按不可重试的参数错误快速失败，让消费者直接将对应消息路由到死信队列。
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("文档内容为空，无法解析");
        }
        return text;
    }
}
