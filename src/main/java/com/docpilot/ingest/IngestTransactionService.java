package com.docpilot.ingest;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/**
 * 文档摄取状态与切片的事务服务，集中封装原子抢占、切片原子替换、重试计数和失败状态更新。
 */
@Service
public class IngestTransactionService {

    private static final int MAX_ERROR_MESSAGE_LENGTH = 1000;

    private static final String TRY_CLAIM_SQL =
            "UPDATE document SET status = 'PARSING', error_msg = NULL, updated_at = NOW() "
                    + "WHERE id = ? AND status IN ('PENDING', 'FAILED')";

    private static final String MARK_INDEXING_SQL =
            "UPDATE document SET status = 'INDEXING', updated_at = NOW() WHERE id = ?";

    private static final String DELETE_CHUNKS_SQL =
            "DELETE FROM document_chunk WHERE document_id = ?";

    private static final String INSERT_CHUNK_SQL =
            "INSERT INTO document_chunk (kb_id, document_id, chunk_index, section_path, content, token_count, start_line, end_line, embedding) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS vector))";

    private static final String MARK_READY_SQL =
            "UPDATE document SET status = 'READY', chunk_count = ?, error_msg = NULL, updated_at = NOW() WHERE id = ?";

    private static final String INCREMENT_KB_CACHE_VERSION_SQL =
            "UPDATE knowledge_base SET cache_ver = cache_ver + 1, updated_at = NOW() WHERE id = ?";

    private static final String INCREMENT_RETRY_SQL =
            "UPDATE document SET status = 'PENDING', retry_count = retry_count + 1, error_msg = ?, updated_at = NOW() "
                    + "WHERE id = ? RETURNING retry_count";

    private static final String MARK_FAILED_SQL =
            "UPDATE document SET status = 'FAILED', error_msg = ?, updated_at = NOW() WHERE id = ?";

    private final JdbcTemplate jdbcTemplate;

    /**
     * 创建摄取事务服务。
     *
     * @param jdbcTemplate 用于执行文档状态、切片和知识库缓存版本更新
     */
    public IngestTransactionService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 通过单条条件更新原子抢占文档的解析权，只有 PENDING 或 FAILED 状态的文档可以被抢占。
     *
     * @param documentId 文档主键
     * @return 成功抢占时返回 {@code true}，文档已被其他消费者抢占、已就绪或不存在时返回 {@code false}
     */
    public boolean tryClaimForParsing(Long documentId) {
        // 用单条带状态条件的 UPDATE 让数据库原子判定并抢占，避免先查后改造成并发消费者同时写同一文档的切片。
        int updated = jdbcTemplate.update(TRY_CLAIM_SQL, documentId);
        return updated == 1;
    }

    /**
     * 将文档状态更新为正在索引。
     *
     * @param documentId 文档主键
     */
    public void markIndexing(Long documentId) {
        jdbcTemplate.update(MARK_INDEXING_SQL, documentId);
    }

    /**
     * 在单个数据库事务中替换文档切片、标记文档就绪并递增知识库缓存版本。
     *
     * @param documentId 文档主键
     * @param kbId 所属知识库主键
     * @param chunks 新切片列表，与 vectors 按顺序一一对应
     * @param vectors 新切片对应的向量列表
     * @throws IllegalArgumentException 切片数量与向量数量不一致时抛出
     */
    @Transactional
    public void replaceChunksAndMarkReady(Long documentId, Long kbId,
                                          List<TextChunker.ChunkResult> chunks, List<float[]> vectors) {
        if (chunks.size() != vectors.size()) {
            throw new IllegalArgumentException("切片数量与向量数量不一致");
        }

        // 删除旧切片与写入新切片、更新文档状态、递增缓存版本放在同一事务中，任一步失败整体回滚，避免半成品索引。
        jdbcTemplate.update(DELETE_CHUNKS_SQL, documentId);
        if (!chunks.isEmpty()) {
            List<Object[]> batchArgs = new ArrayList<>(chunks.size());
            for (int i = 0; i < chunks.size(); i++) {
                TextChunker.ChunkResult chunk = chunks.get(i);
                // 将浮点数组格式化为 vector 的字面量文本并显式 CAST，避免驱动把数组推断为普通 SQL 数组。
                batchArgs.add(new Object[]{
                        kbId,
                        documentId,
                        chunk.chunkIndex(),
                        chunk.sectionPath(),
                        chunk.content(),
                        chunk.tokenCount(),
                        chunk.startLine(),
                        chunk.endLine(),
                        toVectorLiteral(vectors.get(i))
                });
            }
            jdbcTemplate.batchUpdate(INSERT_CHUNK_SQL, batchArgs);
        }
        jdbcTemplate.update(MARK_READY_SQL, chunks.size(), documentId);
        // 递增 cache_ver 逻辑失效知识库热点缓存，确保新切片生效后不会继续命中旧答案。
        jdbcTemplate.update(INCREMENT_KB_CACHE_VERSION_SQL, kbId);
    }

    /**
     * 将文档重置为待处理、累加重试次数并返回更新后的重试次数。
     *
     * @param documentId 文档主键
     * @param errorMsg 本次临时失败的说明，超过长度上限会被截断
     * @return 数据库返回的更新后重试次数
     */
    public int incrementRetryAndResetPending(Long documentId, String errorMsg) {
        Integer retryCount = jdbcTemplate.queryForObject(
                INCREMENT_RETRY_SQL,
                Integer.class,
                truncateErrorMessage(errorMsg),
                documentId);
        return retryCount == null ? 0 : retryCount;
    }

    /**
     * 将文档标记为失败并记录截断后的错误说明。
     *
     * @param documentId 文档主键
     * @param errorMsg 失败原因，超过长度上限会被截断
     */
    public void markFailed(Long documentId, String errorMsg) {
        jdbcTemplate.update(MARK_FAILED_SQL, truncateErrorMessage(errorMsg), documentId);
    }

    /**
     * 将错误信息截断到合理长度，避免异常堆栈或超长响应撑大错误字段和后续日志。
     *
     * @param errorMsg 原始错误信息
     * @return 最多保留 1000 个字符的错误信息
     */
    private static String truncateErrorMessage(String errorMsg) {
        if (errorMsg == null || errorMsg.length() <= MAX_ERROR_MESSAGE_LENGTH) {
            return errorMsg;
        }
        return errorMsg.substring(0, MAX_ERROR_MESSAGE_LENGTH);
    }

    /**
     * 将浮点向量格式化为 PostgreSQL pgvector 接受的字面量，例如 {@code [0.1,0.2]}。
     *
     * @param vector 浮点向量
     * @return 与数组顺序一致的 vector 字面量文本
     */
    private static String toVectorLiteral(float[] vector) {
        StringBuilder literal = new StringBuilder(vector.length * 8 + 2);
        literal.append('[');
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                literal.append(',');
            }
            literal.append(vector[i]);
        }
        literal.append(']');
        return literal.toString();
    }
}
