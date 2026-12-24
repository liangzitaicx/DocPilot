package com.docpilot.auth;

/**
 * 已认证用户的身份信息，作为 JWT 载荷和 Spring Security principal 在请求链路中传递。
 *
 * @param userId 用户主键
 * @param username 登录用户名
 * @param role 用户角色，取值为 {@code ADMIN}、{@code EDITOR} 或 {@code USER}
 * @param deptId 所属部门主键
 */
public record AuthUser(Long userId, String username, String role, Long deptId) {

    /**
     * 判断当前用户是否具有管理员角色。
     *
     * @return 角色为 {@code ADMIN} 时返回 {@code true}，否则返回 {@code false}
     */
    public boolean isAdmin() {
        // 将常量放在左侧比较，避免 role 为 null 时触发空指针异常。
        return "ADMIN".equals(role);
    }
}
