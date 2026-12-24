package com.docpilot.auth;

import jakarta.validation.constraints.NotBlank;

/**
 * 登录请求参数，在进入认证逻辑前通过非空校验拦截缺失或全空白的凭据。
 *
 * @param username 登录用户名，不可为空白
 * @param password 登录密码，不可为空白
 */
public record LoginRequest(@NotBlank String username, @NotBlank String password) {
}
