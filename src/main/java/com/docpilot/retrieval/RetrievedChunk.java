package com.docpilot.retrieval;

/**
 * 混合检索命中的文档切片，包含来源定位信息、向量相似度、RRF 融合分数及关键词命中标记。
 *
 * @param chunkId 文档切片主键
 * @param kbId 所属知识库主键
 * @param documentId 所属文档主键
 * @param docTitle 文档标题，用于引用卡片展示
 * @param sectionPath 切片所属章节路径
 * @param content 切片正文
 * @param vecSimilarity 查询向量与切片向量的余弦相似度，仅关键词命中时为 0
 * @param rrfScore 倒数排名融合分数
 * @param keywordHit 是否命中关键词检索
 * @param startLine 切片正文在原文中的起始行号（1-based，旧切片为空）
 * @param endLine 切片正文在原文中的结束行号（1-based，旧切片为空）
 */
public record RetrievedChunk(
        Long chunkId,
        Long kbId,
        Long documentId,
        String docTitle,
        String sectionPath,
        String content,
        double vecSimilarity,
        double rrfScore,
        boolean keywordHit,
        Integer startLine,
        Integer endLine) {
}
