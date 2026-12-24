package com.docpilot.ingest;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link TextChunker} 的单元测试，覆盖空文本、Markdown 章节路径、超长段落硬切重叠、段落聚合和非法配置校验。
 */
class TextChunkerTest {

    /**
     * 验证空文本、纯空白文本和空引用都返回空切片列表。
     */
    @Test
    void blankTextReturnsEmptyList() {
        TextChunker chunker = new TextChunker(500, 80);

        assertTrue(chunker.chunk("手册.md", "").isEmpty());
        assertTrue(chunker.chunk("手册.md", " \n\t\r\n ").isEmpty());
        assertTrue(chunker.chunk("手册.md", null).isEmpty());
    }

    /**
     * 验证多级 Markdown 标题能生成正确的章节路径，且各章节正文都出现在对应切片中。
     */
    @Test
    void markdownHeadingsProduceSectionPathsWithoutLosingContent() {
        TextChunker chunker = new TextChunker(80, 20);
        String rawText = """
                # 部署指南

                总览内容。

                ## Docker

                Docker 部署说明。

                ### 网络

                容器网络配置说明。

                ## 常见问题

                排查步骤。
                """;

        List<TextChunker.ChunkResult> chunks = chunker.chunk("运维手册.md", rawText);

        assertEquals(4, chunks.size());
        assertEquals(List.of("部署指南", "部署指南 > Docker", "部署指南 > Docker > 网络", "部署指南 > 常见问题"),
                chunks.stream().map(TextChunker.ChunkResult::sectionPath).toList());
        assertEquals(3, chunks.get(0).startLine());
        assertEquals(3, chunks.get(0).endLine());
        assertEquals(7, chunks.get(1).startLine());
        assertEquals(7, chunks.get(1).endLine());
        assertEquals("[运维手册.md > 部署指南 > Docker]\nDocker 部署说明。", chunks.get(1).content());
        assertTrue(chunks.stream().anyMatch(chunk -> chunk.content().contains("总览内容。")));
        assertTrue(chunks.stream().anyMatch(chunk -> chunk.content().contains("容器网络配置说明。")));
        assertTrue(chunks.stream().anyMatch(chunk -> chunk.content().contains("排查步骤。")));
        for (int i = 0; i < chunks.size(); i++) {
            assertEquals(i, chunks.get(i).chunkIndex());
        }
    }

    /**
     * 验证 1200 字无空行段落会被有限次硬切，切片之间保留指定重叠且拼回后内容完整。
     */
    @Test
    void oversizedParagraphIsHardSplitWithOverlap() {
        TextChunker chunker = new TextChunker(500, 80);
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < 1200; i++) {
            text.append((char) ('a' + (i % 26)));
        }
        String paragraph = text.toString();

        List<TextChunker.ChunkResult> chunks = chunker.chunk("长文档.md", paragraph);
        List<String> bodies = chunks.stream()
                .map(chunk -> chunk.content().substring(chunk.content().indexOf('\n') + 1))
                .toList();

        assertEquals(3, chunks.size());
        assertEquals(List.of(500, 500, 360), bodies.stream().map(String::length).toList());
        assertEquals(bodies.get(0).substring(420), bodies.get(1).substring(0, 80));
        assertEquals(bodies.get(1).substring(420), bodies.get(2).substring(0, 80));
        assertEquals(paragraph, bodies.get(0) + bodies.get(1).substring(80) + bodies.get(2).substring(80));
        for (TextChunker.ChunkResult chunk : chunks) {
            assertEquals((int) Math.ceil(chunk.content().length() / 2.0), chunk.tokenCount());
        }
    }

    /**
     * 验证普通段落会在不超过块大小的前提下聚合，并在相邻切片之间保留尾部重叠上下文。
     */
    @Test
    void normalParagraphsAggregateAndCarryOverlap() {
        TextChunker chunker = new TextChunker(50, 10);
        String first = "甲".repeat(28);
        String second = "乙".repeat(28);
        String third = "丙".repeat(28);

        List<TextChunker.ChunkResult> chunks = chunker.chunk("手册.md", first + "\n\n" + second + "\n\n" + third);
        List<String> bodies = chunks.stream()
                .map(chunk -> chunk.content().substring(chunk.content().indexOf('\n') + 1))
                .toList();

        assertEquals(3, chunks.size());
        assertTrue(bodies.stream().allMatch(body -> body.length() <= 50));
        assertEquals(bodies.get(0).substring(18), bodies.get(1).substring(0, 10));
        assertEquals(bodies.get(1).substring(30), bodies.get(2).substring(0, 10));
        assertTrue(bodies.get(0).contains(first));
        assertTrue(bodies.get(1).contains(second));
        assertTrue(bodies.get(2).contains(third));
    }

    /**
     * 验证块大小非正数或重叠不小于块大小时构造立即失败，避免生成零或负步长导致切分死循环。
     */
    @Test
    void invalidChunkConfigurationThrowsIllegalArgumentException() {
        assertThrows(IllegalArgumentException.class, () -> new TextChunker(100, 100));
        assertThrows(IllegalArgumentException.class, () -> new TextChunker(100, 120));
        assertThrows(IllegalArgumentException.class, () -> new TextChunker(100, -1));
        assertThrows(IllegalArgumentException.class, () -> new TextChunker(0, 0));
    }
}
