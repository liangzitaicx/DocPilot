package com.docpilot.auth;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link AdminBootstrapInitializer} 单元测试。
 */
class AdminBootstrapInitializerTest {

    @Test
    void skipsWhenAdminAlreadyExists() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        when(jdbc.queryForObject("SELECT COUNT(*) FROM sys_user WHERE role = 'ADMIN'", Long.class))
                .thenReturn(1L);

        new AdminBootstrapInitializer(jdbc, encoder, "admin", "StrongPass!123", "研发部").run(null);

        verify(encoder, never()).encode(anyString());
        verify(jdbc, never()).update(anyString(), any(), any(), any());
    }

    @Test
    void skipsWhenPasswordIsBlank() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        when(jdbc.queryForObject("SELECT COUNT(*) FROM sys_user WHERE role = 'ADMIN'", Long.class))
                .thenReturn(0L);

        new AdminBootstrapInitializer(jdbc, encoder, "admin", "   ", "研发部").run(null);

        verify(encoder, never()).encode(anyString());
        verify(jdbc, never()).update(anyString(), any(), any(), any());
    }

    @Test
    void createsAdminWhenMissingAndPasswordProvided() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        when(jdbc.queryForObject("SELECT COUNT(*) FROM sys_user WHERE role = 'ADMIN'", Long.class))
                .thenReturn(0L);
        when(jdbc.queryForObject("SELECT COUNT(*) FROM sys_user WHERE username = ?", Long.class, "boss"))
                .thenReturn(0L);
        when(jdbc.queryForList("SELECT id FROM sys_dept WHERE name = ? LIMIT 1", Long.class, "研发部"))
                .thenReturn(List.of(1L));
        when(encoder.encode("StrongPass!123")).thenReturn("$2a$encoded");

        new AdminBootstrapInitializer(jdbc, encoder, "boss", "StrongPass!123", "研发部").run(null);

        verify(jdbc).update(
                eq("INSERT INTO sys_user (username, password, role, dept_id) VALUES (?, ?, 'ADMIN', ?)"),
                eq("boss"),
                eq("$2a$encoded"),
                eq(1L));
    }

    @Test
    void skipsWhenUsernameAlreadyExists() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        when(jdbc.queryForObject("SELECT COUNT(*) FROM sys_user WHERE role = 'ADMIN'", Long.class))
                .thenReturn(0L);
        when(jdbc.queryForObject("SELECT COUNT(*) FROM sys_user WHERE username = ?", Long.class, "admin"))
                .thenReturn(1L);

        new AdminBootstrapInitializer(jdbc, encoder, "admin", "StrongPass!123", "研发部").run(null);

        verify(encoder, never()).encode(anyString());
        verify(jdbc, never()).update(anyString(), any(), any(), any());
    }
}
