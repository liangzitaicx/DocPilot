package com.docpilot.ingest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 文档切片组件，按 Markdown 标题划分章节、按空行段落聚合正文，并在长段落内按重叠窗口硬切。
 */
@Component
public class TextChunker {

    private static final String PARAGRAPH_SEPARATOR = "\n\n";
    private static final Pattern HEADING_PATTERN = Pattern.compile("^(#{1,6})[ \\t]+(.+\\S)\\s*$");

    private final int chunkSize;
    private final int chunkOverlap;

    /**
     * 创建文本切片组件。
     *
     * @param chunkSize 单个切片的正文最大字符数
     * @param chunkOverlap 相邻切片之间保留的重叠字符数
     * @throws IllegalArgumentException chunkSize 非正数或 chunkOverlap 不在合法范围内时抛出
     */
    public TextChunker(@Value("${docpilot.rag.chunk-size:500}") int chunkSize,
                       @Value("${docpilot.rag.chunk-overlap:80}") int chunkOverlap) {
        if (chunkSize <= 0) {
            throw new IllegalArgumentException("chunkSize 必须大于 0");
        }
        // 硬切步长为 chunkSize - chunkOverlap，要求重叠严格小于块大小才能保证步长至少为 1，避免死循环。
        if (chunkOverlap < 0 || chunkOverlap >= chunkSize) {
            throw new IllegalArgumentException("chunkOverlap 必须满足 0 <= chunkOverlap < chunkSize");
        }
        this.chunkSize = chunkSize;
        this.chunkOverlap = chunkOverlap;
    }

    /**
     * 将原始文档文本切分为保留章节路径和重叠上下文的检索切片。
     *
     * @param docTitle 文档标题，用于拼接每个切片的上下文前缀
     * @param rawText 原始文档文本
     * @return 按出现顺序编号的切片列表，文本为空或全空白时返回空列表
     */
    public List<ChunkResult> chunk(String docTitle, String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return List.of();
        }
        // 先统一不同来源文本的换行符，后续标题识别和段落分隔都只处理 \n，避免出现漏切或多出空行。
        String normalized = rawText.replace("\r\n", "\n").replace('\r', '\n');

        List<ChunkResult> results = new ArrayList<>();
        Deque<Heading> headingStack = new ArrayDeque<>();
        List<String> paragraphs = new ArrayList<>();
        List<Integer> paragraphStartLines = new ArrayList<>();
        List<Integer> paragraphEndLines = new ArrayList<>();
        StringBuilder paragraph = new StringBuilder();
        int paragraphStartLine = 0;
        int paragraphEndLine = 0;

        String[] lines = normalized.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            int lineNumber = i + 1;
            Matcher headingMatcher = HEADING_PATTERN.matcher(line);
            if (headingMatcher.matches()) {
                finishParagraph(paragraph, paragraphStartLine, paragraphEndLine,
                        paragraphs, paragraphStartLines, paragraphEndLines);
                paragraphStartLine = 0;
                paragraphEndLine = 0;
                // 标题开启新章节，先按旧 sectionPath 输出当前章节缓冲，再切换路径，避免正文归属到错误章节。
                chunkSection(docTitle, buildSectionPath(headingStack),
                        paragraphs, paragraphStartLines, paragraphEndLines, results);
                paragraphs.clear();
                paragraphStartLines.clear();
                paragraphEndLines.clear();

                int level = headingMatcher.group(1).length();
                String headingTitle = headingMatcher.group(2).strip();
                // 用层级栈维护标题树：弹出同级及更深标题后再压入当前标题，从而得到正确的父子章节路径。
                while (!headingStack.isEmpty() && headingStack.peekLast().level() >= level) {
                    headingStack.removeLast();
                }
                headingStack.addLast(new Heading(level, headingTitle));
                continue;
            }

            if (line.isBlank()) {
                finishParagraph(paragraph, paragraphStartLine, paragraphEndLine,
                        paragraphs, paragraphStartLines, paragraphEndLines);
                paragraphStartLine = 0;
                paragraphEndLine = 0;
            } else {
                if (paragraph.length() == 0) {
                    paragraphStartLine = lineNumber;
                } else {
                    paragraph.append('\n');
                }
                paragraph.append(line);
                paragraphEndLine = lineNumber;
            }
        }
        finishParagraph(paragraph, paragraphStartLine, paragraphEndLine,
                paragraphs, paragraphStartLines, paragraphEndLines);
        chunkSection(docTitle, buildSectionPath(headingStack),
                paragraphs, paragraphStartLines, paragraphEndLines, results);
        return results;
    }

    /**
     * 将当前段落缓冲中的多行内容整理为一个段落并记录其原文起止行号，然后清空缓冲。
     */
    private static void finishParagraph(StringBuilder paragraph, int startLine, int endLine,
                                        List<String> paragraphs,
                                        List<Integer> startLines,
                                        List<Integer> endLines) {
        if (paragraph.length() == 0) {
            return;
        }
        String text = paragraph.toString();
        if (!text.isBlank()) {
            paragraphs.add(text);
            startLines.add(startLine);
            endLines.add(endLine);
        }
        paragraph.setLength(0);
    }

    /**
     * 按指定章节路径对一个章节内的段落进行聚合与切分。
     */
    private void chunkSection(String docTitle, String sectionPath,
                              List<String> paragraphs,
                              List<Integer> startLines,
                              List<Integer> endLines,
                              List<ChunkResult> results) {
        if (paragraphs.isEmpty()) {
            return;
        }
        SectionChunker sectionChunker = new SectionChunker(docTitle, sectionPath, results);
        for (int i = 0; i < paragraphs.size(); i++) {
            sectionChunker.addParagraph(paragraphs.get(i), startLines.get(i), endLines.get(i));
        }
        sectionChunker.flush();
    }

    /**
     * 根据标题栈构建以 {@code >} 分隔的章节路径。
     *
     * @param headingStack 按层级排列的标题栈
     * @return 章节路径，栈为空时返回 {@code null}
     */
    private static String buildSectionPath(Deque<Heading> headingStack) {
        if (headingStack.isEmpty()) {
            return null;
        }
        StringBuilder path = new StringBuilder();
        for (Heading heading : headingStack) {
            if (path.length() > 0) {
                path.append(" > ");
            }
            path.append(heading.title());
        }
        return path.toString();
    }

    /**
     * 返回文本末尾指定长度的后缀。
     *
     * @param text 原始文本
     * @param maxLength 最长保留字符数
     * @return 文本末尾最多 {@code maxLength} 个字符
     */
    private static String tail(String text, int maxLength) {
        return text.substring(Math.max(0, text.length() - maxLength));
    }

    /**
     * 文档切片结果。
     *
     * @param chunkIndex 从 0 开始的全局切片序号
     * @param sectionPath 所属章节路径，无标题时为 {@code null}
     * @param content 带文档名和章节上下文前缀的切片内容
     * @param tokenCount 按字符数一半向上取整估算的 token 数
     * @param startLine 切片正文在原文中的起始行号（1-based）
     * @param endLine 切片正文在原文中的结束行号（1-based）
     */
    public record ChunkResult(int chunkIndex, String sectionPath, String content, int tokenCount,
                              Integer startLine, Integer endLine) {
    }

    /**
     * Markdown 标题的层级与标题文本。
     *
     * @param level 标题级别，范围为 1 到 6
     * @param title 去除首尾空白后的标题文本
     */
    private record Heading(int level, String title) {
    }

    /**
     * 单个章节内的切片缓冲器，维护段落聚合、重叠上下文和整体切片序号。
     */
    private final class SectionChunker {

        private final String docTitle;
        private final String sectionPath;
        private final List<ChunkResult> results;
        private final StringBuilder buffer = new StringBuilder();
        private boolean hasNewContent;
        private Integer currentStartLine;
        private Integer currentEndLine;

        /**
         * 创建章节切片缓冲器。
         *
         * @param docTitle 文档标题
         * @param sectionPath 当前章节路径，无标题时为 {@code null}
         * @param results 全局切片结果列表
         */
        SectionChunker(String docTitle, String sectionPath, List<ChunkResult> results) {
            this.docTitle = docTitle;
            this.sectionPath = sectionPath;
            this.results = results;
        }

        /**
         * 向当前章节追加一个段落；普通段落参与聚合，超长段落直接按固定步长硬切。
         *
         * @param paragraph 段落文本
         */
        void addParagraph(String paragraph, int startLine, int endLine) {
            if (paragraph.length() > chunkSize) {
                addOversizedParagraph(paragraph, startLine, endLine);
            } else {
                addNormalParagraph(paragraph, startLine, endLine);
            }
        }

        private void addNormalParagraph(String paragraph, int startLine, int endLine) {
            if (hasNewContent) {
                if (buffer.length() + PARAGRAPH_SEPARATOR.length() + paragraph.length() <= chunkSize) {
                    buffer.append(PARAGRAPH_SEPARATOR).append(paragraph);
                    currentEndLine = endLine;
                    return;
                }
                flush();
            }

            // 此时缓冲为空或仅含上一片段的尾部重叠；若新段落接近上限，按剩余空间裁剪重叠，优先保证正文不超块大小。
            if (buffer.length() == 0) {
                buffer.append(paragraph);
            } else if (buffer.length() + PARAGRAPH_SEPARATOR.length() + paragraph.length() <= chunkSize) {
                buffer.append(PARAGRAPH_SEPARATOR).append(paragraph);
            } else {
                int allowedOverlap = chunkSize - PARAGRAPH_SEPARATOR.length() - paragraph.length();
                if (allowedOverlap > 0) {
                    String overlap = tail(buffer.toString(), Math.min(buffer.length(), allowedOverlap));
                    buffer.setLength(0);
                    buffer.append(overlap).append(PARAGRAPH_SEPARATOR).append(paragraph);
                } else {
                    buffer.setLength(0);
                    buffer.append(paragraph);
                }
            }
            currentStartLine = startLine;
            currentEndLine = endLine;
            hasNewContent = true;
        }

        private void addOversizedParagraph(String paragraph, int startLine, int endLine) {
            if (hasNewContent) {
                flush();
            }
            String content = buffer.length() == 0
                    ? paragraph
                    : buffer + PARAGRAPH_SEPARATOR + paragraph;
            buffer.setLength(0);
            hasNewContent = false;
            currentStartLine = null;
            currentEndLine = null;

            int start = 0;
            String lastSlice = "";
            // 步长恒为 chunkSize - chunkOverlap >= 1，每次起点严格前进，保证任意长度下都能在有限次数内结束。
            while (start < content.length()) {
                int end = (int) Math.min((long) content.length(), (long) start + chunkSize);
                lastSlice = content.substring(start, end);
                emit(lastSlice, startLine, endLine);
                if (end == content.length()) {
                    break;
                }
                start = end - chunkOverlap;
            }

            // 为后续短段落保留最后一片的尾部重叠，保证章节内相邻切片上下文连续。
            if (chunkOverlap > 0) {
                buffer.append(tail(lastSlice, chunkOverlap));
            }
        }

        void flush() {
            if (!hasNewContent) {
                return;
            }
            String body = buffer.toString();
            emit(body, currentStartLine, currentEndLine);
            buffer.setLength(0);
            if (chunkOverlap > 0) {
                buffer.append(tail(body, chunkOverlap));
            }
            currentStartLine = null;
            currentEndLine = null;
            hasNewContent = false;
        }

        private void emit(String body, Integer startLine, Integer endLine) {
            String header = sectionPath == null || sectionPath.isEmpty()
                    ? "[" + docTitle + "]"
                    : "[" + docTitle + " > " + sectionPath + "]";
            // 在正文前拼接文档名与章节路径，让向量和关键词召回都能利用切片所属上下文提升检索语义。
            String content = header + "\n" + body;
            // 无分词器依赖，按约两个字符一个 token 向上取整估算，仅用于展示和成本监控。
            int tokenCount = (int) Math.ceil(content.length() / 2.0);
            results.add(new ChunkResult(results.size(), sectionPath, content, tokenCount, startLine, endLine));
        }
    }
}
