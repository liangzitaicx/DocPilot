package com.docpilot.auth;

import com.docpilot.common.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 认证接口控制器，提供登录和查询当前登录用户的能力。
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;

    /**
     * 创建认证控制器。
     *
     * @param authService 用于执行登录校验并签发访问令牌
     */
    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    /**
     * 校验登录凭据并为认证成功的用户签发 JWT。
     *
     * @param request 登录请求，用户名和密码均不可为空白
     * @return 统一成功响应，数据中包含访问令牌和用户信息
     */
    @PostMapping("/login")
    public ApiResponse<AuthService.LoginResponse> login(@Valid @RequestBody LoginRequest request) {
        return ApiResponse.ok(authService.login(request.username(), request.password()));
    }

    /**
     * 返回当前请求已认证的用户信息。
     *
     * @param user 由 Spring Security 认证上下文解析出的当前用户
     * @return 包含当前用户信息的统一成功响应
     */
    @GetMapping("/me")
    public ApiResponse<AuthUser> me(@AuthenticationPrincipal AuthUser user) {
        // @AuthenticationPrincipal 直接读取 JwtAuthenticationFilter 写入上下文的 AuthUser，避免重复解析令牌或信任客户端参数。
        return ApiResponse.ok(user);
    }
}
