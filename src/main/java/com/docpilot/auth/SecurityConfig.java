package com.docpilot.auth;

import com.docpilot.common.ApiResponse;
import com.docpilot.common.ErrorCode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Spring Security 配置，提供密码编码器，并规定无状态 REST API 的认证与错误响应行为。
 */
@Configuration
@EnableWebSecurity
// 开启方法级鉴权，后续接口可直接通过 @PreAuthorize 按角色声明访问规则。
@EnableMethodSecurity
public class SecurityConfig {

    /**
     * 创建 BCrypt 密码编码器，用于登录校验和测试账号密码初始化。
     *
     * @return 使用随机盐的 BCrypt 密码编码器
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        // BCrypt 每次编码自动生成随机盐，避免明文存储或可逆保存密码。
        return new BCryptPasswordEncoder();
    }

    /**
     * 配置无状态安全过滤链：放行公开接口、保护其余请求，并统一输出 401/403 JSON。
     *
     * @param http Spring Security 的 HTTP 配置入口
     * @param objectMapper 用于序列化统一错误响应
     * @param jwtService 用于校验并解析 Bearer 令牌
     * @param tokenVersionService 用于校验令牌版本是否被即时吊销
     * @param stringRedisTemplate 用于登录和问答接口的 Redis 限流计数
     * @param loginPerMinute 登录接口每分钟允许的请求次数
     * @param chatPerMinute 问答接口每分钟允许的请求次数
     * @return 构建完成的安全过滤链
     * @throws Exception 构建过滤链失败时抛出
     */
    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, ObjectMapper objectMapper,
                                                   JwtService jwtService,
                                                   TokenVersionService tokenVersionService,
                                                   StringRedisTemplate stringRedisTemplate,
                                                   @Value("${docpilot.rate-limit.login-per-minute:10}")
                                                   int loginPerMinute,
                                                   @Value("${docpilot.rate-limit.chat-per-minute:20}")
                                                   int chatPerMinute) throws Exception {
        JwtAuthenticationFilter jwtAuthenticationFilter =
                new JwtAuthenticationFilter(jwtService, tokenVersionService);
        RateLimitFilter rateLimitFilter =
                new RateLimitFilter(stringRedisTemplate, objectMapper, loginPerMinute, chatPerMinute);
        http
                // REST API 不依赖浏览器表单或会话 Cookie，关闭 CSRF 以免后续无状态 JWT 请求被令牌校验拦截。
                .csrf(AbstractHttpConfigurer::disable)
                // 认证状态完全由后续 JWT 承载，不创建 HttpSession，避免服务端会话共享和过期状态不一致。
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // JWT 过滤器需早于用户名密码认证过滤器执行，确保进入授权判断前上下文已写入已认证身份。
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                // 限流必须放在 JWT 之后才能拿到已认证 userId；手动 new 而不声明 Bean，避免 Boot 再次注册为全局 Servlet Filter。
                .addFilterAfter(rateLimitFilter, JwtAuthenticationFilter.class)
                // 仅放行健康检查、登录接口及容器内部 ASYNC/ERROR 转发，防止 SSE 结束后 Tomcat 分发 /error 被误拦报已提交异常。
                .authorizeHttpRequests(authorize -> authorize
                        .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR).permitAll()
                        .requestMatchers("/api/health", "/api/auth/login").permitAll()
                        .anyRequest().authenticated())
                // 用统一 JSON 替代默认登录页或空白 403，让前端始终按 ApiResponse 结构解析错误。
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, exception) ->
                                writeError(response, objectMapper, ErrorCode.UNAUTHORIZED))
                        .accessDeniedHandler((request, response, exception) ->
                                writeError(response, objectMapper, ErrorCode.FORBIDDEN)));
        return http.build();
    }

    /**
     * 将统一失败响应以 JSON 写入当前响应。
     *
     * @param response HTTP 响应
     * @param objectMapper JSON 序列化器
     * @param errorCode 错误码，提供 HTTP 状态、业务码和默认提示
     * @throws IOException 写入响应失败时抛出
     */
    private static void writeError(HttpServletResponse response, ObjectMapper objectMapper,
                                   ErrorCode errorCode) throws IOException {
        // 在获取 Writer 前设置状态、类型和字符集，避免响应提交后无法再修正头部或中文编码。
        response.setStatus(errorCode.getHttpStatus().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getWriter(),
                ApiResponse.fail(errorCode.getCode(), errorCode.getMessage()));
    }
}
