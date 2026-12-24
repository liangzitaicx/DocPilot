package com.docpilot.ingest;

/**
 * 文档摄取消息体，只携带文档和知识库主键，消费者按需回库读取元数据与磁盘文件。
 *
 * @param documentId 待摄取的文档主键
 * @param kbId 文档所属知识库主键
 */
public record IngestMessage(Long documentId, Long kbId) {
}
