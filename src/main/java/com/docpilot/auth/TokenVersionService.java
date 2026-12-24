package com.docpilot.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * 令牌版本校验服务，通过 Redis 缓存用户当前 token_version，并在缓存缺失或故障时回源数据库校验即时吊销状态。
 */
@Service
public class TokenVersionService {

    private static final Logger log = LoggerFactory.getLogger(TokenVersionService.class);
    private static final String KEY_PREFIX = "docpilot:auth:tv:";
    private static final String DISABLED_VERSION = "-1";
    // 缓存只做短窗口加速：变更后主动删除 Key，未命中时回源数据库，TTL 兜底清理偶发残留。
    private static final Duration CACHE_TTL = Duration.ofMinutes(5);

    private final StringRedisTemplate stringRedisTemplate;
    private final JdbcTemplate jdbcTemplate;

    /**
     * 创建令牌版本服务。
     *
     * @param stringRedisTemplate 用于缓存用户当前有效令牌版本
     * @param jdbcTemplate 用于在缓存未命中或 Redis 异常时查询 sys_user
     */
    public TokenVersionService(StringRedisTemplate stringRedisTemplate, JdbcTemplate jdbcTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 校验令牌携带的版本号是否仍是用户当前有效版本。
     *
     * @param userId 用户主键
     * @param tokenVersion JWT 中 tv 声明携带的版本号
     * @return 用户存在、处于启用状态且版本号一致时返回 {@code true}，否则返回 {@code false}
     */
    public boolean isTokenValid(Long userId, int tokenVersion) {
        if (userId == null) {
            return false;
        }
        String cacheKey = cacheKey(userId);
        boolean canBackfillCache = true;
        try {
            String cached = stringRedisTemplate.opsForValue().get(cacheKey);
            if (cached != null) {
                try {
                    int cachedVersion = Integer.parseInt(cached.trim());
                    // "-1" 是禁用账号的哨兵值，即使伪造令牌版本也为 -1 也不能通过。
                    return cachedVersion != -1 && cachedVersion == tokenVersion;
                } catch (NumberFormatException ex) {
                    log.warn("令牌版本缓存内容非法，回源数据库校验: userId={}, value={}", userId, cached);
                }
            }
        } catch (Exception ex) {
            // Redis 只是加速层：读取失败时继续查询数据库，不能因缓存抖动把正常用户全部拒绝。
            canBackfillCache = false;
            log.warn("读取令牌版本缓存失败，降级查询数据库校验: userId={}", userId, ex);
        }
        return verifyFromDatabase(userId, tokenVersion, cacheKey, canBackfillCache);
    }

    /**
     * 在管理员变更用户权限、状态或密码后删除版本缓存，让下次请求自动从数据库回源最新 token_version。
     *
     * @param userId 用户主键
     */
    public void evictCache(Long userId) {
        if (userId == null) {
            return;
        }
        String cacheKey = cacheKey(userId);
        try {
            stringRedisTemplate.delete(cacheKey);
        } catch (Exception ex) {
            // 删除缓存失败不能回滚已经提交的数据库变更，保留告警并依赖 5 分钟 TTL 自动恢复。
            log.warn("删除令牌版本缓存失败，等待 TTL 自动过期: userId={}", userId, ex);
        }
    }

    /**
     * 用户变更后的缓存失效入口，语义与 {@link #evictCache(Long)} 一致。
     *
     * @param userId 用户主键
     */
    public void evictOrUpdateAfterChange(Long userId) {
        // 统一选择删除而非覆盖写，避免 DB 提交与 Redis 写入交错产生双写竞态。
        evictCache(userId);
    }

    /**
     * 回源 sys_user 校验版本与启用状态，并按需把结果回填 Redis。
     *
     * @param userId 用户主键
     * @param tokenVersion 令牌携带的版本号
     * @param cacheKey Redis 缓存键
     * @param backfillCache 是否尝试回填缓存；Redis 读异常时跳过以避免无意义重试
     * @return 校验结果，数据库访问异常时安全优先返回 {@code false}
     */
    private boolean verifyFromDatabase(Long userId, int tokenVersion, String cacheKey, boolean backfillCache) {
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT token_version, enabled FROM sys_user WHERE id = ?", userId);
            if (rows == null || rows.isEmpty()) {
                if (backfillCache) {
                    writeCacheQuietly(cacheKey, DISABLED_VERSION);
                }
                return false;
            }

            Map<String, Object> row = rows.getFirst();
            int databaseVersion = ((Number) row.get("token_version")).intValue();
            boolean enabled = Boolean.TRUE.equals(row.get("enabled"));
            String cacheValue = enabled ? Integer.toString(databaseVersion) : DISABLED_VERSION;
            if (backfillCache) {
                writeCacheQuietly(cacheKey, cacheValue);
            }
            return enabled && databaseVersion == tokenVersion;
        } catch (Exception ex) {
            // 数据库也不可用时无法证明令牌仍有效，按安全优先拒绝请求。
            log.warn("查询用户令牌版本失败，按安全优先拒绝令牌: userId={}", userId, ex);
            return false;
        }
    }

    /**
     * 尽力回填 Redis 版本缓存，写入异常仅告警，不影响数据库校验结论。
     *
     * @param cacheKey Redis 缓存键
     * @param value 版本号字符串或禁用哨兵 {@code "-1"}
     */
    private void writeCacheQuietly(String cacheKey, String value) {
        try {
            stringRedisTemplate.opsForValue().set(cacheKey, value, CACHE_TTL);
        } catch (Exception ex) {
            log.warn("回填令牌版本缓存失败，不影响数据库校验结果: cacheKey={}", cacheKey, ex);
        }
    }

    /**
     * 构造用户令牌版本缓存键。
     *
     * @param userId 用户主键
     * @return Redis Key
     */
    private static String cacheKey(Long userId) {
        return KEY_PREFIX + userId;
    }
}
