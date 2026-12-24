package com.docpilot.auth;

import com.docpilot.common.ApiResponse;
import com.docpilot.common.ErrorCode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * 登录与问答接口的 Redis 固定窗口限流过滤器，分别在认证前按 IP、认证后优先按用户 ID 控制访问频率。
 */
// 刻意不加 @Component：由 SecurityConfig 显式注册在 JwtAuthenticationFilter 之后，避免 Boot 又把 Filter Bean 注册到全局 Servlet 链造成重复执行。
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);

    private static final String LOGIN_PATH = "/api/auth/login";
    private static final String CHAT_PATH = "/api/chat/stream";
    private static final String LOGIN_KEY_PREFIX = "docpilot:rl:login:";
    private static final String CHAT_KEY_PREFIX = "docpilot:rl:chat:";
    private static final Duration RATE_WINDOW = Duration.ofSeconds(60);
    private static final int DEFAULT_LOGIN_LIMIT_PER_MINUTE = 10;
    private static final int DEFAULT_CHAT_LIMIT_PER_MINUTE = 20;

    private final StringRedisTemplate stringRedisTemplate;
    private final ObjectMapper objectMapper;
    private final int loginLimitPerMinute;
    private final int chatLimitPerMinute;

    /**
     * 创建限流过滤器。
     *
     * @param stringRedisTemplate 用于执行原子计数与过期时间设置
     * @param objectMapper 用于写出统一的 429 JSON 响应
     * @param loginLimitPerMinute 登录接口每 60 秒允许的最大请求次数
     * @param chatLimitPerMinute 问答接口每 60 秒允许的最大请求次数
     */
    public RateLimitFilter(StringRedisTemplate stringRedisTemplate, ObjectMapper objectMapper,
                           int loginLimitPerMinute, int chatLimitPerMinute) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.objectMapper = objectMapper;
        this.loginLimitPerMinute = loginLimitPerMinute;
        this.chatLimitPerMinute = chatLimitPerMinute;
    }

    /**
     * 使用默认额度（登录 10 次/分钟、问答 20 次/分钟）创建限流过滤器。
     *
     * @param stringRedisTemplate 用于执行原子计数与过期时间设置
     * @param objectMapper 用于写出统一的 429 JSON 响应
     */
    public RateLimitFilter(StringRedisTemplate stringRedisTemplate, ObjectMapper objectMapper) {
        this(stringRedisTemplate, objectMapper, DEFAULT_LOGIN_LIMIT_PER_MINUTE, DEFAULT_CHAT_LIMIT_PER_MINUTE);
    }

    /**
     * 对目标 POST 接口执行固定窗口计数，未超限继续过滤链，超限直接输出 429 JSON。
     *
     * @param request 当前 HTTP 请求
     * @param response 当前 HTTP 响应
     * @param filterChain 后续过滤器链
     * @throws ServletException 后续过滤器执行失败时抛出
     * @throws IOException 写出限流响应或后续处理失败时抛出
     */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            filterChain.doFilter(request, response);
            return;
        }

        String path = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && path.startsWith(contextPath)) {
            path = path.substring(contextPath.length());
        }

        String rateLimitKey;
        int limit;
        if (LOGIN_PATH.equals(path)) {
            // 登录接口尚未认证，只能按客户端 IP 建立限流维度；X-Forwarded-For 取第一段以兼容反向代理链路。
            rateLimitKey = LOGIN_KEY_PREFIX + clientIp(request);
            limit = loginLimitPerMinute;
        } else if (CHAT_PATH.equals(path)) {
            // 问答接口位于 JWT 认证之后，优先按已认证用户计数，避免同一 NAT 出口下不同用户互相影响。
            rateLimitKey = CHAT_KEY_PREFIX + chatPrincipal(request);
            limit = chatLimitPerMinute;
        } else {
            filterChain.doFilter(request, response);
            return;
        }

        if (isAllowed(rateLimitKey, limit)) {
            filterChain.doFilter(request, response);
            return;
        }
        // 超限后不再继续过滤链，避免请求进入 Controller 消耗数据库、Embedding 或 LLM 资源。
        writeTooManyRequests(response);
    }

    /**
     * 使用 Redis INCR 原子累计当前窗口请求数，并在首次计数时设置 60 秒过期时间。
     *
     * @param key 限流 Redis Key
     * @param limit 当前窗口允许的最大次数
     * @return 放行时返回 {@code true}，超限时返回 {@code false}
     */
    private boolean isAllowed(String key, int limit) {
        try {
            Long currentCount = stringRedisTemplate.opsForValue().increment(key);
            if (currentCount == null) {
                log.warn("Redis 限流计数返回空值，降级放行: key={}", key);
                return true;
            }
            if (currentCount == 1L) {
                // 只在窗口第一次计数时设置 TTL，后续请求复用剩余窗口，避免每次重置导致窗口无限延长。
                stringRedisTemplate.expire(key, RATE_WINDOW);
            }
            return currentCount <= limit;
        } catch (Exception ex) {
            // 限流是保护性增强能力，Redis 抖动时降级放行，避免把登录和问答全站拖垮。
            log.warn("Redis 限流检查失败，降级放行: key={}", key, ex);
            return true;
        }
    }

    /**
     * 获取客户端 IP，优先取 X-Forwarded-For 第一段，否则回退到直连远程地址。
     *
     * @param request 当前 HTTP 请求
     * @return 客户端 IP 字符串
     */
    private static String clientIp(HttpServletRequest request) {
        String forwardedFor = request.getHeader("X-Forwarded-For");
        if (forwardedFor != null) {
            int commaIndex = forwardedFor.indexOf(',');
            String firstIp = (commaIndex >= 0 ? forwardedFor.substring(0, commaIndex) : forwardedFor).trim();
            if (!firstIp.isEmpty()) {
                return firstIp;
            }
        }
        return request.getRemoteAddr();
    }

    /**
     * 获取问答限流身份：已认证时使用用户主键，未认证时回退到客户端 IP。
     *
     * @param request 当前 HTTP 请求
     * @return 用户主键字符串或客户端 IP
     */
    private static String chatPrincipal(HttpServletRequest request) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null
                && authentication.isAuthenticated()
                && authentication.getPrincipal() instanceof AuthUser authUser
                && authUser.userId() != null) {
            return String.valueOf(authUser.userId());
        }
        return clientIp(request);
    }

    /**
     * 直接输出 HTTP 429 与统一 ApiResponse JSON，终止后续过滤链。
     *
     * @param response HTTP 响应
     * @throws IOException 写出 JSON 失败时抛出
     */
    private void writeTooManyRequests(HttpServletResponse response) throws IOException {
        ErrorCode errorCode = ErrorCode.TOO_MANY_REQUESTS;
        // 先设置状态、内容类型和字符集，再获取 Writer，保证中文提示按 UTF-8 输出且客户端能按 JSON 解析。
        response.setStatus(errorCode.getHttpStatus().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(
                response.getWriter(),
                ApiResponse.fail(errorCode.getCode(), errorCode.getMessage()));
    }
}
