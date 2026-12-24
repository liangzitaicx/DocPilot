package com.docpilot.kb;

import com.docpilot.auth.AuthUser;
import com.docpilot.common.BizException;
import com.docpilot.common.ErrorCode;
import com.docpilot.ingest.IngestProducer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;

/**
 * 文档服务，负责权限校验、文件流式存储、并发安全去重上传、分页查询以及事务化删除与物理文件清理。
 */
@Service
public class DocumentService {

    private static final String DOC_COLUMNS =
            "id, kb_id, title, file_type, file_size, content_hash, status, "
                    + "chunk_count, retry_count, error_msg, uploaded_by, created_at, updated_at";

    private static final String INSERT_DOC_SQL =
            "INSERT INTO document (kb_id, title, file_type, file_path, file_size, content_hash, status, uploaded_by) "
                    + "VALUES (?, ?, ?, ?, ?, ?, 'PENDING', ?) "
                    + "ON CONFLICT (kb_id, content_hash) DO NOTHING RETURNING " + DOC_COLUMNS;

    private static final String SELECT_DOC_BY_HASH_SQL =
            "SELECT " + DOC_COLUMNS + " FROM document WHERE kb_id = ? AND content_hash = ?";

    private static final String SELECT_DOCS_BY_KB_SQL =
            "SELECT " + DOC_COLUMNS + " FROM document WHERE kb_id = ? "
                    + "ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?";

    private static final String SELECT_DOC_LOCATION_SQL =
            "SELECT kb_id, file_path FROM document WHERE id = ?";

    private static final String SELECT_DOC_PREVIEW_META_SQL =
            "SELECT id, kb_id, title, file_type, file_path FROM document WHERE id = ?";

    private static final String SELECT_DOC_CHUNKS_SQL =
            "SELECT id, chunk_index, section_path, content, token_count, start_line, end_line "
                    + "FROM document_chunk WHERE document_id = ? ORDER BY chunk_index ASC";

    private static final String DELETE_DOC_SQL =
            "DELETE FROM document WHERE id = ? RETURNING kb_id, file_path";

    private static final String INCREMENT_KB_CACHE_VERSION_SQL =
            "UPDATE knowledge_base SET cache_ver = cache_ver + 1, updated_at = NOW() WHERE id = ?";

    private final JdbcTemplate jdbcTemplate;
    private final KnowledgeBaseService knowledgeBaseService;
    private final FileStorage fileStorage;
    private final IngestProducer ingestProducer;

    /**
     * 创建文档服务。
     *
     * @param jdbcTemplate 用于读写文档元数据
     * @param knowledgeBaseService 用于校验知识库可见性和访问权限
     * @param fileStorage 可插拔文件存储，用于流式保存文件、读取原文和清理副本
     * @param ingestProducer 用于在首次写入事务提交后发送摄取消息
     */
    public DocumentService(JdbcTemplate jdbcTemplate, KnowledgeBaseService knowledgeBaseService,
                           FileStorage fileStorage, IngestProducer ingestProducer) {
        this.jdbcTemplate = jdbcTemplate;
        this.knowledgeBaseService = knowledgeBaseService;
        this.fileStorage = fileStorage;
        this.ingestProducer = ingestProducer;
    }

    /**
     * 上传文档：校验知识库访问权限和角色，保存文件，并按知识库与内容哈希幂等创建文档记录。
     *
     * @param kbId 知识库主键
     * @param file 上传的文件
     * @param user 当前登录用户
     * @return 文档信息和本次是否命中内容去重
     * @throws BizException 无权操作、文件为空、扩展名不支持或去重记录发生并发变更时抛出
     */
    // 数据库写入异常时回滚文档记录；摄取消息由 publishAfterCommit 延迟到事务真正提交后再发送，避免幽灵消息。
    @Transactional
    public DocumentDtos.UploadDocumentResult upload(Long kbId, MultipartFile file, AuthUser user) {
        knowledgeBaseService.requireVisible(kbId, user);
        // 控制器已通过 @PreAuthorize 限制入口，服务层再次校验角色，防止其他调用入口绕过 Web 层授权。
        if (!user.isAdmin() && !"EDITOR".equals(user.role())) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅管理员或编辑可上传文档");
        }
        if (file == null || file.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "上传文件不能为空");
        }

        String originalFilename = file.getOriginalFilename();
        int dotIndex = originalFilename == null ? -1 : originalFilename.lastIndexOf('.');
        String extension = dotIndex >= 0 && dotIndex < originalFilename.length() - 1
                ? originalFilename.substring(dotIndex + 1).toLowerCase(Locale.ROOT)
                : "";
        String fileType = switch (extension) {
            case "md" -> "MD";
            case "txt" -> "TXT";
            case "pdf" -> "PDF";
            default -> throw new BizException(ErrorCode.BAD_REQUEST, "仅支持 md、txt、pdf 文件");
        };

        FileStorage.StoredFile stored;
        try {
            stored = fileStorage.saveAndHash(file.getInputStream(), kbId, extension);
        } catch (IOException ex) {
            // 磁盘读写失败保留原始异常链交由全局兜底处理并记录堆栈，对外不暴露存储路径等实现细节。
            throw new UncheckedIOException("保存上传文件失败", ex);
        }

        List<DocumentDtos.DocumentResponse> inserted;
        try {
            inserted = jdbcTemplate.query(
                    INSERT_DOC_SQL,
                    DocumentService::mapRow,
                    kbId,
                    originalFilename,
                    fileType,
                    stored.relativePath(),
                    stored.sizeBytes(),
                    stored.sha256(),
                    user.userId());
        } catch (RuntimeException ex) {
            // 插入异常会回滚事务，刚保存的文件已无数据库记录对应，先尽力清理孤儿文件再把原异常交给事务回滚。
            fileStorage.deleteQuietly(stored.relativePath());
            throw ex;
        }
        if (!inserted.isEmpty()) {
            DocumentDtos.DocumentResponse created = inserted.getFirst();
            // 只有首次创建文档记录才投递摄取任务；去重命中返回已有文档，重复发消息会导致重复解析和索引。
            ingestProducer.publishAfterCommit(created.id(), created.kbId());
            return new DocumentDtos.UploadDocumentResult(created, false);
        }

        // ON CONFLICT DO NOTHING 返回空行表示已有相同内容哈希；先删除本次落盘副本，避免数据库与磁盘出现重复孤儿文件。
        fileStorage.deleteQuietly(stored.relativePath());
        DocumentDtos.DocumentResponse existing = jdbcTemplate.query(
                        SELECT_DOC_BY_HASH_SQL,
                        DocumentService::mapRow,
                        kbId,
                        stored.sha256())
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.CONFLICT, "文档去重记录已变更，请重试上传"));
        return new DocumentDtos.UploadDocumentResult(existing, true);
    }

    /**
     * 分页查询指定知识库下的文档，按创建时间和主键倒序排列。
     *
     * @param kbId 知识库主键
     * @param page 页码，从 0 开始
     * @param size 每页数量，范围为 1 到 100
     * @param user 当前登录用户
     * @return 当前页文档列表
     * @throws BizException 知识库不可见或分页参数非法时抛出
     */
    public List<DocumentDtos.DocumentResponse> listByKb(Long kbId, int page, int size, AuthUser user) {
        knowledgeBaseService.requireVisible(kbId, user);
        if (page < 0 || size < 1 || size > 100) {
            throw new BizException(ErrorCode.BAD_REQUEST, "page 必须大于等于 0，size 必须在 1 到 100 之间");
        }

        long offset = (long) page * size;
        // 可见性校验通过后把排序和分页条件下推到数据库，避免一次性把知识库下全部文档载入内存。
        return jdbcTemplate.query(SELECT_DOCS_BY_KB_SQL, DocumentService::mapRow, kbId, size, offset);
    }

    /**
     * 事务化删除文档及其切片，递增知识库缓存版本，并在事务提交后清理磁盘物理文件。
     *
     * @param docId 文档主键
     * @param user 当前登录用户
     * @throws BizException 文档不存在时抛出 {@link ErrorCode#NOT_FOUND}，无权操作时抛出 {@link ErrorCode#FORBIDDEN}
     */
    @Transactional
    public void delete(Long docId, AuthUser user) {
        DocumentLocation location = jdbcTemplate.query(
                        SELECT_DOC_LOCATION_SQL,
                        (rs, rowNum) -> new DocumentLocation(rs.getLong("kb_id"), rs.getString("file_path")),
                        docId)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "文档不存在"));

        knowledgeBaseService.requireVisible(location.kbId(), user);
        // 控制器已用 @PreAuthorize 限制角色，服务层再次校验，防止其他调用入口绕过 Web 层权限直接删除文档。
        if (!user.isAdmin() && !"EDITOR".equals(user.role())) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅管理员或编辑可删除文档");
        }

        // DELETE ... RETURNING 把删除与读取元数据合为一条原子语句；并发重复删除只有一个事务能取回行，另一个影响 0 行直接报不存在。
        List<DocumentLocation> deleted = jdbcTemplate.query(
                DELETE_DOC_SQL,
                (rs, rowNum) -> new DocumentLocation(rs.getLong("kb_id"), rs.getString("file_path")),
                docId);
        if (deleted.isEmpty()) {
            throw new BizException(ErrorCode.NOT_FOUND, "文档不存在");
        }
        DocumentLocation removed = deleted.getFirst();
        // document_chunk.document_id 外键已配置 ON DELETE CASCADE，删除文档记录时切片由数据库原子级联清理。

        // 递增 cache_ver 逻辑失效知识库下的热点问答缓存，避免已删除文档的内容继续被旧答案命中。
        jdbcTemplate.update(INCREMENT_KB_CACHE_VERSION_SQL, removed.kbId());

        Runnable deletePhysicalFile = () -> fileStorage.deleteQuietly(removed.filePath());
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            // 物理文件删除不可回滚，必须等数据库事务真正提交后再执行，避免后续回滚时数据库记录还在而文件已被永久删除。
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    deletePhysicalFile.run();
                }
            });
        } else {
            // 无事务同步时前面的 SQL 已自动提交，可直接清理文件，兼容未经过 Spring 事务代理的直接调用。
            deletePhysicalFile.run();
        }
    }

    /**
     * 将数据库查询结果映射为文档响应对象。
     *
     * @param rs 当前行结果集
     * @param rowNum 当前行号
     * @return 文档响应对象
     * @throws SQLException 读取结果集列失败时抛出
     */
    private static DocumentDtos.DocumentResponse mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new DocumentDtos.DocumentResponse(
                rs.getLong("id"),
                rs.getLong("kb_id"),
                rs.getString("title"),
                rs.getString("file_type"),
                rs.getLong("file_size"),
                rs.getString("content_hash"),
                rs.getString("status"),
                rs.getInt("chunk_count"),
                rs.getInt("retry_count"),
                rs.getString("error_msg"),
                rs.getObject("uploaded_by", Long.class),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class));
    }

    /**
     * 读取文档纯文本内容用于前端预览，先校验文档存在与当前用户对所属知识库的可见性。
     *
     * @param docId 文档主键
     * @param user 当前登录用户
     * @return 文档预览响应
     * @throws BizException 文档不存在或无权访问时抛出
     */
    public DocumentDtos.DocumentContentResponse getContent(Long docId, AuthUser user) {
        DocumentPreviewMeta meta = jdbcTemplate.query(
                        SELECT_DOC_PREVIEW_META_SQL,
                        (rs, rowNum) -> new DocumentPreviewMeta(
                                rs.getLong("id"),
                                rs.getLong("kb_id"),
                                rs.getString("title"),
                                rs.getString("file_type"),
                                rs.getString("file_path")),
                        docId)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "文档不存在"));

        // 读取磁盘文件前必须先校验知识库可见性，防止跨部门用户枚举 docId 越权读原文。
        knowledgeBaseService.requireVisible(meta.kbId(), user);

        if (!"MD".equalsIgnoreCase(meta.fileType()) && !"TXT".equalsIgnoreCase(meta.fileType())) {
            return new DocumentDtos.DocumentContentResponse(
                    meta.id(), meta.title(), meta.fileType(), false,
                    "PDF 格式暂不支持直接渲染排版原文，请切换到「切片列表」查看解析后的文本片段。");
        }

        try {
            String content = fileStorage.readUtf8(meta.filePath());
            return new DocumentDtos.DocumentContentResponse(
                    meta.id(), meta.title(), meta.fileType(), true, content);
        } catch (IOException ex) {
            throw new UncheckedIOException("读取文档原文失败", ex);
        }
    }

    /**
     * 查询文档切分后的全部切片预览（不含向量数组），用于核验分块效果与重叠窗口。
     *
     * @param docId 文档主键
     * @param user 当前登录用户
     * @return 按 {@code chunk_index} 升序排列的切片列表
     * @throws BizException 文档不存在或无权访问时抛出
     */
    public List<DocumentDtos.DocumentChunkResponse> listChunks(Long docId, AuthUser user) {
        DocumentLocation location = jdbcTemplate.query(
                        SELECT_DOC_LOCATION_SQL,
                        (rs, rowNum) -> new DocumentLocation(rs.getLong("kb_id"), rs.getString("file_path")),
                        docId)
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "文档不存在"));

        // 严格先校验知识库可见性再查切片，避免跨部门越权读取切片内容。
        knowledgeBaseService.requireVisible(location.kbId(), user);

        // 显式排除 embedding 向量列，避免把 1024 维浮点数传回前端浪费带宽。
        return jdbcTemplate.query(
                SELECT_DOC_CHUNKS_SQL,
                (rs, rowNum) -> new DocumentDtos.DocumentChunkResponse(
                        rs.getLong("id"),
                        rs.getInt("chunk_index"),
                        rs.getString("section_path"),
                        rs.getString("content"),
                        rs.getInt("token_count"),
                        rs.getObject("start_line", Integer.class),
                        rs.getObject("end_line", Integer.class)),
                docId);
    }

    /**
     * 文档所属知识库与物理文件的存储位置。
     *
     * @param kbId 所属知识库主键
     * @param filePath 相对于存储根目录的物理文件路径
     */
    private record DocumentLocation(Long kbId, String filePath) {
    }

    /**
     * 文档预览所需的元数据快照。
     *
     * @param id 文档主键
     * @param kbId 所属知识库主键
     * @param title 文档标题
     * @param fileType 文件类型
     * @param filePath 相对于存储根目录的物理文件路径
     */
    private record DocumentPreviewMeta(Long id, Long kbId, String title, String fileType, String filePath) {
    }
}
