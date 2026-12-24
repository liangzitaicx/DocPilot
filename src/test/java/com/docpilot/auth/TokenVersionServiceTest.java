package com.docpilot.auth;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link TokenVersionService} 单元测试，覆盖 Redis 命中、数据库回源、禁用哨兵、缓存异常回退及缓存清理。
 */
class TokenVersionServiceTest {

    private static final String CACHE_KEY = "docpilot:auth:tv:7";
    private static final String DB_QUERY = "SELECT token_version, enabled FROM sys_user WHERE id = ?";

    private StringRedisTemplate stringRedisTemplate;
    private ValueOperations<String, String> valueOperations;
    private JdbcTemplate jdbcTemplate;
    private TokenVersionService service;

    /**
     * 为每个测试创建独立的 Redis、JdbcTemplate Mock 与令牌版本服务。
     */
    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        stringRedisTemplate = mock(StringRedisTemplate.class);
        valueOperations = mock(ValueOperations.class);
        jdbcTemplate = mock(JdbcTemplate.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        service = new TokenVersionService(stringRedisTemplate, jdbcTemplate);
    }

    /**
     * 验证 Redis 命中且版本一致时直接放行，不查询数据库。
     */
    @Test
    void allowsMatchingVersionFromRedis() {
        when(valueOperations.get(CACHE_KEY)).thenReturn("3");

        assertTrue(service.isTokenValid(7L, 3));
        verifyNoInteractions(jdbcTemplate);
    }

    /**
     * 验证 Redis 命中但版本不一致时拒绝令牌。
     */
    @Test
    void rejectsMismatchedVersionFromRedis() {
        when(valueOperations.get(CACHE_KEY)).thenReturn("3");

        assertFalse(service.isTokenValid(7L, 2));
        verifyNoInteractions(jdbcTemplate);
    }

    /**
     * 验证禁用哨兵 -1 即使与令牌版本数值相同也必须拒绝。
     */
    @Test
    void rejectsDisabledSentinelEvenWhenTokenVersionIsMinusOne() {
        when(valueOperations.get(CACHE_KEY)).thenReturn("-1");

        assertFalse(service.isTokenValid(7L, -1));
        verifyNoInteractions(jdbcTemplate);
    }

    /**
     * 验证缓存未命中且数据库账号被禁用时拒绝，并把 -1 哨兵回填 Redis。
     */
    @Test
    void rejectsDisabledAccountAndBackfillsMinusOne() {
        when(valueOperations.get(CACHE_KEY)).thenReturn(null);
        when(jdbcTemplate.queryForList(DB_QUERY, 7L)).thenReturn(List.of(
                Map.<String, Object>of("token_version", 3, "enabled", false)));

        assertFalse(service.isTokenValid(7L, 3));
        verify(valueOperations).set(CACHE_KEY, "-1", Duration.ofMinutes(5));
    }

    /**
     * 验证缓存未命中时回源数据库，版本一致则放行并回填当前版本。
     */
    @Test
    void allowsMatchingDatabaseVersionAndBackfillsCache() {
        when(valueOperations.get(CACHE_KEY)).thenReturn(null);
        when(jdbcTemplate.queryForList(DB_QUERY, 7L)).thenReturn(List.of(
                Map.<String, Object>of("token_version", 4, "enabled", true)));

        assertTrue(service.isTokenValid(7L, 4));
        verify(valueOperations).set(CACHE_KEY, "4", Duration.ofMinutes(5));
    }

    /**
     * 验证缓存未命中时回源数据库，版本不一致则拒绝令牌。
     */
    @Test
    void rejectsMismatchedDatabaseVersion() {
        when(valueOperations.get(CACHE_KEY)).thenReturn(null);
        when(jdbcTemplate.queryForList(DB_QUERY, 7L)).thenReturn(List.of(
                Map.<String, Object>of("token_version", 5, "enabled", true)));

        assertFalse(service.isTokenValid(7L, 4));
        verify(valueOperations).set(CACHE_KEY, "5", Duration.ofMinutes(5));
    }

    /**
     * 验证 Redis 读取异常时回退数据库校验并放行版本一致的有效令牌。
     */
    @Test
    void fallsBackToDatabaseWhenRedisReadFails() {
        when(valueOperations.get(CACHE_KEY))
                .thenThrow(new DataAccessResourceFailureException("redis unavailable"));
        when(jdbcTemplate.queryForList(DB_QUERY, 7L)).thenReturn(List.of(
                Map.<String, Object>of("token_version", 6, "enabled", true)));

        assertTrue(service.isTokenValid(7L, 6));
        verify(jdbcTemplate).queryForList(DB_QUERY, 7L);
        verify(valueOperations, never()).set(anyString(), anyString(), org.mockito.ArgumentMatchers.any(Duration.class));
    }

    /**
     * 验证 Redis 与数据库同时异常时按安全优先拒绝令牌。
     */
    @Test
    void rejectsWhenDatabaseAlsoFails() {
        when(valueOperations.get(CACHE_KEY))
                .thenThrow(new DataAccessResourceFailureException("redis unavailable"));
        when(jdbcTemplate.queryForList(DB_QUERY, 7L))
                .thenThrow(new DataAccessResourceFailureException("db unavailable"));

        assertFalse(service.isTokenValid(7L, 6));
    }

    /**
     * 验证缓存失效入口删除对应 Redis Key，且两个兼容入口都能容忍 Redis 异常。
     */
    @Test
    void evictCacheDeletesKeyAndSwallowsRedisFailure() {
        service.evictCache(7L);
        verify(stringRedisTemplate).delete(CACHE_KEY);

        when(stringRedisTemplate.delete(CACHE_KEY))
                .thenThrow(new DataAccessResourceFailureException("redis unavailable"));

        assertDoesNotThrow(() -> service.evictCache(7L));
        assertDoesNotThrow(() -> service.evictOrUpdateAfterChange(7L));
        verify(stringRedisTemplate, times(3)).delete(CACHE_KEY);
    }
}
