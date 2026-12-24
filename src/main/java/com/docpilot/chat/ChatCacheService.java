package com.docpilot.chat;

import com.docpilot.common.HashUtils;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * 问答缓存服务，基于知识库 cache_ver 与归一化问题哈希构造版本化缓存键，并对低置信答案和 Redis 故障做保护。
 */
@Service
public class ChatCacheService {

    private static final Logger log = LoggerFactory.getLogger(ChatCacheService.class);
    private static final String CACHE_KEY_PREFIX = "docpilot:qa:";

    private final StringRedisTemplate stringRedisTemplate;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final double cacheMinSimilarity;
    private final long cacheTtlMinutes;

    /**
     * 创建问答缓存服务。
     *
     * @param stringRedisTemplate 用于读写字符串形式的缓存内容
     * @param jdbcTemplate 用于查询知识库当前缓存版本号
     * @param objectMapper 用于缓存对象的 JSON 序列化与反序列化
     * @param cacheMinSimilarity 允许写入缓存的最低向量相似度
     * @param cacheTtlMinutes 缓存过期时间（分钟）
     */
    public ChatCacheService(
            StringRedisTemplate stringRedisTemplate,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            @Value("${docpilot.rag.cache-min-similarity:0.65}") double cacheMinSimilarity,
            @Value("${docpilot.rag.cache-ttl-minutes:60}") long cacheTtlMinutes) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.cacheMinSimilarity = cacheMinSimilarity;
        this.cacheTtlMinutes = cacheTtlMinutes;
    }

    /**
     * 根据允许访问的知识库版本与归一化问题哈希构造缓存键。
     *
     * @param question 原始用户问题
     * @param allowedKbIds 本次请求涉及的知识库主键列表
     * @return 版本化缓存键；知识库列表为空或无匹配知识库时返回 {@code null}
     */
    public String buildCacheKey(String question, List<Long> allowedKbIds) {
        if (allowedKbIds == null || allowedKbIds.isEmpty()) {
            return null;
        }
        List<Long> sortedKbIds = allowedKbIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .sorted()
                .toList();
        if (sortedKbIds.isEmpty()) {
            return null;
        }

        String placeholders = String.join(",", Collections.nCopies(sortedKbIds.size(), "?"));
        List<String> kbVersions = jdbcTemplate.query(
                "SELECT id, cache_ver FROM knowledge_base WHERE id IN (" + placeholders + ") ORDER BY id",
                (rs, rowNum) -> rs.getLong("id") + ":v" + rs.getInt("cache_ver"),
                sortedKbIds.toArray());
        if (kbVersions == null || kbVersions.isEmpty()) {
            return null;
        }

        // cache_ver 编入 Key 实现版本化逻辑失效：文档重索引递增版本后自然切换到新 Key，无需用 KEYS * 扫描删除旧缓存。
        String kbVersionPart = String.join(",", kbVersions);
        String normalizedQuestion = question == null
                ? ""
                : question.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        // 对归一化问题做 SHA-256 而非直接使用原文，既避免 Key 过长或含换行等特殊字符，也让仅空白/大小写不同的问题共享缓存。
        String questionHash = HashUtils.sha256Hex(
                new ByteArrayInputStream(normalizedQuestion.getBytes(StandardCharsets.UTF_8)));
        return CACHE_KEY_PREFIX + kbVersionPart + ":" + questionHash;
    }

    /**
     * 读取并反序列化缓存答案，缓存不存在、数据损坏或 Redis 访问异常时统一降级为未命中。
     *
     * @param cacheKey 缓存键
     * @return 缓存答案；键为空、未命中或读取失败时返回空 Optional
     */
    public Optional<CachedAnswer> get(String cacheKey) {
        if (cacheKey == null) {
            return Optional.empty();
        }
        try {
            String payload = stringRedisTemplate.opsForValue().get(cacheKey);
            if (payload == null || payload.isBlank()) {
                return Optional.empty();
            }
            return Optional.ofNullable(objectMapper.readValue(payload, CachedAnswer.class));
        } catch (DataAccessException | JsonProcessingException ex) {
            // Redis 故障或脏缓存不能拖垮主问答链路，记录告警后按未命中处理。
            log.warn("读取问答缓存失败，降级为未命中: cacheKey={}", cacheKey, ex);
            return Optional.empty();
        }
    }

    /**
     * 仅在答案满足全部高置信条件时写入带过期时间的缓存。
     *
     * @param cacheKey 缓存键
     * @param answer 完整回答文本
     * @param citations 引用卡片列表
     * @param topSimilarity 本次检索的最高向量相似度
     * @param refused 是否属于拒答或短路拒答
     * @param invalidCitationsRemoved 被白名单校验移除的非法引用数量
     * @param unverifiedTokens 未在引用原文中核实的关键标识列表
     * @return 成功写入缓存时返回 {@code true}，不满足条件或写入失败时返回 {@code false}
     */
    public boolean putIfEligible(String cacheKey, String answer, List<ChatDtos.CitationCard> citations,
                                 double topSimilarity, boolean refused, int invalidCitationsRemoved,
                                 List<String> unverifiedTokens) {
        if (cacheKey == null
                || refused
                || invalidCitationsRemoved != 0
                || unverifiedTokens == null
                || !unverifiedTokens.isEmpty()
                || !(topSimilarity >= cacheMinSimilarity)
                || answer == null
                || answer.isBlank()) {
            // 任一低置信信号都可能把一次可疑回答放大为长期错误，因此宁可不缓存也不放宽准入条件。
            return false;
        }

        try {
            CachedAnswer cachedAnswer = new CachedAnswer(
                    answer,
                    citations == null ? List.of() : citations,
                    topSimilarity);
            String payload = objectMapper.writeValueAsString(cachedAnswer);
            stringRedisTemplate.opsForValue().set(cacheKey, payload, Duration.ofMinutes(cacheTtlMinutes));
            return true;
        } catch (DataAccessException | JsonProcessingException ex) {
            // 缓存写入只是增强能力，Redis 或序列化异常只记录告警并返回失败，不影响正常回答返回。
            log.warn("写入问答缓存失败: cacheKey={}", cacheKey, ex);
            return false;
        }
    }

    /**
     * 缓存在 Redis 中的高置信问答结果。
     *
     * @param answer 回答文本
     * @param citations 引用卡片列表
     * @param topSimilarity 生成该回答时的最高检索相似度
     */
    public record CachedAnswer(String answer, List<ChatDtos.CitationCard> citations, double topSimilarity) {
    }
}
