package com.docpilot.chat;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 问答接口的数据传输对象，定义流式问答请求和引用卡片的对外结构。
 */
public final class ChatDtos {

    /**
     * 禁止实例化仅用于组织数据传输对象的容器类。
     */
    private ChatDtos() {
    }

    /**
     * 流式问答请求。
     *
     * @param question 用户问题，不可为空白且最长 2000 个字符
     * @param kbIds 本次请求检索的知识库主键列表，不可为空
     * @param sessionId 会话标识，可为空，由服务端生成
     */
    public record ChatRequest(
            @NotBlank @Size(max = 2000) String question,
            @NotEmpty List<Long> kbIds,
            String sessionId) {
    }

    /**
     * 引用来源卡片。
     *
     * @param index 回答中的引用编号
     * @param chunkId 命中的文档切片主键
     * @param documentId 命中的文档主键，用于前端一键打开原文预览抽屉
     * @param docTitle 文档标题
     * @param sectionPath 切片所属章节路径
     * @param snippet 切片正文摘要
     * @param startLine 切片正文在原文中的起始行号（1-based，旧切片为空）
     * @param endLine 切片正文在原文中的结束行号（1-based，旧切片为空）
     */
    public record CitationCard(
            int index,
            Long chunkId,
            Long documentId,
            String docTitle,
            String sectionPath,
            String snippet,
            Integer startLine,
            Integer endLine) {
    }
}
