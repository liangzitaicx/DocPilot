package com.docpilot.auth;

import com.docpilot.common.BizException;
import com.docpilot.common.ErrorCode;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 管理员用户与部门管理服务，负责组织数据 CRUD、账号角色保护和密码安全处理。
 */
@Service
public class AdminManagementService {

    private static final Set<String> VALID_ROLES = Set.of("ADMIN", "EDITOR", "USER");

    private static final String DEPT_SELECT_SQL =
            "SELECT d.id, d.name, COUNT(DISTINCT u.id) AS user_count, "
                    + "COUNT(DISTINCT kb.id) AS kb_count, d.created_at "
                    + "FROM sys_dept d "
                    + "LEFT JOIN sys_user u ON u.dept_id = d.id "
                    + "LEFT JOIN knowledge_base kb ON kb.dept_id = d.id ";
    private static final String DEPT_GROUP_BY_SQL = " GROUP BY d.id, d.name, d.created_at";
    private static final String LIST_DEPTS_SQL =
            DEPT_SELECT_SQL + DEPT_GROUP_BY_SQL + " ORDER BY d.id ASC";
    private static final String FIND_DEPT_SQL =
            DEPT_SELECT_SQL + "WHERE d.id = ?" + DEPT_GROUP_BY_SQL;
    private static final String INSERT_DEPT_SQL =
            "INSERT INTO sys_dept (name) VALUES (?) RETURNING id, name, created_at";
    private static final String UPDATE_DEPT_SQL = "UPDATE sys_dept SET name = ? WHERE id = ?";
    private static final String DELETE_DEPT_SQL = "DELETE FROM sys_dept WHERE id = ?";

    private static final String USER_SELECT_SQL =
            "SELECT u.id, u.username, u.role, u.dept_id, d.name AS dept_name, "
                    + "u.enabled, u.created_at "
                    + "FROM sys_user u LEFT JOIN sys_dept d ON d.id = u.dept_id";
    private static final String LIST_USERS_SQL = USER_SELECT_SQL + " ORDER BY u.id ASC";
    private static final String FIND_USER_BY_ID_SQL = USER_SELECT_SQL + " WHERE u.id = ?";
    private static final String FIND_USER_BY_USERNAME_SQL = USER_SELECT_SQL + " WHERE u.username = ?";
    private static final String INSERT_USER_SQL =
            "INSERT INTO sys_user (username, password, role, dept_id, enabled) VALUES (?, ?, ?, ?, TRUE)";
    private static final String UPDATE_USER_SQL =
            "UPDATE sys_user SET role = ?, dept_id = ?, enabled = ?, "
                    + "token_version = token_version + 1 WHERE id = ?";
    private static final String UPDATE_PASSWORD_SQL =
            "UPDATE sys_user SET password = ?, token_version = token_version + 1 WHERE id = ?";

    private final JdbcTemplate jdbcTemplate;
    private final PasswordEncoder passwordEncoder;
    private final TokenVersionService tokenVersionService;

    /**
     * 创建管理员管理服务。
     *
     * @param jdbcTemplate 用于读写部门、用户及关联统计
     * @param passwordEncoder 用于在创建用户和重置密码时生成密码摘要
     * @param tokenVersionService 用于在用户变更后清除 Redis 中的令牌版本缓存
     */
    public AdminManagementService(JdbcTemplate jdbcTemplate, PasswordEncoder passwordEncoder,
                                  TokenVersionService tokenVersionService) {
        this.jdbcTemplate = jdbcTemplate;
        this.passwordEncoder = passwordEncoder;
        this.tokenVersionService = tokenVersionService;
    }

    /**
     * 查询全部部门及其关联用户数、知识库数。
     *
     * @return 按部门主键升序排列的部门列表
     */
    public List<AdminDtos.DeptResponse> listDepts() {
        // 使用 COUNT(DISTINCT ...) 避免用户与知识库两个左连接产生笛卡尔积导致统计翻倍。
        return jdbcTemplate.query(LIST_DEPTS_SQL, AdminManagementService::mapDept);
    }

    /**
     * 创建新部门，名称会先去除首尾空白并校验唯一性。
     *
     * @param name 原始部门名称
     * @return 新创建的部门信息
     * @throws BizException 名称为空时抛出 {@link ErrorCode#BAD_REQUEST}，名称重复时抛出 {@link ErrorCode#CONFLICT}
     */
    public AdminDtos.DeptResponse createDept(String name) {
        String normalizedName = normalizeDeptName(name);
        if (count("SELECT COUNT(*) FROM sys_dept WHERE name = ?", normalizedName) > 0) {
            throw new BizException(ErrorCode.CONFLICT, "部门名称已存在");
        }
        try {
            AdminDtos.DeptResponse created = jdbcTemplate.queryForObject(
                    INSERT_DEPT_SQL,
                    (rs, rowNum) -> new AdminDtos.DeptResponse(
                            rs.getLong("id"),
                            rs.getString("name"),
                            0L,
                            0L,
                            rs.getObject("created_at", OffsetDateTime.class)),
                    normalizedName);
            if (created == null) {
                throw new IllegalStateException("创建部门未返回记录");
            }
            return created;
        } catch (DuplicateKeyException ex) {
            // 预检查与插入之间仍可能被并发请求抢先占用唯一名称，数据库唯一约束冲突统一转成业务 CONFLICT。
            throw new BizException(ErrorCode.CONFLICT, "部门名称已存在");
        }
    }

    /**
     * 修改部门名称并保留原有统计信息。
     *
     * @param deptId 部门主键
     * @param name 新部门名称
     * @return 更新后的部门信息
     * @throws BizException 部门不存在时抛出 {@link ErrorCode#NOT_FOUND}，名称为空时抛出
     *         {@link ErrorCode#BAD_REQUEST}，与其他部门重名时抛出 {@link ErrorCode#CONFLICT}
     */
    public AdminDtos.DeptResponse updateDept(Long deptId, String name) {
        String normalizedName = normalizeDeptName(name);
        AdminDtos.DeptResponse existing = findDept(deptId);
        if (existing == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "部门不存在");
        }
        if (count("SELECT COUNT(*) FROM sys_dept WHERE name = ? AND id <> ?", normalizedName, deptId) > 0) {
            throw new BizException(ErrorCode.CONFLICT, "部门名称已存在");
        }
        try {
            jdbcTemplate.update(UPDATE_DEPT_SQL, normalizedName, deptId);
        } catch (DuplicateKeyException ex) {
            throw new BizException(ErrorCode.CONFLICT, "部门名称已存在");
        }
        return new AdminDtos.DeptResponse(
                existing.id(),
                normalizedName,
                existing.userCount(),
                existing.kbCount(),
                existing.createdAt());
    }

    /**
     * 删除部门；存在关联用户或知识库时直接拒绝，不依赖数据库外键异常作为业务提示。
     *
     * @param deptId 部门主键
     * @throws BizException 部门不存在时抛出 {@link ErrorCode#NOT_FOUND}，仍被引用时抛出 {@link ErrorCode#CONFLICT}
     */
    public void deleteDept(Long deptId) {
        if (count("SELECT COUNT(*) FROM sys_dept WHERE id = ?", deptId) == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "部门不存在");
        }
        // 删除前显式检查两类引用，给管理员可操作的中文原因，而不是把底层外键约束错误直接暴露出去。
        if (count("SELECT COUNT(*) FROM sys_user WHERE dept_id = ?", deptId) > 0) {
            throw new BizException(ErrorCode.CONFLICT, "该部门仍关联用户，无法删除");
        }
        if (count("SELECT COUNT(*) FROM knowledge_base WHERE dept_id = ?", deptId) > 0) {
            throw new BizException(ErrorCode.CONFLICT, "该部门仍关联知识库，无法删除");
        }
        try {
            jdbcTemplate.update(DELETE_DEPT_SQL, deptId);
        } catch (DataIntegrityViolationException ex) {
            // 检查与删除之间出现并发引用新增时，外键保护仍会拦截，这里兜底转换为统一的业务冲突。
            throw new BizException(ErrorCode.CONFLICT, "该部门仍被用户或知识库引用，无法删除");
        }
    }

    /**
     * 查询全部用户及其所属部门名称，不查询也不返回密码字段。
     *
     * @return 按用户主键升序排列的用户列表
     */
    public List<AdminDtos.UserResponse> listUsers() {
        return jdbcTemplate.query(LIST_USERS_SQL, AdminManagementService::mapUser);
    }

    /**
     * 创建后台用户，校验角色、部门和用户名唯一性后使用 BCrypt 编码密码并写入。
     *
     * @param req 创建用户请求
     * @return 新创建的用户公开信息
     * @throws BizException 角色非法时抛出 {@link ErrorCode#BAD_REQUEST}，部门不存在时抛出
     *         {@link ErrorCode#NOT_FOUND}，用户名已存在时抛出 {@link ErrorCode#CONFLICT}
     */
    public AdminDtos.UserResponse createUser(AdminDtos.CreateUserRequest req) {
        String role = normalizeRole(req.role());
        String username = req.username() == null ? "" : req.username().trim();
        if (username.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "用户名不能为空");
        }
        String rawPassword = req.password();
        if (rawPassword == null || rawPassword.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "密码不能为空");
        }
        if (req.deptId() == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "所属部门不能为空");
        }
        if (count("SELECT COUNT(*) FROM sys_dept WHERE id = ?", req.deptId()) == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "部门不存在");
        }
        if (count("SELECT COUNT(*) FROM sys_user WHERE username = ?", username) > 0) {
            throw new BizException(ErrorCode.CONFLICT, "用户名已存在");
        }

        String deptName = findDeptName(req.deptId());
        // 密码只在通过全部业务校验后编码，且只把不可逆摘要写入数据库，绝不保存或记录明文。
        String encodedPassword = passwordEncoder.encode(rawPassword);
        try {
            jdbcTemplate.update(INSERT_USER_SQL, username, encodedPassword, role, req.deptId());
        } catch (DuplicateKeyException ex) {
            throw new BizException(ErrorCode.CONFLICT, "用户名已存在");
        }

        AdminDtos.UserResponse created = findUserByUsername(username);
        if (created != null) {
            return created;
        }
        return new AdminDtos.UserResponse(null, username, role, req.deptId(), deptName, true, null);
    }

    /**
     * 修改用户角色、部门和启用状态，并执行防自锁与保底管理员校验。
     *
     * @param userId 目标用户主键
     * @param req 修改请求
     * @param operator 当前执行操作的管理员
     * @return 更新后的用户公开信息
     * @throws BizException 目标用户或部门不存在时抛出 {@link ErrorCode#NOT_FOUND}，参数非法或管理员自锁时抛出
     *         {@link ErrorCode#BAD_REQUEST}，会导致系统没有启用管理员时抛出 {@link ErrorCode#CONFLICT}
     */
    @Transactional
    public AdminDtos.UserResponse updateUser(Long userId, AdminDtos.UpdateUserRequest req, AuthUser operator) {
        AdminDtos.UserResponse existing = findUserById(userId);
        if (existing == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "用户不存在");
        }
        String role = normalizeRole(req.role());
        if (req.deptId() == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "所属部门不能为空");
        }
        if (req.enabled() == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "启用状态不能为空");
        }
        if (count("SELECT COUNT(*) FROM sys_dept WHERE id = ?", req.deptId()) == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "部门不存在");
        }

        boolean enabled = req.enabled();
        boolean isSelf = operator != null && Objects.equals(operator.userId(), userId);
        if (isSelf && !enabled) {
            // 禁止管理员禁用自己，避免当前会话立即失去管理能力并把系统推到无人可管理的状态。
            throw new BizException(ErrorCode.BAD_REQUEST, "不能禁用当前登录的管理员账号");
        }
        if (isSelf && !"ADMIN".equals(role)) {
            // 禁止管理员把自己降级，避免一次误操作丢失后台管理入口。
            throw new BizException(ErrorCode.BAD_REQUEST, "不能将当前登录的管理员账号降级为非管理员角色");
        }

        boolean wasActiveAdmin = "ADMIN".equals(existing.role()) && existing.enabled();
        boolean willBeActiveAdmin = "ADMIN".equals(role) && enabled;
        if (wasActiveAdmin && !willBeActiveAdmin) {
            long activeAdminCount = count("SELECT COUNT(*) FROM sys_user WHERE role = 'ADMIN' AND enabled = TRUE");
            // 仅当本次操作真的把一名启用管理员移出管理员集合时才计数，保证系统始终至少保留一名可登录管理员。
            if (activeAdminCount <= 1) {
                throw new BizException(ErrorCode.CONFLICT, "系统至少需要保留一个启用的管理员账号");
            }
        }

        String deptName = findDeptName(req.deptId());
        try {
            jdbcTemplate.update(UPDATE_USER_SQL, role, req.deptId(), enabled, userId);
        } catch (DuplicateKeyException ex) {
            throw new BizException(ErrorCode.CONFLICT, "用户信息更新冲突");
        }
        // 角色、部门或启用状态任一变化都会递增 token_version 并清除缓存，让该用户旧 JWT 即时失效。
        evictTokenVersionCacheAfterCommit(userId);
        return new AdminDtos.UserResponse(
                userId,
                existing.username(),
                role,
                req.deptId(),
                deptName != null ? deptName : existing.deptName(),
                enabled,
                existing.createdAt());
    }

    /**
     * 重置指定用户密码，校验用户存在后使用 BCrypt 编码保存。
     *
     * @param userId 用户主键
     * @param newPassword 新密码明文
     * @throws BizException 用户不存在时抛出 {@link ErrorCode#NOT_FOUND}，新密码为空时抛出 {@link ErrorCode#BAD_REQUEST}
     */
    @Transactional
    public void resetPassword(Long userId, String newPassword) {
        if (count("SELECT COUNT(*) FROM sys_user WHERE id = ?", userId) == 0) {
            throw new BizException(ErrorCode.NOT_FOUND, "用户不存在");
        }
        if (newPassword == null || newPassword.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "新密码不能为空");
        }
        String encodedPassword = passwordEncoder.encode(newPassword);
        jdbcTemplate.update(UPDATE_PASSWORD_SQL, encodedPassword, userId);
        // 密码重置后立即递增令牌版本并清理缓存，使旧密码签发的会话不能继续访问。
        evictTokenVersionCacheAfterCommit(userId);
    }

    /**
     * 规范化部门名称并校验非空。
     *
     * @param name 原始部门名称
     * @return 去除首尾空白后的部门名称
     * @throws BizException 名称为空时抛出 {@link ErrorCode#BAD_REQUEST}
     */
    private static String normalizeDeptName(String name) {
        String normalized = name == null ? "" : name.trim();
        if (normalized.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "部门名称不能为空");
        }
        return normalized;
    }

    /**
     * 规范化并校验角色是否属于允许集合。
     *
     * @param role 原始角色值
     * @return 去除首尾空白后的合法角色
     * @throws BizException 角色非法时抛出 {@link ErrorCode#BAD_REQUEST}
     */
    private static String normalizeRole(String role) {
        String normalized = role == null ? "" : role.trim();
        if (!VALID_ROLES.contains(normalized)) {
            throw new BizException(ErrorCode.BAD_REQUEST, "角色必须为 ADMIN、EDITOR 或 USER");
        }
        return normalized;
    }

    /**
     * 执行 COUNT 查询并将空结果归一化为 0。
     *
     * @param sql 统计 SQL
     * @param args SQL 参数
     * @return 统计数量
     */
    private long count(String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0L : value;
    }

    /**
     * 在数据库事务提交后清除用户令牌版本缓存，避免事务回滚或提交前并发请求回填旧版本。
     *
     * @param userId 用户主键
     */
    private void evictTokenVersionCacheAfterCommit(Long userId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    tokenVersionService.evictCache(userId);
                }
            });
        } else {
            // 未经 Spring 事务代理直接调用时 SQL 已自动提交，可立即清除缓存，兼容单元测试与内部调用。
            tokenVersionService.evictCache(userId);
        }
    }

    /**
     * 查询单个部门及其关联统计。
     *
     * @param deptId 部门主键
     * @return 部门信息，不存在时返回 {@code null}
     */
    private AdminDtos.DeptResponse findDept(Long deptId) {
        return jdbcTemplate.query(FIND_DEPT_SQL, AdminManagementService::mapDept, deptId)
                .stream()
                .findFirst()
                .orElse(null);
    }

    /**
     * 按主键查询部门名称，供创建或修改用户时补全响应。
     *
     * @param deptId 部门主键
     * @return 部门名称，不存在时返回 {@code null}
     */
    private String findDeptName(Long deptId) {
        List<String> names = jdbcTemplate.queryForList(
                "SELECT name FROM sys_dept WHERE id = ?", String.class, deptId);
        return names == null || names.isEmpty() ? null : names.getFirst();
    }

    /**
     * 按主键查询单个用户及其部门名称。
     *
     * @param userId 用户主键
     * @return 用户公开信息，不存在时返回 {@code null}
     */
    private AdminDtos.UserResponse findUserById(Long userId) {
        return jdbcTemplate.query(FIND_USER_BY_ID_SQL, AdminManagementService::mapUser, userId)
                .stream()
                .findFirst()
                .orElse(null);
    }

    /**
     * 按用户名查询单个用户及其部门名称，用于返回新建用户信息。
     *
     * @param username 用户名
     * @return 用户公开信息，不存在时返回 {@code null}
     */
    private AdminDtos.UserResponse findUserByUsername(String username) {
        return jdbcTemplate.query(FIND_USER_BY_USERNAME_SQL, AdminManagementService::mapUser, username)
                .stream()
                .findFirst()
                .orElse(null);
    }

    /**
     * 将部门统计结果行映射为部门响应。
     *
     * @param rs 当前行结果集
     * @param rowNum 当前行号
     * @return 部门响应对象
     * @throws SQLException 读取结果集列失败时抛出
     */
    private static AdminDtos.DeptResponse mapDept(ResultSet rs, int rowNum) throws SQLException {
        return new AdminDtos.DeptResponse(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getLong("user_count"),
                rs.getLong("kb_count"),
                rs.getObject("created_at", OffsetDateTime.class));
    }

    /**
     * 将用户查询结果行映射为不含密码字段的用户响应。
     *
     * @param rs 当前行结果集
     * @param rowNum 当前行号
     * @return 用户响应对象
     * @throws SQLException 读取结果集列失败时抛出
     */
    private static AdminDtos.UserResponse mapUser(ResultSet rs, int rowNum) throws SQLException {
        return new AdminDtos.UserResponse(
                rs.getLong("id"),
                rs.getString("username"),
                rs.getString("role"),
                rs.getObject("dept_id", Long.class),
                rs.getString("dept_name"),
                rs.getBoolean("enabled"),
                rs.getObject("created_at", OffsetDateTime.class));
    }
}
