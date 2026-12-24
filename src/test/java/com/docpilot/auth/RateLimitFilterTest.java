package com.docpilot.auth;

import com.docpilot.common.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link RateLimitFilter} 单元测试，覆盖登录/问答限流放行、超限 429 JSON、非目标请求跳过和 Redis 故障降级。
 */
class RateLimitFilterTest {

    private StringRedisTemplate stringRedisTemplate;
    private ValueOperations<String, String> valueOperations;
    private ObjectMapper objectMapper;
    private RateLimitFilter filter;

    /**
     * 为每个测试创建独立的 Redis Mock 与默认额度为 10/20 的限流过滤器。
     */
    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        stringRedisTemplate = mock(StringRedisTemplate.class);
        valueOperations = mock(ValueOperations.class);
        objectMapper = new ObjectMapper();
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        filter = new RateLimitFilter(stringRedisTemplate, objectMapper, 10, 20);
    }

    /**
     * 清理线程上的认证上下文，避免测试间互相影响。
     */
    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    /**
     * 验证登录请求按 X-Forwarded-For 第一段计数，未超限时放行并设置 60 秒窗口。
     */
    @Test
    void allowsLoginWithinLimitUsingFirstForwardedForIp() throws Exception {
        String expectedKey = "docpilot:rl:login:203.0.113.7";
        when(valueOperations.increment(expectedKey)).thenReturn(1L);
        MockHttpServletRequest request = post("/api/auth/login");
        request.setRemoteAddr("10.0.0.99");
        request.addHeader("X-Forwarded-For", "203.0.113.7, 10.0.0.1");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainCalled = new AtomicBoolean(false);

        filter.doFilter(request, response, (req, res) -> chainCalled.set(true));

        assertTrue(chainCalled.get());
        assertEquals(200, response.getStatus());
        verify(valueOperations).increment(expectedKey);
        verify(stringRedisTemplate).expire(expectedKey, Duration.ofSeconds(60));
    }

    /**
     * 验证已认证的问答请求优先按用户主键限流，超过 20 次时返回 429 统一 JSON 且不再继续过滤链。
     */
    @Test
    void rejectsChatOverLimitWithTooManyRequestsJson() throws Exception {
        AuthUser user = new AuthUser(7L, "alice", "USER", 1L);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        user, null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
        String expectedKey = "docpilot:rl:chat:7";
        when(valueOperations.increment(expectedKey)).thenReturn(21L);
        MockHttpServletRequest request = post("/api/chat/stream");
        request.setRemoteAddr("203.0.113.8");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainCalled = new AtomicBoolean(false);

        filter.doFilter(request, response, (req, res) -> chainCalled.set(true));

        assertFalse(chainCalled.get());
        assertEquals(429, response.getStatus());
        assertTrue(response.getContentType().startsWith("application/json"));
        JsonNode body = objectMapper.readTree(response.getContentAsString(StandardCharsets.UTF_8));
        assertEquals(ErrorCode.TOO_MANY_REQUESTS.getCode(), body.get("code").asInt());
        assertEquals(ErrorCode.TOO_MANY_REQUESTS.getMessage(), body.get("message").asText());
        assertTrue(body.get("data").isNull());
        verify(stringRedisTemplate, never()).expire(anyString(), any(Duration.class));
    }

    /**
     * 验证未认证的问答请求回退按客户端 IP 限流，并在达到上限的临界值仍放行。
     */
    @Test
    void allowsUnauthenticatedChatAtLimitUsingRemoteAddress() throws Exception {
        String expectedKey = "docpilot:rl:chat:198.51.100.9";
        when(valueOperations.increment(expectedKey)).thenReturn(20L);
        MockHttpServletRequest request = post("/api/chat/stream");
        request.setRemoteAddr("198.51.100.9");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainCalled = new AtomicBoolean(false);

        filter.doFilter(request, response, (req, res) -> chainCalled.set(true));

        assertTrue(chainCalled.get());
        verify(valueOperations).increment(expectedKey);
        verify(stringRedisTemplate, never()).expire(anyString(), any(Duration.class));
    }

    /**
     * 验证非 POST 或非目标路径的请求直接跳过限流且不访问 Redis。
     */
    @Test
    void skipsNonTargetRequests() throws Exception {
        MockHttpServletRequest getLogin = new MockHttpServletRequest("GET", "/api/auth/login");
        MockHttpServletResponse getLoginResponse = new MockHttpServletResponse();
        AtomicBoolean getChainCalled = new AtomicBoolean(false);
        filter.doFilter(getLogin, getLoginResponse, (req, res) -> getChainCalled.set(true));

        MockHttpServletRequest otherPost = post("/api/kbs");
        MockHttpServletResponse otherResponse = new MockHttpServletResponse();
        AtomicBoolean otherChainCalled = new AtomicBoolean(false);
        filter.doFilter(otherPost, otherResponse, (req, res) -> otherChainCalled.set(true));

        assertTrue(getChainCalled.get());
        assertTrue(otherChainCalled.get());
        verifyNoInteractions(stringRedisTemplate);
    }

    /**
     * 验证 Redis 计数异常时记录降级日志并放行请求，不返回 429 或中断过滤链。
     */
    @Test
    void degradesAndAllowsWhenRedisFails() throws Exception {
        String expectedKey = "docpilot:rl:login:192.0.2.15";
        when(valueOperations.increment(expectedKey))
                .thenThrow(new DataAccessResourceFailureException("redis unavailable"));
        MockHttpServletRequest request = post("/api/auth/login");
        request.setRemoteAddr("192.0.2.15");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainCalled = new AtomicBoolean(false);

        filter.doFilter(request, response, (req, res) -> chainCalled.set(true));

        assertTrue(chainCalled.get());
        assertEquals(200, response.getStatus());
        verify(stringRedisTemplate, never()).expire(anyString(), any(Duration.class));
    }

    /**
     * 构造指定路径的 POST 测试请求。
     *
     * @param path 请求路径
     * @return Mock HTTP 请求
     */
    private static MockHttpServletRequest post(String path) {
        return new MockHttpServletRequest("POST", path);
    }
}
