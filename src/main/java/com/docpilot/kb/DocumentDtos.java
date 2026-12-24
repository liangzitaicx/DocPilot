package com.docpilot.kb;

import java.time.OffsetDateTime;

/**
 * 文档接口的数据传输对象，封装文档元数据响应和上传结果，避免接口层直接暴露数据库存储细节。
 */
public final class DocumentDtos {

    /**
     * 禁止实例化仅用于组织数据传输对象的容器类。
     */
    private DocumentDtos() {
    }

    /**
     * 文档元数据响应。
     *
     * @param id 文档主键
     * @param kbId 所属知识库主键
     * @param title 文档标题
     * @param fileType 文件类型，取值为 {@code MD}、{@code TXT} 或 {@code PDF}
     * @param fileSize 文件字节数
     * @param contentHash 文件内容的 64 位小写十六进制 SHA-256 摘要
     * @param status 文档摄取状态
     * @param chunkCount 已生成的文档切片数量
     * @param retryCount 摄取重试次数
     * @param errorMsg 最近一次摄取失败的原因
     * @param uploadedBy 上传人主键
     * @param createdAt 创建时间
     * @param updatedAt 更新时间
     */
    public record DocumentResponse(
            Long id,
            Long kbId,
            String title,
            String fileType,
            long fileSize,
            String contentHash,
            String status,
            int chunkCount,
            int retryCount,
            String errorMsg,
            Long uploadedBy,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }

    /**
     * 文档上传结果。
     *
     * @param document 本次创建的文档，或命中去重后返回的已有文档
     * @param deduplicated 是否命中了同一知识库内的内容哈希去重
     */
    public record UploadDocumentResult(DocumentResponse document, boolean deduplicated) {
    }

    /**
     * 文档原文预览响应。
     *
     * @param id 文档主键
     * @param title 文档标题
     * @param fileType 文件类型，取值为 {@code MD}、{@code TXT} 或 {@code PDF}
     * @param previewable 是否支持直接预览纯文本原文
     * @param content 文档纯文本内容；不支持直接预览的格式返回提示说明
     */
    public record DocumentContentResponse(
            Long id,
            String title,
            String fileType,
            boolean previewable,
            String content) {
    }

    /**
     * 文档切片预览响应，不含 1024 维向量数组以避免响应体过大。
     *
     * @param id 切片主键
     * @param chunkIndex 从 0 开始的切片序号
     * @param sectionPath 所属章节路径
     * @param content 切片文本内容（含文档名与章节前缀）
     * @param tokenCount 估算的 token 数量
     * @param startLine 切片正文在原文中的起始行号（1-based，旧切片为空）
     * @param endLine 切片正文在原文中的结束行号（1-based，旧切片为空）
     */
    public record DocumentChunkResponse(
            Long id,
            int chunkIndex,
            String sectionPath,
            String content,
            int tokenCount,
            Integer startLine,
            Integer endLine) {
    }
}
