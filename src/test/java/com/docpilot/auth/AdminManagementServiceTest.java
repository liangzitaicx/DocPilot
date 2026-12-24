package com.docpilot.auth;

import com.docpilot.common.BizException;
import com.docpilot.common.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.OffsetDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@link AdminManagementService} 单元测试，覆盖部门冲突、密码编码、管理员防自锁与保底管理员规则。
 */
class AdminManagementServiceTest {

    private static final String INSERT_USER_SQL =
            "INSERT INTO sys_user (username, password, role, dept_id, enabled) VALUES (?, ?, ?, ?, TRUE)";
    private static final String UPDATE_USER_SQL =
            "UPDATE sys_user SET role = ?, dept_id = ?, enabled = ?, "
                    + "token_version = token_version + 1 WHERE id = ?";
    private static final String UPDATE_PASSWORD_SQL =
            "UPDATE sys_user SET password = ?, token_version = token_version + 1 WHERE id = ?";
    private static final String ACTIVE_ADMIN_COUNT_SQL =
            "SELECT COUNT(*) FROM sys_user WHERE role = 'ADMIN' AND enabled = TRUE";

    private JdbcTemplate jdbcTemplate;
    private PasswordEncoder passwordEncoder;
    private TokenVersionService tokenVersionService;
    private AdminManagementService service;

    /**
     * 创建每个测试独立的 JdbcTemplate、PasswordEncoder Mock 与服务实例。
     */
    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        passwordEncoder = mock(PasswordEncoder.class);
        tokenVersionService = mock(TokenVersionService.class);
        service = new AdminManagementService(jdbcTemplate, passwordEncoder, tokenVersionService);
    }

    /**
     * 验证创建同名部门时抛出 CONFLICT，且不会执行插入。
     */
    @Test
    void createDeptRejectsDuplicateName() {
        when(jdbcTemplate.queryForObject(
                eq("SELECT COUNT(*) FROM sys_dept WHERE name = ?"), eq(Long.class), eq("研发部")))
                .thenReturn(1L);

        BizException exception = assertThrows(BizException.class, () -> service.createDept("  研发部  "));

        assertEquals(ErrorCode.CONFLICT, exception.getErrorCode());
        assertTrue(exception.getMessage().contains("部门名称"));
        verify(jdbcTemplate, never()).queryForObject(
                eq("INSERT INTO sys_dept (name) VALUES (?) RETURNING id, name, created_at"),
                any(RowMapper.class),
                any());
    }

    /**
     * 验证删除仍被用户引用的部门时抛出 CONFLICT，且不会执行删除。
     */
    @Test
    void deleteDeptRejectsWhenUsersStillReferenceIt() {
        when(jdbcTemplate.queryForObject(
                eq("SELECT COUNT(*) FROM sys_dept WHERE id = ?"), eq(Long.class), eq(7L)))
                .thenReturn(1L);
        when(jdbcTemplate.queryForObject(
                eq("SELECT COUNT(*) FROM sys_user WHERE dept_id = ?"), eq(Long.class), eq(7L)))
                .thenReturn(2L);

        BizException exception = assertThrows(BizException.class, () -> service.deleteDept(7L));

        assertEquals(ErrorCode.CONFLICT, exception.getErrorCode());
        assertTrue(exception.getMessage().contains("用户"));
        verify(jdbcTemplate, never()).update(eq("DELETE FROM sys_dept WHERE id = ?"), any(Object[].class));
    }

    /**
     * 验证删除仍被知识库引用的部门时抛出 CONFLICT，且不会执行删除。
     */
    @Test
    void deleteDeptRejectsWhenKnowledgeBasesStillReferenceIt() {
        when(jdbcTemplate.queryForObject(
                eq("SELECT COUNT(*) FROM sys_dept WHERE id = ?"), eq(Long.class), eq(8L)))
                .thenReturn(1L);
        when(jdbcTemplate.queryForObject(
                eq("SELECT COUNT(*) FROM sys_user WHERE dept_id = ?"), eq(Long.class), eq(8L)))
                .thenReturn(0L);
        when(jdbcTemplate.queryForObject(
                eq("SELECT COUNT(*) FROM knowledge_base WHERE dept_id = ?"), eq(Long.class), eq(8L)))
                .thenReturn(3L);

        BizException exception = assertThrows(BizException.class, () -> service.deleteDept(8L));

        assertEquals(ErrorCode.CONFLICT, exception.getErrorCode());
        assertTrue(exception.getMessage().contains("知识库"));
        verify(jdbcTemplate, never()).update(eq("DELETE FROM sys_dept WHERE id = ?"), any(Object[].class));
    }

    /**
     * 验证创建用户时非法角色直接抛出 BAD_REQUEST，不访问数据库也不编码密码。
     */
    @Test
    void createUserRejectsInvalidRoleBeforeEncodingPassword() {
        AdminDtos.CreateUserRequest request = new AdminDtos.CreateUserRequest(
                "alice", "secret1", "SUPER", 1L);

        BizException exception = assertThrows(BizException.class, () -> service.createUser(request));

        assertEquals(ErrorCode.BAD_REQUEST, exception.getErrorCode());
        verifyNoInteractions(jdbcTemplate);
        verifyNoInteractions(passwordEncoder);
    }

    /**
     * 验证创建用户时密码经过 PasswordEncoder 编码后才写入 sys_user。
     */
    @Test
    void createUserEncodesPasswordBeforeInsert() {
        AdminDtos.CreateUserRequest request = new AdminDtos.CreateUserRequest(
                "alice", "secret1", "USER", 1L);
        when(jdbcTemplate.queryForObject(
                eq("SELECT COUNT(*) FROM sys_dept WHERE id = ?"), eq(Long.class), eq(1L)))
                .thenReturn(1L);
        when(jdbcTemplate.queryForObject(
                eq("SELECT COUNT(*) FROM sys_user WHERE username = ?"), eq(Long.class), eq("alice")))
                .thenReturn(0L);
        when(jdbcTemplate.queryForList(
                eq("SELECT name FROM sys_dept WHERE id = ?"), eq(String.class), eq(1L)))
                .thenReturn(List.of("研发部"));
        when(passwordEncoder.encode("secret1")).thenReturn("$2a$encoded");
        when(jdbcTemplate.query(
                contains("WHERE u.username = ?"), any(RowMapper.class), eq("alice")))
                .thenReturn(List.of());

        service.createUser(request);

        verify(passwordEncoder).encode("secret1");
        verify(jdbcTemplate).update(
                eq(INSERT_USER_SQL), eq("alice"), eq("$2a$encoded"), eq("USER"), eq(1L));
    }

    /**
     * 验证并发导致用户名唯一键冲突时，DuplicateKeyException 被转换为 CONFLICT。
     */
    @Test
    void createUserConvertsDuplicateKeyToConflict() {
        AdminDtos.CreateUserRequest request = new AdminDtos.CreateUserRequest(
                "bob", "secret1", "EDITOR", 1L);
        when(jdbcTemplate.queryForObject(
                eq("SELECT COUNT(*) FROM sys_dept WHERE id = ?"), eq(Long.class), eq(1L)))
                .thenReturn(1L);
        when(jdbcTemplate.queryForObject(
                eq("SELECT COUNT(*) FROM sys_user WHERE username = ?"), eq(Long.class), eq("bob")))
                .thenReturn(0L);
        when(jdbcTemplate.queryForList(
                eq("SELECT name FROM sys_dept WHERE id = ?"), eq(String.class), eq(1L)))
                .thenReturn(List.of("研发部"));
        when(passwordEncoder.encode("secret1")).thenReturn("$2a$encoded");
        when(jdbcTemplate.update(
                eq(INSERT_USER_SQL), eq("bob"), eq("$2a$encoded"), eq("EDITOR"), eq(1L)))
                .thenThrow(new DuplicateKeyException("duplicate username"));

        BizException exception = assertThrows(BizException.class, () -> service.createUser(request));

        assertEquals(ErrorCode.CONFLICT, exception.getErrorCode());
        assertTrue(exception.getMessage().contains("用户名"));
    }

    /**
     * 验证管理员不能禁用当前登录的自己。
     */
    @Test
    void updateUserRejectsDisablingSelf() {
        AuthUser operator = new AuthUser(1L, "admin", "ADMIN", 1L);
        stubExistingUser(1L, userResponse(1L, "admin", "ADMIN", 1L, true));
        stubDeptExists(1L);
        AdminDtos.UpdateUserRequest request = new AdminDtos.UpdateUserRequest("ADMIN", 1L, false);

        BizException exception = assertThrows(
                BizException.class, () -> service.updateUser(1L, request, operator));

        assertEquals(ErrorCode.BAD_REQUEST, exception.getErrorCode());
        assertTrue(exception.getMessage().contains("禁用"));
        verify(jdbcTemplate, never()).update(eq(UPDATE_USER_SQL), any(Object[].class));
    }

    /**
     * 验证管理员不能把自己降级为非 ADMIN 角色。
     */
    @Test
    void updateUserRejectsDemotingSelf() {
        AuthUser operator = new AuthUser(1L, "admin", "ADMIN", 1L);
        stubExistingUser(1L, userResponse(1L, "admin", "ADMIN", 1L, true));
        stubDeptExists(1L);
        AdminDtos.UpdateUserRequest request = new AdminDtos.UpdateUserRequest("EDITOR", 1L, true);

        BizException exception = assertThrows(
                BizException.class, () -> service.updateUser(1L, request, operator));

        assertEquals(ErrorCode.BAD_REQUEST, exception.getErrorCode());
        assertTrue(exception.getMessage().contains("降级"));
        verify(jdbcTemplate, never()).update(eq(UPDATE_USER_SQL), any(Object[].class));
    }

    /**
     * 验证修改其他管理员导致系统中没有启用的 ADMIN 时拒绝操作。
     */
    @Test
    void updateUserRejectsWhenNoEnabledAdminWouldRemain() {
        AuthUser operator = new AuthUser(1L, "admin", "ADMIN", 1L);
        stubExistingUser(2L, userResponse(2L, "backup_admin", "ADMIN", 1L, true));
        stubDeptExists(1L);
        when(jdbcTemplate.queryForObject(eq(ACTIVE_ADMIN_COUNT_SQL), eq(Long.class)))
                .thenReturn(1L);
        AdminDtos.UpdateUserRequest request = new AdminDtos.UpdateUserRequest("USER", 1L, true);

        BizException exception = assertThrows(
                BizException.class, () -> service.updateUser(2L, request, operator));

        assertEquals(ErrorCode.CONFLICT, exception.getErrorCode());
        assertTrue(exception.getMessage().contains("管理员"));
        verify(jdbcTemplate, never()).update(eq(UPDATE_USER_SQL), any(Object[].class));
    }

    /**
     * 验证更新用户时 SQL 同步递增 token_version，并在更新后清除该用户的令牌版本缓存。
     */
    @Test
    void updateUserIncrementsTokenVersionAndEvictsCache() {
        AuthUser operator = new AuthUser(1L, "admin", "ADMIN", 1L);
        stubExistingUser(2L, userResponse(2L, "bob", "EDITOR", 1L, true));
        stubDeptExists(1L);
        when(jdbcTemplate.queryForList(
                eq("SELECT name FROM sys_dept WHERE id = ?"), eq(String.class), eq(1L)))
                .thenReturn(List.of("研发部"));
        AdminDtos.UpdateUserRequest request = new AdminDtos.UpdateUserRequest("EDITOR", 1L, true);

        AdminDtos.UserResponse updated = service.updateUser(2L, request, operator);

        assertEquals(2L, updated.id());
        assertEquals("EDITOR", updated.role());
        verify(jdbcTemplate).update(UPDATE_USER_SQL, "EDITOR", 1L, true, 2L);
        verify(tokenVersionService).evictCache(2L);
    }

    /**
     * 验证重置密码时 SQL 同步递增 token_version，并在更新后清除该用户的令牌版本缓存。
     */
    @Test
    void resetPasswordIncrementsTokenVersionAndEvictsCache() {
        when(jdbcTemplate.queryForObject(
                eq("SELECT COUNT(*) FROM sys_user WHERE id = ?"), eq(Long.class), eq(2L)))
                .thenReturn(1L);
        when(passwordEncoder.encode("newPass123")).thenReturn("$2a$new");

        service.resetPassword(2L, "newPass123");

        verify(passwordEncoder).encode("newPass123");
        verify(jdbcTemplate).update(UPDATE_PASSWORD_SQL, "$2a$new", 2L);
        verify(tokenVersionService).evictCache(2L);
    }

    /**
     * 为查询单个用户的 JdbcTemplate Query 调用设置返回值。
     *
     * @param userId 用户主键
     * @param user 模拟返回的用户信息
     */
    private void stubExistingUser(Long userId, AdminDtos.UserResponse user) {
        when(jdbcTemplate.query(
                contains("WHERE u.id = ?"), any(RowMapper.class), eq(userId)))
                .thenReturn(List.of(user));
    }

    /**
     * 模拟指定部门存在。
     *
     * @param deptId 部门主键
     */
    private void stubDeptExists(Long deptId) {
        when(jdbcTemplate.queryForObject(
                eq("SELECT COUNT(*) FROM sys_dept WHERE id = ?"), eq(Long.class), eq(deptId)))
                .thenReturn(1L);
    }

    /**
     * 构造测试用用户响应对象，不包含任何密码字段。
     *
     * @param id 用户主键
     * @param username 用户名
     * @param role 角色
     * @param deptId 部门主键
     * @param enabled 是否启用
     * @return 测试用户响应
     */
    private static AdminDtos.UserResponse userResponse(
            Long id, String username, String role, Long deptId, boolean enabled) {
        return new AdminDtos.UserResponse(
                id, username, role, deptId, "研发部", enabled, OffsetDateTime.now());
    }
}
