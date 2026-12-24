package com.docpilot.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.OffsetDateTime;

/**
 * 管理员用户与部门管理接口的数据传输对象，统一约束请求参数并隔离敏感的密码字段。
 */
public final class AdminDtos {

    /**
     * 禁止实例化仅用于组织数据传输对象的容器类。
     */
    private AdminDtos() {
    }

    /**
     * 部门响应，包含关联用户数与知识库数统计。
     *
     * @param id 部门主键
     * @param name 部门名称
     * @param userCount 关联用户数量
     * @param kbCount 关联知识库数量
     * @param createdAt 创建时间
     */
    public record DeptResponse(Long id, String name, long userCount, long kbCount, OffsetDateTime createdAt) {
    }

    /**
     * 创建或重命名部门的请求。
     *
     * @param name 部门名称，不可为空白且最长 64 个字符
     */
    public record DeptRequest(@NotBlank @Size(max = 64) String name) {
    }

    /**
     * 用户响应，仅返回账号公开信息，绝不包含密码摘要或明文密码。
     *
     * @param id 用户主键
     * @param username 登录用户名
     * @param role 用户角色
     * @param deptId 所属部门主键
     * @param deptName 所属部门名称
     * @param enabled 账号是否启用
     * @param createdAt 创建时间
     */
    public record UserResponse(
            Long id,
            String username,
            String role,
            Long deptId,
            String deptName,
            boolean enabled,
            OffsetDateTime createdAt) {
    }

    /**
     * 创建用户的请求。
     *
     * @param username 登录用户名，长度 3 到 64 个字符
     * @param password 原始密码，长度 6 到 128 个字符，服务端编码后保存
     * @param role 用户角色，必须为 ADMIN、EDITOR 或 USER
     * @param deptId 所属部门主键
     */
    public record CreateUserRequest(
            @NotBlank @Size(min = 3, max = 64) String username,
            @NotBlank @Size(min = 6, max = 128) String password,
            @NotBlank String role,
            @NotNull Long deptId) {
    }

    /**
     * 修改用户角色、部门与启用状态的请求。
     *
     * @param role 新角色
     * @param deptId 新所属部门主键
     * @param enabled 新启用状态
     */
    public record UpdateUserRequest(
            @NotBlank String role,
            @NotNull Long deptId,
            @NotNull Boolean enabled) {
    }

    /**
     * 管理员重置用户密码的请求。
     *
     * @param newPassword 新密码明文，长度 6 到 128 个字符，服务端编码后保存
     */
    public record ResetPasswordRequest(@NotBlank @Size(min = 6, max = 128) String newPassword) {
    }
}
