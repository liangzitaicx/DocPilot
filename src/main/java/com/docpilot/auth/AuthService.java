package com.docpilot.auth;

import com.docpilot.common.BizException;
import com.docpilot.common.ErrorCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 认证服务，负责校验用户名密码并在认证成功后签发 JWT。
 */
@Service
public class AuthService {

    private static final String INVALID_CREDENTIALS_MESSAGE = "用户名或密码错误";

    private final JdbcTemplate jdbcTemplate;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final String dummyPasswordHash;

    /**
     * 创建认证服务。
     *
     * @param jdbcTemplate 用于按用户名查询用户凭据和身份信息
     * @param passwordEncoder 用于校验 BCrypt 密码摘要
     * @param jwtService 用于为认证成功的用户签发访问令牌
     */
    public AuthService(JdbcTemplate jdbcTemplate, PasswordEncoder passwordEncoder, JwtService jwtService) {
        this.jdbcTemplate = jdbcTemplate;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        // 预先计算一次假哈希，用户不存在时也执行一次 BCrypt 校验，缓解基于耗时的用户名枚举攻击。
        this.dummyPasswordHash = passwordEncoder.encode("docpilot-dummy-timing-guard");
    }

    /**
     * 校验用户名和密码，认证成功后签发 JWT。
     *
     * <p>用户不存在、密码不匹配或账号被禁用时均返回相同的未认证错误，避免通过响应差异枚举用户名。
     *
     * @param username 登录用户名
     * @param password 原始登录密码
     * @return 访问令牌和认证用户信息
     * @throws BizException 用户不存在、密码不匹配或账号被禁用时抛出
     */
    public LoginResponse login(String username, String password) {
        if (username == null || password == null) {
            throw invalidCredentials();
        }

        List<UserRow> rows = jdbcTemplate.query(
                "SELECT id, username, password, role, dept_id, enabled, token_version "
                        + "FROM sys_user WHERE username = ?",
                (rs, rowNum) -> new UserRow(
                        rs.getLong("id"),
                        rs.getString("username"),
                        rs.getString("password"),
                        rs.getString("role"),
                        rs.getLong("dept_id"),
                        rs.getBoolean("enabled"),
                        rs.getInt("token_version")),
                username);
        UserRow row = rows.stream().findFirst().orElse(null);
        // 用户不存在时对假哈希做一次 BCrypt 比对以对齐耗时，再统一抛出未认证异常，防用户名枚举。
        if (row == null) {
            passwordEncoder.matches(password, dummyPasswordHash);
            throw invalidCredentials();
        }
        // 使用编码器比对原始密码与 BCrypt 摘要；账号禁用复用同一提示，避免探测有效用户名或账号状态。
        if (!passwordEncoder.matches(password, row.password()) || !row.enabled()) {
            throw invalidCredentials();
        }

        AuthUser user = new AuthUser(row.id(), row.username(), row.role(), row.deptId());
        // 签发时写入数据库当前 token_version，后续权限/状态/密码变更可让旧令牌立即失效。
        return new LoginResponse(jwtService.generateToken(user, row.tokenVersion()), user);
    }

    /**
     * 构造统一的登录失败异常，避免攻击者根据错误文案枚举用户名或账号状态。
     *
     * @return 表示未认证的业务异常
     */
    private static BizException invalidCredentials() {
        return new BizException(ErrorCode.UNAUTHORIZED, INVALID_CREDENTIALS_MESSAGE);
    }

    /**
     * 登录成功响应，同时返回 JWT 和令牌中对应的用户信息。
     *
     * @param token 访问令牌
     * @param user 认证用户信息
     */
    public record LoginResponse(String token, AuthUser user) {
    }

    /**
     * 数据库中的用户记录，单独保存密码摘要以免把敏感字段放进对外的 {@link AuthUser}。
     *
     * @param id 用户主键
     * @param username 登录用户名
     * @param password 数据库保存的 BCrypt 密码摘要
     * @param role 用户角色
     * @param deptId 所属部门主键
     * @param enabled 账号是否启用
     * @param tokenVersion 当前令牌版本号，用于签发可即时吊销的 JWT
     */
    private record UserRow(
            Long id,
            String username,
            String password,
            String role,
            Long deptId,
            boolean enabled,
            int tokenVersion) {
    }
}
