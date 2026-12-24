package com.docpilot.eval;

import com.docpilot.common.BizException;
import com.docpilot.common.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * 问答审计日志服务，负责静默写入问答调用记录以及按时间倒序分页查询管理端审计列表。
 */
@Service
public class AuditLogService {

    private static final Logger log = LoggerFactory.getLogger(AuditLogService.class);

    private static final String INSERT_AUDIT_LOG_SQL = """
            INSERT INTO chat_audit_log (
                session_id, user_id, kb_ids, question, answer, cited_chunk_ids,
                invalid_citations_removed, refused, cache_hit, top_similarity, latency_ms
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    private static final String SELECT_RECENT_AUDIT_LOGS_SQL = """
            SELECT id, session_id, user_id, kb_ids, question, answer, cited_chunk_ids,
                   invalid_citations_removed, refused, cache_hit, top_similarity, latency_ms, created_at
            FROM chat_audit_log
            ORDER BY created_at DESC, id DESC
            LIMIT ? OFFSET ?
            """;

    private final JdbcTemplate jdbcTemplate;

    /**
     * 创建审计日志服务。
     *
     * @param jdbcTemplate 用于写入和分页查询问答审计日志
     */
    public AuditLogService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 静默写入一条问答审计日志，任何写入异常都会被记录为告警而不会向主流程抛出。
     *
     * @param sessionId 会话标识
     * @param userId 用户主键
     * @param kbIds 本次实际使用的知识库主键数组
     * @param question 用户问题
     * @param answer 回答文本
     * @param citedChunkIds 回答引用的切片主键数组
     * @param invalidCitationsRemoved 被移除的非法引用数量
     * @param refused 是否属于拒答
     * @param cacheHit 是否命中缓存
     * @param topSimilarity 最高向量相似度
     * @param latencyMs 本次问答耗时（毫秒）
     */
    public void recordQuietly(String sessionId, Long userId, Long[] kbIds, String question, String answer,
                              Long[] citedChunkIds, int invalidCitationsRemoved, boolean refused,
                              boolean cacheHit, Float topSimilarity, int latencyMs) {
        try {
            Long[] safeKbIds = kbIds == null ? new Long[0] : kbIds;
            Long[] safeCitedChunkIds = citedChunkIds == null ? new Long[0] : citedChunkIds;
            jdbcTemplate.update(connection -> {
                PreparedStatement statement = connection.prepareStatement(INSERT_AUDIT_LOG_SQL);
                try {
                    // PostgreSQL 数组列不能按普通字符串绑定，显式创建 bigint[] 才能正确映射 BIGINT[] 字段。
                    Array kbIdArray = connection.createArrayOf("bigint", safeKbIds);
                    Array citedChunkIdArray = connection.createArrayOf("bigint", safeCitedChunkIds);
                    statement.setString(1, sessionId);
                    statement.setObject(2, userId, Types.BIGINT);
                    statement.setArray(3, kbIdArray);
                    statement.setString(4, question);
                    statement.setString(5, answer);
                    statement.setArray(6, citedChunkIdArray);
                    statement.setInt(7, invalidCitationsRemoved);
                    statement.setBoolean(8, refused);
                    statement.setBoolean(9, cacheHit);
                    statement.setObject(10, topSimilarity, Types.REAL);
                    statement.setInt(11, latencyMs);
                    return statement;
                } catch (SQLException | RuntimeException ex) {
                    try {
                        statement.close();
                    } catch (SQLException closeEx) {
                        ex.addSuppressed(closeEx);
                    }
                    throw ex;
                }
            });
        } catch (Exception ex) {
            // 审计写入属于旁路增强能力，失败不能破坏已经完成的问答响应；告警只记录会话标识与异常。
            log.warn("写入问答审计日志失败，已忽略以免影响主流程: sessionId={}", sessionId, ex);
        }
    }

    /**
     * 按创建时间和主键倒序分页查询最近的问答审计日志。
     *
     * @param page 页码，从 0 开始
     * @param size 每页数量，范围为 1 到 100
     * @return 当前页的审计日志列表
     * @throws BizException 分页参数非法时抛出
     */
    public List<AuditLogRow> listRecent(int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw new BizException(ErrorCode.BAD_REQUEST, "page 必须大于等于 0，size 必须在 1 到 100 之间");
        }
        long offset = (long) page * size;
        return jdbcTemplate.query(SELECT_RECENT_AUDIT_LOGS_SQL, AuditLogService::mapRow, size, offset);
    }

    /**
     * 将审计日志查询结果行映射为对外记录。
     *
     * @param rs 当前行结果集
     * @param rowNum 当前行号
     * @return 审计日志记录
     * @throws SQLException 读取结果集列失败时抛出
     */
    private static AuditLogRow mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new AuditLogRow(
                rs.getLong("id"),
                rs.getString("session_id"),
                rs.getObject("user_id", Long.class),
                readLongArray(rs, "kb_ids"),
                rs.getString("question"),
                rs.getString("answer"),
                readLongArray(rs, "cited_chunk_ids"),
                rs.getInt("invalid_citations_removed"),
                rs.getBoolean("refused"),
                rs.getBoolean("cache_hit"),
                rs.getObject("top_similarity", Float.class),
                rs.getInt("latency_ms"),
                rs.getObject("created_at", OffsetDateTime.class));
    }

    /**
     * 读取 PostgreSQL bigint[] 列并转换为 {@code Long[]}，读取后释放 JDBC Array 资源。
     *
     * @param rs 当前行结果集
     * @param columnName 数组列名
     * @return 数组内容，数据库值为 NULL 或 JDBC 未返回数组时返回 {@code null}
     * @throws SQLException 读取数组列失败时抛出
     */
    private static Long[] readLongArray(ResultSet rs, String columnName) throws SQLException {
        Array sqlArray = rs.getArray(columnName);
        if (sqlArray == null) {
            return null;
        }
        try {
            Object value = sqlArray.getArray();
            if (value == null) {
                return null;
            }
            if (value instanceof Long[] longValues) {
                return longValues;
            }
            if (value instanceof Object[] values) {
                Long[] result = new Long[values.length];
                for (int i = 0; i < values.length; i++) {
                    result[i] = values[i] == null ? null : ((Number) values[i]).longValue();
                }
                return result;
            }
            return new Long[0];
        } finally {
            try {
                sqlArray.free();
            } catch (SQLException ignored) {
                // 释放 JDBC Array 失败不影响已读取到的审计数据。
            }
        }
    }

    /**
     * 问答审计日志行。
     *
     * @param id 审计日志主键
     * @param sessionId 会话标识
     * @param userId 用户主键
     * @param kbIds 本次使用的知识库主键数组
     * @param question 用户问题
     * @param answer 回答文本
     * @param citedChunkIds 回答引用的切片主键数组
     * @param invalidCitationsRemoved 被移除的非法引用数量
     * @param refused 是否属于拒答
     * @param cacheHit 是否命中缓存
     * @param topSimilarity 最高向量相似度
     * @param latencyMs 问答耗时（毫秒）
     * @param createdAt 审计记录创建时间
     */
    public record AuditLogRow(
            Long id,
            String sessionId,
            Long userId,
            Long[] kbIds,
            String question,
            String answer,
            Long[] citedChunkIds,
            int invalidCitationsRemoved,
            boolean refused,
            boolean cacheHit,
            Float topSimilarity,
            int latencyMs,
            OffsetDateTime createdAt) {
    }
}
