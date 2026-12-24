package com.docpilot.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 管理员账号引导初始化器，在应用启动时检查数据库中是否已存在管理员账号。
 *
 * <p>当不存在任何 {@code ADMIN} 角色账号时，从环境变量读取初始管理员用户名与密码并创建；
 * 若未配置初始密码，则仅打印告警日志，绝不回退到硬编码弱口令。
 */
@Component
// 早于 DevDataInitializer 执行，确保同时配置环境变量时优先使用显式注入的管理员密码。
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AdminBootstrapInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrapInitializer.class);

    private final JdbcTemplate jdbcTemplate;
    private final PasswordEncoder passwordEncoder;
    private final String adminUsername;
    private final String adminPassword;
    private final String defaultDeptName;

    /**
     * 创建管理员引导初始化器。
     *
     * @param jdbcTemplate 用于查询部门/账号及插入首个管理员
     * @param passwordEncoder 用于生成 BCrypt 随机盐密码摘要
     * @param adminUsername 初始管理员用户名（默认 {@code admin}）
     * @param adminPassword 初始管理员密码，未配置时为空字符串
     * @param defaultDeptName 初始管理员优先绑定的部门名称
     */
    public AdminBootstrapInitializer(
            JdbcTemplate jdbcTemplate,
            PasswordEncoder passwordEncoder,
            @Value("${docpilot.bootstrap.admin-username:admin}") String adminUsername,
            @Value("${docpilot.bootstrap.admin-password:}") String adminPassword,
            @Value("${docpilot.bootstrap.admin-dept-name:研发部}") String defaultDeptName) {
        this.jdbcTemplate = jdbcTemplate;
        this.passwordEncoder = passwordEncoder;
        this.adminUsername = adminUsername == null ? "" : adminUsername.trim();
        this.adminPassword = adminPassword == null ? "" : adminPassword;
        this.defaultDeptName = defaultDeptName == null ? "" : defaultDeptName.trim();
    }

    /**
     * 在数据库尚无管理员时，按环境变量幂等创建首个管理员账号。
     *
     * @param args 应用启动参数，本初始化器不使用
     */
    @Override
    public void run(ApplicationArguments args) {
        Long adminCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_user WHERE role = 'ADMIN'", Long.class);
        if (adminCount != null && adminCount > 0) {
            return;
        }

        if (adminPassword.isBlank()) {
            log.warn("未检测到管理员账号，且未配置 DOCPILOT_INIT_ADMIN_PASSWORD，跳过自动创建（避免写入默认弱口令）");
            return;
        }
        if (adminUsername.isBlank()) {
            log.warn("未检测到管理员账号，且 DOCPILOT_INIT_ADMIN_USERNAME 为空，跳过自动创建");
            return;
        }

        // 防止并发启动或同名非管理员账号导致唯一键冲突，也不覆盖已有账号密码。
        Long existingUser = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_user WHERE username = ?", Long.class, adminUsername);
        if (existingUser != null && existingUser > 0) {
            log.warn("初始化管理员跳过：用户名 {} 已存在，请检查其角色配置", adminUsername);
            return;
        }

        Long deptId = resolveDeptId();
        if (deptId == null) {
            log.warn("初始化管理员跳过：sys_dept 中不存在任何可用部门");
            return;
        }

        // 仅在真正插入时编码密码，并禁止在日志中输出明文口令。
        String encodedPassword = passwordEncoder.encode(adminPassword);
        jdbcTemplate.update(
                "INSERT INTO sys_user (username, password, role, dept_id) VALUES (?, ?, 'ADMIN', ?)",
                adminUsername, encodedPassword, deptId);
        log.info("已根据环境变量自动创建初始管理员账号: {}", adminUsername);
    }

    /**
     * 优先按配置部门名称查找主键，不存在时回退到第一个可用部门。
     *
     * @return 部门主键；若部门表为空则返回 {@code null}
     */
    private Long resolveDeptId() {
        if (!defaultDeptName.isBlank()) {
            List<Long> matched = jdbcTemplate.queryForList(
                    "SELECT id FROM sys_dept WHERE name = ? LIMIT 1", Long.class, defaultDeptName);
            if (!matched.isEmpty()) {
                return matched.getFirst();
            }
        }
        List<Long> fallback = jdbcTemplate.queryForList(
                "SELECT id FROM sys_dept ORDER BY id LIMIT 1", Long.class);
        return fallback.isEmpty() ? null : fallback.getFirst();
    }
}
