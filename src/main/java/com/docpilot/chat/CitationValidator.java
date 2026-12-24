package com.docpilot.chat;

import com.docpilot.retrieval.RetrievedChunk;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 回答引用与关键数字校验器，移除越界引用编号，并核验错误码、版本号、金额和阈值等关键标识是否有原文依据。
 */
@Component
public class CitationValidator {

    private static final Pattern CITATION_PATTERN = Pattern.compile("\\[(\\d+)\\]");

    // 统一忽略英文大小写；带单位数字放在版本号前，避免把 1.5小时 这类带单位小数误拆成版本 1.5。
    private static final Pattern KEY_TOKEN_PATTERN = Pattern.compile(
            "ERR[-_][A-Z0-9]+"
                    + "|\\d+(?:\\.\\d+)?(?:%|ms|MB|GB|s|分钟|小时|天|元)"
                    + "|v?\\d+\\.\\d+(?:\\.\\d+)*"
                    + "|\\d{4,}",
            Pattern.CASE_INSENSITIVE);

    /**
     * 校验回答中的引用编号白名单与关键标识原文依据。
     *
     * @param answer 大模型原始回答
     * @param chunks 本次召回的切片列表，列表顺序对应引用编号 [1] 到 [N]
     * @return 清理后的回答、有效引用编号、被移除的非法引用数量及未核实关键标识列表
     */
    public ValidationResult validate(String answer, List<RetrievedChunk> chunks) {
        String safeAnswer = answer == null ? "" : answer;
        List<RetrievedChunk> safeChunks = chunks == null ? List.of() : chunks;

        StringBuilder cleaned = new StringBuilder(safeAnswer.length());
        Set<Integer> validIndexSet = new LinkedHashSet<>();
        int invalidRemovedCount = 0;

        Matcher citationMatcher = CITATION_PATTERN.matcher(safeAnswer);
        int lastEnd = 0;
        while (citationMatcher.find()) {
            cleaned.append(safeAnswer, lastEnd, citationMatcher.start());
            String rawCitation = citationMatcher.group();
            Integer citationIndex = parseCitationIndex(citationMatcher.group(1));
            if (citationIndex != null && citationIndex >= 1 && citationIndex <= safeChunks.size()) {
                // 合法编号保留原样，并用有序集合确保 validIndices 按首次出现顺序去重。
                cleaned.append(rawCitation);
                validIndexSet.add(citationIndex);
            } else {
                // 越界或伪造编号会误导用户以为存在对应来源，必须从最终回答中移除。
                invalidRemovedCount++;
            }
            lastEnd = citationMatcher.end();
        }
        cleaned.append(safeAnswer, lastEnd, safeAnswer.length());
        String cleanedAnswer = cleaned.toString();
        List<Integer> validIndices = List.copyOf(validIndexSet);

        // 合法引用编号只是来源标记而非正文技术数字，提取前先全部移除，避免把 [1] 等编号误报为未核实数字。
        String answerWithoutCitations = CITATION_PATTERN.matcher(cleanedAnswer).replaceAll("");
        StringBuilder evidence = new StringBuilder();
        if (validIndices.isEmpty()) {
            // 没有任何有效引用时退回到全部召回切片做弱校验，仍能发现完全脱离上下文的编造数字。
            for (RetrievedChunk chunk : safeChunks) {
                appendContent(evidence, chunk);
            }
        } else {
            // 存在有效引用时只核验这些切片的原文，防止借用未引用切片中的真实数字“借真编号说假数字”。
            for (Integer validIndex : validIndices) {
                appendContent(evidence, safeChunks.get(validIndex - 1));
            }
        }
        String evidenceLower = evidence.toString().toLowerCase(Locale.ROOT);

        Set<String> checkedTokens = new LinkedHashSet<>();
        List<String> unverifiedTokens = new ArrayList<>();
        Matcher tokenMatcher = KEY_TOKEN_PATTERN.matcher(answerWithoutCitations);
        while (tokenMatcher.find()) {
            String token = tokenMatcher.group();
            String normalizedToken = token.toLowerCase(Locale.ROOT);
            // 对相同标识去重，英文标识按小写归一化后再比较，避免大小写差异造成误报或重复提示。
            if (!checkedTokens.add(normalizedToken)) {
                continue;
            }
            if (!evidenceContainsToken(evidenceLower, normalizedToken)) {
                unverifiedTokens.add(token);
            }
        }
        return new ValidationResult(cleanedAnswer, validIndices, invalidRemovedCount, List.copyOf(unverifiedTokens));
    }

    /**
     * 按边界匹配校验关键标识是否存在于原文中，避免 {@code 50分钟} 被原文里的 {@code 150分钟} 误判为已核实。
     *
     * @param evidenceLower 小写后的引用切片原文
     * @param normalizedToken 小写后的关键标识
     * @return 原文中存在独立匹配时返回 {@code true}
     */
    private static boolean evidenceContainsToken(String evidenceLower, String normalizedToken) {
        String regex = "(?<![a-z0-9_.])" + Pattern.quote(normalizedToken) + "(?![a-z0-9_])";
        return Pattern.compile(regex).matcher(evidenceLower).find();
    }

    /**
     * 解析引用编号，超长数字无法放入整型时返回 {@code null} 并按非法编号处理。
     *
     * @param digits 方括号内的数字字符串
     * @return 引用编号，无法解析时返回 {@code null}
     */
    private static Integer parseCitationIndex(String digits) {
        try {
            return Integer.valueOf(digits);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /**
     * 将切片的原始正文追加到校验语料中。
     *
     * @param evidence 校验语料缓冲
     * @param chunk 召回切片，可为空引用
     */
    private static void appendContent(StringBuilder evidence, RetrievedChunk chunk) {
        if (chunk != null && chunk.content() != null) {
            evidence.append(chunk.content()).append('\n');
        }
    }

    /**
     * 引用校验结果。
     *
     * @param cleanedAnswer 移除非法引用编号后的回答
     * @param validIndices 按首次出现顺序去重的合法引用编号
     * @param invalidRemovedCount 被移除的非法引用编号数量
     * @param unverifiedTokens 在引用切片原文中找不到依据的关键标识列表
     */
    public record ValidationResult(
            String cleanedAnswer,
            List<Integer> validIndices,
            int invalidRemovedCount,
            List<String> unverifiedTokens) {
    }
}
