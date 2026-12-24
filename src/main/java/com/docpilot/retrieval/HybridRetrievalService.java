package com.docpilot.retrieval;

import com.docpilot.auth.AuthUser;
import com.docpilot.ingest.EmbeddingClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 混合检索服务，在 SQL 层前置权限过滤后融合 pgvector 语义召回与 PostgreSQL 全文关键词召回。
 */
@Service
public class HybridRetrievalService {

    // 提取英文/数字/下划线技术词（避免中文与英文粘连导致 simple 分词失败），按 OR 组合避免 plainto_tsquery 的严格 AND 漏召回。
    private static final Pattern KEYWORD_TOKEN_PATTERN = Pattern.compile("[A-Za-z0-9_]{2,}");
    private static final int MAX_KEYWORD_TOKENS = 10;

    // 权限条件前置到 allowed_kbs，后续两路召回只连接该 CTE，未授权切片从候选集入口就被排除，杜绝先召回再过滤的越权风险。
    // FULL OUTER JOIN 保留只被向量或只被关键词一路召回的切片，使用 INNER JOIN 会丢失单路有效证据。
    // RRF 将两路名次分别换算为 1/(rrfK+rn) 后相加：两路都命中且名次靠前得分更高，rrfK 用于平滑头部名次的优势。
    private static final String HYBRID_SEARCH_SQL = """
            WITH allowed_kbs AS (
                SELECT id
                FROM knowledge_base
                WHERE id = ANY(?)
                  AND (? = TRUE
                       OR visibility = 'PUBLIC'
                       OR (visibility = 'DEPT' AND dept_id = ?)
                       OR (visibility = 'PRIVATE' AND owner_id = ?))
            ),
            vector_rank AS (
                SELECT c.id,
                       1 - (c.embedding <=> CAST(? AS vector)) AS vec_sim,
                       ROW_NUMBER() OVER (
                           ORDER BY c.embedding <=> CAST(? AS vector)
                       ) AS rn
                FROM document_chunk c
                JOIN allowed_kbs k ON k.id = c.kb_id
                ORDER BY c.embedding <=> CAST(? AS vector)
                LIMIT ?
            ),
            kw_query AS (
                SELECT to_tsquery('simple', NULLIF(?, '')) AS q
            ),
            keyword_rank AS (
                SELECT c.id,
                       ts_rank_cd(c.tsv, kq.q) AS kw_score,
                       ROW_NUMBER() OVER (
                           ORDER BY ts_rank_cd(c.tsv, kq.q) DESC
                       ) AS rn
                FROM document_chunk c
                JOIN allowed_kbs k ON k.id = c.kb_id
                CROSS JOIN kw_query kq
                WHERE kq.q IS NOT NULL
                  AND c.tsv @@ kq.q
                ORDER BY kw_score DESC
                LIMIT ?
            ),
            fused AS (
                SELECT COALESCE(v.id, kw.id) AS chunk_id,
                       COALESCE(v.vec_sim, 0) AS vec_sim,
                       COALESCE(1.0 / (? + v.rn), 0) + COALESCE(1.0 / (? + kw.rn), 0) AS rrf_score,
                       (kw.id IS NOT NULL) AS keyword_hit
                FROM vector_rank v
                FULL OUTER JOIN keyword_rank kw ON v.id = kw.id
            )
            SELECT c.id AS chunk_id,
                   c.kb_id,
                   c.document_id,
                   d.title AS doc_title,
                   c.section_path,
                   c.content,
                   f.vec_sim,
                   f.rrf_score,
                   f.keyword_hit,
                   c.start_line,
                   c.end_line
            FROM fused f
            JOIN document_chunk c ON c.id = f.chunk_id
            JOIN document d ON d.id = c.document_id
            ORDER BY f.rrf_score DESC
            LIMIT ?
            """;

    private final JdbcTemplate jdbcTemplate;
    private final EmbeddingClient embeddingClient;
    private final int vectorTopK;
    private final int keywordTopK;
    private final int finalTopK;
    private final int rrfK;
    private final double minSimilarityThreshold;

    /**
     * 创建混合检索服务。
     *
     * @param jdbcTemplate 用于执行带权限前置过滤的混合检索 SQL
     * @param embeddingClient 用于将查询文本转换为查询向量
     * @param vectorTopK 向量召回候选数量
     * @param keywordTopK 关键词召回候选数量
     * @param finalTopK 融合后最终返回给大模型的切片数量
     * @param rrfK RRF 融合公式中的平滑常数
     * @param minSimilarityThreshold 无关键词命中时允许进入大模型的最低向量相似度阈值
     */
    public HybridRetrievalService(
            JdbcTemplate jdbcTemplate,
            EmbeddingClient embeddingClient,
            @Value("${docpilot.rag.vector-top-k:20}") int vectorTopK,
            @Value("${docpilot.rag.keyword-top-k:20}") int keywordTopK,
            @Value("${docpilot.rag.final-top-k:5}") int finalTopK,
            @Value("${docpilot.rag.rrf-k:60}") int rrfK,
            @Value("${docpilot.rag.min-similarity-threshold:0.48}") double minSimilarityThreshold) {
        this.jdbcTemplate = jdbcTemplate;
        this.embeddingClient = embeddingClient;
        this.vectorTopK = vectorTopK;
        this.keywordTopK = keywordTopK;
        this.finalTopK = finalTopK;
        this.rrfK = rrfK;
        this.minSimilarityThreshold = minSimilarityThreshold;
    }

    /**
     * 在用户有权访问的知识库范围内执行向量与关键词混合检索，并给出是否应短路拒答的判定。
     *
     * @param query 用户查询文本
     * @param requestedKbIds 本次允许检索的知识库主键列表
     * @param user 当前登录用户，用于 SQL 层可见性过滤
     * @return 融合排序后的切片列表、最高向量相似度和拒答标记
     */
    public RetrievalResult retrieve(String query, List<Long> requestedKbIds, AuthUser user) {
        if (query == null || query.isBlank() || requestedKbIds == null || requestedKbIds.isEmpty()) {
            // 无有效查询文本或未指定知识库时无需消耗 Embedding 调用和数据库资源，直接返回拒答结果。
            return new RetrievalResult(List.of(), 0.0, true);
        }

        float[] queryVector = embeddingClient.embedOne(query);
        String vectorLiteral = toVectorLiteral(queryVector);
        List<RetrievedChunk> chunks = executeHybridSearch(query, vectorLiteral, requestedKbIds, user);

        double topSimilarity = chunks.stream()
                .mapToDouble(RetrievedChunk::vecSimilarity)
                .max()
                .orElse(0.0);
        boolean anyKeywordHit = chunks.stream().anyMatch(RetrievedChunk::keywordHit);
        // 向量弱但存在关键词命中时仍保留给大模型判断；只有两条召回路径都没有可靠信号时才短路拒答，节省模型调用。
        boolean shouldRefuse = chunks.isEmpty()
                || (topSimilarity < minSimilarityThreshold && !anyKeywordHit);
        return new RetrievalResult(chunks, topSimilarity, shouldRefuse);
    }

    /**
     * 绑定 PostgreSQL bigint 数组、查询向量和检索配置并执行混合检索。
     *
     * @param query 查询文本
     * @param vectorLiteral pgvector 格式的查询向量字面量
     * @param requestedKbIds 请求检索的知识库主键列表
     * @param user 当前登录用户
     * @return 融合排序后的切片列表
     */
    private List<RetrievedChunk> executeHybridSearch(String query, String vectorLiteral,
                                                     List<Long> requestedKbIds, AuthUser user) {
        Long[] kbIds = requestedKbIds.toArray(Long[]::new);
        String keywordTsQuery = buildKeywordTsQuery(query);
        return jdbcTemplate.query(connection -> {
            PreparedStatement statement = connection.prepareStatement(HYBRID_SEARCH_SQL);
            try {
                // 显式创建 PostgreSQL bigint[]，避免把 Java 列表错误绑定为普通字符串或无法匹配 ANY(bigint[])。
                Array kbIdArray = connection.createArrayOf("bigint", kbIds);
                statement.setArray(1, kbIdArray);
                statement.setBoolean(2, user.isAdmin());
                statement.setObject(3, user.deptId(), Types.BIGINT);
                statement.setObject(4, user.userId(), Types.BIGINT);
                statement.setString(5, vectorLiteral);
                statement.setString(6, vectorLiteral);
                statement.setString(7, vectorLiteral);
                statement.setInt(8, vectorTopK);
                statement.setString(9, keywordTsQuery);
                statement.setInt(10, keywordTopK);
                statement.setInt(11, rrfK);
                statement.setInt(12, rrfK);
                statement.setInt(13, finalTopK);
                return statement;
            } catch (SQLException | RuntimeException ex) {
                try {
                    statement.close();
                } catch (SQLException closeEx) {
                    ex.addSuppressed(closeEx);
                }
                throw ex;
            }
        }, HybridRetrievalService::mapRow);
    }

    /**
     * 从中英文混排查询中提取英文、数字与下划线技术词并拼成 {@code to_tsquery} 用的 OR 表达式。
     *
     * <p>例如 {@code "当前项目的redis有哪些作用"} 会提取为 {@code "redis"}，避免用户未打空格时
     * PostgreSQL {@code simple} 分词器将整句粘连成一个词而漏召回。纯字符集仅含 {@code [a-z0-9_]}，
     * 从根本上规避 {@code to_tsquery} 语法注入风险。
     *
     * @param rawQuery 原始用户提问
     * @return {@code to_tsquery} 表达式；无有效技术词时返回空字符串
     */
    static String buildKeywordTsQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return "";
        }
        Set<String> tokens = new LinkedHashSet<>();
        Matcher matcher = KEYWORD_TOKEN_PATTERN.matcher(rawQuery);
        while (matcher.find() && tokens.size() < MAX_KEYWORD_TOKENS) {
            tokens.add(matcher.group().toLowerCase(Locale.ROOT));
        }
        return String.join(" | ", tokens);
    }

    /**
     * 将查询向量格式化为 PostgreSQL pgvector 接受的字面量，例如 {@code [0.1,0.2]}。
     *
     * @param vector 查询向量
     * @return pgvector 格式的向量字面量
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

    /**
     * 将检索结果行映射为 {@link RetrievedChunk}。
     *
     * @param rs 当前行结果集
     * @param rowNum 当前行号
     * @return 检索命中的切片对象
     * @throws SQLException 读取结果集列失败时抛出
     */
    private static RetrievedChunk mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new RetrievedChunk(
                rs.getLong("chunk_id"),
                rs.getLong("kb_id"),
                rs.getLong("document_id"),
                rs.getString("doc_title"),
                rs.getString("section_path"),
                rs.getString("content"),
                rs.getDouble("vec_sim"),
                rs.getDouble("rrf_score"),
                rs.getBoolean("keyword_hit"),
                rs.getObject("start_line", Integer.class),
                rs.getObject("end_line", Integer.class));
    }

    /**
     * 混合检索结果。
     *
     * @param chunks 按 RRF 融合分数倒序排列的切片列表
     * @param topSimilarity 返回切片中的最高向量相似度，空结果时为 0
     * @param shouldRefuse 是否应跳过后续大模型调用并直接拒答
     */
    public record RetrievalResult(List<RetrievedChunk> chunks, double topSimilarity, boolean shouldRefuse) {
    }
}
