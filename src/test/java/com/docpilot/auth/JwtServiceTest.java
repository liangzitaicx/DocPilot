package com.docpilot.auth;

import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@link JwtService} 的单元测试，覆盖正常签发解析、篡改校验、过期校验和弱密钥校验。
 */
class JwtServiceTest {

    // 恰好 32 个 ASCII 字节，满足 HS256 的最小密钥长度要求。
    private static final String SECRET = "0123456789abcdef0123456789abcdef";

    /**
     * 验证正常签发的令牌可被解析，且身份字段与原始用户完全一致。
     */
    @Test
    void generateAndParseToken() {
        JwtService jwtService = new JwtService(SECRET, 24);
        AuthUser user = new AuthUser(7L, "alice", "EDITOR", 3L);

        String token = jwtService.generateToken(user);

        assertEquals(user, jwtService.parseToken(token));
    }

    /**
     * 验证篡改签名后的令牌无法通过验签，并抛出 JWT 异常。
     */
    @Test
    void tamperedTokenThrowsJwtException() {
        JwtService jwtService = new JwtService(SECRET, 24);
        String token = jwtService.generateToken(new AuthUser(7L, "alice", "EDITOR", 3L));
        String[] parts = token.split("\\.");
        // 改动签名段首字符可确保解码后的签名字节一定变化，避免只修改 Base64URL 填充位导致验签结果不变。
        char replacement = parts[2].charAt(0) == 'A' ? 'B' : 'A';
        String tampered = parts[0] + "." + parts[1] + "." + replacement + parts[2].substring(1);

        assertThrows(JwtException.class, () -> jwtService.parseToken(tampered));
    }

    /**
     * 验证有效期为负值时签发的是已过期令牌，解析时抛出过期异常。
     */
    @Test
    void expiredTokenThrowsExpiredJwtException() {
        JwtService jwtService = new JwtService(SECRET, -1);
        String token = jwtService.generateToken(new AuthUser(7L, "alice", "EDITOR", 3L));

        assertThrows(ExpiredJwtException.class, () -> jwtService.parseToken(token));
    }

    /**
     * 验证签名密钥不足 32 个 UTF-8 字节时在构造阶段立即失败。
     */
    @Test
    void shortSecretThrowsIllegalArgumentException() {
        assertThrows(IllegalArgumentException.class, () -> new JwtService("short-secret", 24));
    }
}
