package com.docpilot.auth;

import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * JWT 认证过滤器，从 Bearer 令牌还原用户身份并写入 Spring Security 上下文。
 *
 * <p>仅负责识别有效令牌，不直接处理认证失败响应；无效令牌交由后续安全链的 EntryPoint 统一返回 401 JSON。
 */
// 刻意不加 @Component：留到 SecurityConfig 显式注册，避免被 Spring Boot 自动注册为全局 Servlet Filter 而执行两次。
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtService jwtService;
    private final TokenVersionService tokenVersionService;

    /**
     * 创建 JWT 认证过滤器。
     *
     * @param jwtService 用于校验并解析访问令牌
     * @param tokenVersionService 用于校验令牌版本是否已被吊销
     */
    public JwtAuthenticationFilter(JwtService jwtService, TokenVersionService tokenVersionService) {
        this.jwtService = jwtService;
        this.tokenVersionService = tokenVersionService;
    }

    /**
     * 解析 Authorization 请求头中的 Bearer 令牌，成功时写入认证上下文，失败时清理上下文并继续过滤链。
     *
     * @param request 当前 HTTP 请求
     * @param response 当前 HTTP 响应
     * @param filterChain 后续过滤器链
     * @throws ServletException 后续过滤器处理失败时抛出
     * @throws IOException 读取请求或写入响应失败时抛出
     */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header != null && header.startsWith(BEARER_PREFIX)) {
            String token = header.substring(BEARER_PREFIX.length());
            try {
                JwtService.TokenClaims claims = jwtService.parseTokenWithVersion(token);
                AuthUser user = claims.user();
                if (!tokenVersionService.isTokenValid(user.userId(), claims.tokenVersion())) {
                    // 版本不一致、账号禁用或校验不可用时都按未认证处理，继续交由 EntryPoint 统一输出 401。
                    SecurityContextHolder.clearContext();
                } else {
                    // AuthUser 作为 principal 供控制器直接读取身份字段；角色统一加 ROLE_ 前缀以适配 hasRole 规则。
                    UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                            user, null, List.of(new SimpleGrantedAuthority("ROLE_" + user.role())));
                    SecurityContextHolder.getContext().setAuthentication(authentication);
                }
            } catch (JwtException | IllegalArgumentException ex) {
                // 不直接写 401 响应：清空上下文后继续过滤链，由 Security 的 EntryPoint 统一输出标准 JSON。
                SecurityContextHolder.clearContext();
            }
        }
        filterChain.doFilter(request, response);
    }
}
