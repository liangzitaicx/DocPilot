package com.docpilot.auth;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;

/**
 * JWT 签发与解析服务，使用对称 HMAC 密钥保护令牌完整性并携带认证所需的用户信息。
 */
@Service
public class JwtService {

    private final SecretKey key;
    private final long expireHours;

    /**
     * 创建 JWT 服务，并在启动时校验签名密钥长度。
     *
     * @param secret HMAC 签名密钥
     * @param expireHours 令牌有效期（小时）
     * @throws IllegalArgumentException 密钥为空或 UTF-8 字节长度不足 32 字节时抛出
     */
    public JwtService(@Value("${docpilot.jwt.secret}") String secret,
                      @Value("${docpilot.jwt.expire-hours}") long expireHours) {
        if (secret == null) {
            throw new IllegalArgumentException("docpilot.jwt.secret 不能为空");
        }
        byte[] keyBytes = secret.getBytes(StandardCharsets.UTF_8);
        // HS256 要求至少 256 位密钥；启动时按 UTF-8 字节数快速失败，避免弱密钥上线后才暴露。
        if (keyBytes.length < 32) {
            throw new IllegalArgumentException("docpilot.jwt.secret UTF-8 字节长度至少为 32");
        }
        // 密钥只在构造时解析并构建一次，后续签发和验签复用同一个 SecretKey，避免每次请求重复派生。
        this.key = Keys.hmacShaKeyFor(keyBytes);
        // 不强制有效期为正值：测试可用 0 或负值签发已过期令牌，以覆盖过期拒绝逻辑。
        this.expireHours = expireHours;
    }

    /**
     * 为指定用户签发包含身份声明和过期时间的 JWT。
     *
     * @param user 已认证用户信息
     * @return 紧凑的 URL 安全 JWT 字符串
     */
    public String generateToken(AuthUser user) {
        // 兼容旧调用：未显式指定令牌版本时按数据库默认版本 1 签发。
        return generateToken(user, 1);
    }

    /**
     * 为指定用户签发包含身份声明、令牌版本和过期时间的 JWT。
     *
     * @param user 已认证用户信息
     * @param tokenVersion 当前用户令牌版本号，用于服务端即时吊销
     * @return 紧凑的 URL 安全 JWT 字符串
     */
    public String generateToken(AuthUser user, int tokenVersion) {
        Instant issuedAt = Instant.now();
        Instant expiration = issuedAt.plus(Duration.ofHours(expireHours));
        // jjwt 0.12 使用 subject/claim/issuedAt/expiration 链式 API；tv 声明用于和数据库 token_version 比对。
        return Jwts.builder()
                .subject(user.username())
                .claim("userId", user.userId())
                .claim("role", user.role())
                .claim("deptId", user.deptId())
                .claim("tv", tokenVersion)
                .issuedAt(Date.from(issuedAt))
                .expiration(Date.from(expiration))
                .signWith(key)
                .compact();
    }

    /**
     * 校验 JWT 签名与有效期，并还原令牌中的用户身份信息。
     *
     * @param token 待解析的 JWT 字符串
     * @return 令牌中携带的用户身份信息
     * @throws JwtException 令牌格式非法、签名不匹配或已过期时抛出
     * @throws IllegalArgumentException token 为空或格式非法时抛出
     */
    public AuthUser parseToken(String token) {
        return parseTokenWithVersion(token).user();
    }

    /**
     * 校验 JWT 签名与有效期，并还原用户身份及令牌版本号。
     *
     * @param token 待解析的 JWT 字符串
     * @return 令牌中携带的用户身份和令牌版本号
     * @throws JwtException 令牌格式非法、签名不匹配或已过期时抛出
     * @throws IllegalArgumentException token 为空或格式非法时抛出
     */
    public TokenClaims parseTokenWithVersion(String token) {
        // 0.12 API 通过 verifyWith 指定密钥并用 parseSignedClaims 同时完成签名校验、过期检查和载荷解析。
        Claims claims = Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload();
        AuthUser user = new AuthUser(
                claims.get("userId", Long.class),
                claims.getSubject(),
                claims.get("role", String.class),
                claims.get("deptId", Long.class));
        Object rawVersion = claims.get("tv");
        // 兼容升级前已签发但未携带 tv 声明的旧令牌，统一按数据库初始版本 1 处理。
        int tokenVersion;
        if (rawVersion == null) {
            tokenVersion = 1;
        } else if (rawVersion instanceof Number number) {
            tokenVersion = number.intValue();
        } else {
            tokenVersion = Integer.parseInt(rawVersion.toString().trim());
        }
        return new TokenClaims(user, tokenVersion);
    }

    /**
     * JWT 中解析出的用户身份及令牌版本声明。
     *
     * @param user 已认证用户信息
     * @param tokenVersion 签发令牌时写入的 token_version
     */
    public record TokenClaims(AuthUser user, int tokenVersion) {
    }
}
