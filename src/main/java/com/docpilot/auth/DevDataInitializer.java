package com.docpilot.auth;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 非生产环境的测试账号初始化器，在应用启动时幂等补齐四个开发测试账号。
 */
@Component
// 仅用于本地开发和测试环境，通过排除 prod 防止默认测试账号被带入生产部署。
@Profile("!prod")
public class DevDataInitializer implements ApplicationRunner {

    private static final List<SeedUser> SEED_USERS = List.of(
            new SeedUser("admin", "admin123", "ADMIN", "研发部"),
            new SeedUser("editor_a", "123456", "EDITOR", "研发部"),
            new SeedUser("user_a", "123456", "USER", "研发部"),
            new SeedUser("user_b", "123456", "USER", "产品部")
    );

    private final JdbcTemplate jdbcTemplate;
    private final PasswordEncoder passwordEncoder;

    /**
     * 创建测试账号初始化器。
     *
     * @param jdbcTemplate 用于查询部门主键及读写测试账号
     * @param passwordEncoder 用于在插入账号时生成 BCrypt 密码摘要
     */
    public DevDataInitializer(JdbcTemplate jdbcTemplate, PasswordEncoder passwordEncoder) {
        this.jdbcTemplate = jdbcTemplate;
        this.passwordEncoder = passwordEncoder;
    }

    /**
     * 逐个检查并插入缺失的测试账号。
     *
     * @param args 应用启动参数，本初始化器不使用
     */
    @Override
    public void run(ApplicationArguments args) {
        for (SeedUser seed : SEED_USERS) {
            // 按用户名判断是否已初始化；存在时直接跳过，避免重启重复插入或重置已有密码。
            Long existing = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM sys_user WHERE username = ?", Long.class, seed.username());
            if (existing != null && existing > 0) {
                continue;
            }

            // 部门主键由数据库生成，按名称查询而不是硬编码 id，避免依赖不同环境的自增值。
            Long deptId = jdbcTemplate.queryForObject(
                    "SELECT id FROM sys_dept WHERE name = ?", Long.class, seed.deptName());
            // 仅在需要插入时实时编码，确保每个账号使用独立随机盐，不保存硬编码 BCrypt 字符串。
            String encodedPassword = passwordEncoder.encode(seed.rawPassword());
            jdbcTemplate.update(
                    "INSERT INTO sys_user (username, password, role, dept_id) VALUES (?, ?, ?, ?)",
                    seed.username(), encodedPassword, seed.role(), deptId);
        }
    }

    /**
     * 一条测试账号种子数据，密码字段保存编码前的原始测试密码。
     *
     * @param username 登录用户名
     * @param rawPassword 原始测试密码
     * @param role 用户角色
     * @param deptName 所属部门名称
     */
    private record SeedUser(String username, String rawPassword, String role, String deptName) {
    }
}
