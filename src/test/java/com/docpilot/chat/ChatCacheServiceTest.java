package com.docpilot.chat;

import com.docpilot.common.HashUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link ChatCacheService} 的单元测试，覆盖缓存准入拦截、JSON 与 TTL 写入、版本化 Key 构建及 Redis 故障降级。
 */
class ChatCacheServiceTest {

    private static final String CACHE_KEY = "docpilot:qa:1:v3:abc";
    private static final String ANSWER = "订单默认 30分钟自动关闭[1]。";
    private static final List<ChatDtos.CitationCard> CITATIONS = List.of(
            new ChatDtos.CitationCard(1, 42L, 10L, "手册.md", "超时策略", "订单默认 30分钟自动关闭。", 5, 8));

    private StringRedisTemplate stringRedisTemplate;
    private ValueOperations<String, String> valueOperations;
    private JdbcTemplate jdbcTemplate;
    private ChatCacheService cacheService;

    /**
     * 为每个测试创建独立的 Redis、数据库 Mock 与真实 JSON 序列化器。
     */
    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        stringRedisTemplate = mock(StringRedisTemplate.class);
        valueOperations = mock(ValueOperations.class);
        jdbcTemplate = mock(JdbcTemplate.class);
        cacheService = new ChatCacheService(
                stringRedisTemplate, jdbcTemplate, new com.fasterxml.jackson.databind.ObjectMapper(), 0.65, 60);
    }

    /**
     * 验证键为空、拒答、非法引用、未核实标识、低相似度及空白回答任一出现时都不会触碰 Redis。
     */
    @Test
    void rejectsAllLowConfidenceConditionsWithoutTouchingRedis() {
        assertFalse(cacheService.putIfEligible(
                null, ANSWER, CITATIONS, 0.9, false, 0, List.of()));
        assertFalse(cacheService.putIfEligible(
                CACHE_KEY, ANSWER, CITATIONS, 0.9, true, 0, List.of()));
        assertFalse(cacheService.putIfEligible(
                CACHE_KEY, ANSWER, CITATIONS, 0.9, false, 1, List.of()));
        assertFalse(cacheService.putIfEligible(
                CACHE_KEY, ANSWER, CITATIONS, 0.9, false, 0, List.of("99999")));
        assertFalse(cacheService.putIfEligible(
                CACHE_KEY, ANSWER, CITATIONS, 0.64, false, 0, List.of()));
        assertFalse(cacheService.putIfEligible(
                CACHE_KEY, "   ", CITATIONS, 0.9, false, 0, List.of()));

        verifyNoInteractions(stringRedisTemplate);
        verifyNoInteractions(valueOperations);
    }

    /**
     * 验证高置信边界值可以写入缓存，内容为完整 JSON 且 TTL 配置为 60 分钟。
     */
    @Test
    void writesEligibleAnswerAsJsonWithConfiguredTtl() throws Exception {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);

        boolean stored = cacheService.putIfEligible(
                CACHE_KEY, ANSWER, CITATIONS, 0.65, false, 0, List.of());

        assertTrue(stored);
        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(valueOperations).set(eq(CACHE_KEY), payloadCaptor.capture(), eq(Duration.ofMinutes(60)));
        ChatCacheService.CachedAnswer cached = new com.fasterxml.jackson.databind.ObjectMapper()
                .readValue(payloadCaptor.getValue(), ChatCacheService.CachedAnswer.class);
        assertEquals(new ChatCacheService.CachedAnswer(ANSWER, CITATIONS, 0.65), cached);
    }

    /**
     * 验证 Redis 读取抛出数据访问异常时优雅降级为空结果。
     */
    @Test
    void returnsEmptyWhenRedisReadFails() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get(CACHE_KEY))
                .thenThrow(new DataAccessResourceFailureException("redis unavailable"));

        assertTrue(cacheService.get(CACHE_KEY).isEmpty());
    }

    /**
     * 验证缓存内容不是合法 JSON 时降级为未命中，不把反序列化异常扩散到问答主链路。
     */
    @Test
    void returnsEmptyWhenCachedJsonIsInvalid() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.get("broken-key")).thenReturn("{not-json");

        assertTrue(cacheService.get("broken-key").isEmpty());
    }

    /**
     * 验证 Redis 写入异常时返回 false，由调用方忽略缓存失败并继续返回正常回答。
     */
    @Test
    void returnsFalseWhenRedisWriteFails() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        doThrow(new DataAccessResourceFailureException("redis unavailable"))
                .when(valueOperations).set(anyString(), anyString(), any(Duration.class));

        assertFalse(cacheService.putIfEligible(
                CACHE_KEY, ANSWER, CITATIONS, 0.9, false, 0, List.of()));
    }

    /**
     * 验证缓存键使用排序去重后的知识库版本和归一化问题的 SHA-256，不包含原始问题文本。
     */
    @Test
    @SuppressWarnings("unchecked")
    void buildsVersionedKeyFromKbVersionsAndNormalizedQuestionHash() {
        when(jdbcTemplate.query(anyString(), any(RowMapper.class), any(Object[].class)))
                .thenReturn(List.of("1:v3", "2:v1"));

        String key = cacheService.buildCacheKey("  Order   超时\n 怎么办  ", List.of(2L, 1L, 2L));

        String expectedHash = HashUtils.sha256Hex(
                new ByteArrayInputStream("order 超时 怎么办".getBytes(StandardCharsets.UTF_8)));
        assertEquals("docpilot:qa:1:v3,2:v1:" + expectedHash, key);
    }

    /**
     * 验证允许知识库列表为空时不查询数据库并直接返回空缓存键。
     */
    @Test
    void returnsNullKeyWhenAllowedKbIdsAreEmpty() {
        assertNull(cacheService.buildCacheKey("问题", List.of()));
        assertNull(cacheService.buildCacheKey("问题", null));
        verifyNoInteractions(jdbcTemplate);
        verifyNoInteractions(stringRedisTemplate);
    }
}
