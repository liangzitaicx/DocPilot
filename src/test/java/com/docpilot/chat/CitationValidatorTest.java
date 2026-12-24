package com.docpilot.chat;

import com.docpilot.retrieval.RetrievedChunk;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link CitationValidator} 的单元测试，覆盖合法引用保留、非法引用移除、关键数字核验及重复引用去重。
 */
class CitationValidatorTest {

    private final CitationValidator validator = new CitationValidator();

    /**
     * 验证合法引用编号完整保留，validIndices 按首次出现顺序去重且没有非法引用被移除。
     */
    @Test
    void validCitationsArePreservedAndDeduplicatedInOrder() {
        List<RetrievedChunk> chunks = List.of(chunk("部署说明。"), chunk("回滚说明。"));
        String answer = "先检查配置[1]，再执行发布[2]，必要时再次核对配置[1]。";

        CitationValidator.ValidationResult result = validator.validate(answer, chunks);

        assertEquals(answer, result.cleanedAnswer());
        assertEquals(List.of(1, 2), result.validIndices());
        assertEquals(0, result.invalidRemovedCount());
        assertTrue(result.unverifiedTokens().isEmpty());
    }

    /**
     * 验证越界的 [0]、[9] 被移除并准确统计数量，同时保留合法引用。
     */
    @Test
    void invalidCitationsAreRemovedAndCounted() {
        List<RetrievedChunk> chunks = List.of(chunk("第一份资料。"), chunk("第二份资料。"));
        String answer = "伪造来源[0]和[9]，真实来源[2]。";

        CitationValidator.ValidationResult result = validator.validate(answer, chunks);

        assertEquals("伪造来源和，真实来源[2]。", result.cleanedAnswer());
        assertEquals(List.of(2), result.validIndices());
        assertEquals(2, result.invalidRemovedCount());
    }

    /**
     * 验证回答中的错误码和带单位数字在引用原文中存在时不会被误报。
     */
    @Test
    void verifiedErrorCodeAndUnitNumberProduceNoUnverifiedTokens() {
        List<RetrievedChunk> chunks = List.of(
                chunk("错误码 40023 表示触发限流；订单默认 30分钟自动关闭。"));
        String answer = "错误码 40023[1] 表示触发限流，订单默认 30分钟[1] 自动关闭。";

        CitationValidator.ValidationResult result = validator.validate(answer, chunks);

        assertEquals(List.of(1), result.validIndices());
        assertEquals(0, result.invalidRemovedCount());
        assertTrue(result.unverifiedTokens().isEmpty());
    }

    /**
     * 验证引用原文中不存在的错误码和带单位数字会被识别为未核实标识。
     */
    @Test
    void fabricatedErrorCodeAndUnitNumberAreFlagged() {
        List<RetrievedChunk> chunks = List.of(
                chunk("错误码 40023 表示触发限流；订单默认 30分钟自动关闭。"));
        String answer = "错误码 40023[1] 需要重试 99999 次，超时时间为 60分钟[1]。";

        CitationValidator.ValidationResult result = validator.validate(answer, chunks);

        assertEquals(answer, result.cleanedAnswer());
        assertEquals(List.of(1), result.validIndices());
        assertEquals(0, result.invalidRemovedCount());
        assertEquals(List.of("99999", "60分钟"), result.unverifiedTokens());
    }

    /**
     * 验证重复出现的合法引用仅保留一次，且引用编号本身不会被当作未核实数字。
     */
    @Test
    void repeatedCitationsDoNotCreateUnverifiedNumbers() {
        List<RetrievedChunk> chunks = List.of(chunk("默认超时时间为 30分钟。"));
        String answer = "默认超时时间为 30分钟[1]，详细配置可再次查阅[1]。";

        CitationValidator.ValidationResult result = validator.validate(answer, chunks);

        assertEquals(List.of(1), result.validIndices());
        assertEquals(0, result.invalidRemovedCount());
        assertEquals(answer, result.cleanedAnswer());
        assertTrue(result.unverifiedTokens().isEmpty());
    }

    /**
     * 验证版本号、英文错误码和带单位数字在英文大小写不同但原文存在时可通过校验。
     */
    @Test
    void englishIdentifiersAndUnitsAreComparedIgnoringCase() {
        List<RetrievedChunk> chunks = List.of(
                chunk("版本 V2.1 至少需要 512MB 内存，错误码 ERR-A1 表示配置无效。"));
        String answer = "版本 v2.1[1] 至少需要 512mb[1] 内存，错误码 err-a1[1] 表示配置无效。";

        CitationValidator.ValidationResult result = validator.validate(answer, chunks);

        assertTrue(result.unverifiedTokens().isEmpty());
        assertFalse(result.validIndices().isEmpty());
    }

    /**
     * 验证 50分钟 不会被原文中的 150分钟 子串误判为已核实。
     */
    @Test
    void partialNumberSubstringIsNotTreatedAsVerified() {
        List<RetrievedChunk> chunks = List.of(chunk("单次任务最长允许执行 150分钟。"));
        String answer = "单次任务最长允许执行 50分钟[1]。";

        CitationValidator.ValidationResult result = validator.validate(answer, chunks);

        assertEquals(List.of("50分钟"), result.unverifiedTokens());
    }

    /**
     * 构造带有指定正文的测试切片。
     *
     * @param content 切片正文
     * @return 用于引用校验的测试切片
     */
    private static RetrievedChunk chunk(String content) {
        return new RetrievedChunk(1L, 1L, 1L, "handbook.md", "部署指南", content, 0.9, 0.03, true, 1, 3);
    }
}
