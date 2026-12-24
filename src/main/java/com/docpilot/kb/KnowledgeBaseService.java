package com.docpilot.kb;

import com.docpilot.auth.AuthUser;
import com.docpilot.common.BizException;
import com.docpilot.common.ErrorCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * 知识库服务，负责创建、可见性过滤查询、访问校验和删除，并在 SQL 层落实权限边界。
 */
@Service
public class KnowledgeBaseService {

    private static final String KB_COLUMNS =
            "id, name, description, visibility, dept_id, owner_id, cache_ver, created_at, updated_at";

    private static final String INSERT_KB_SQL =
            "INSERT INTO knowledge_base (name, description, visibility, dept_id, owner_id) "
                    + "VALUES (?, ?, ?, ?, ?) RETURNING " + KB_COLUMNS;

    private static final String SELECT_VISIBLE_KB_SQL =
            "SELECT " + KB_COLUMNS + " FROM knowledge_base "
                    + "WHERE ? = TRUE OR visibility = 'PUBLIC' "
                    + "OR (visibility = 'DEPT' AND dept_id = ?) "
                    + "OR (visibility = 'PRIVATE' AND owner_id = ?) "
                    + "ORDER BY created_at DESC, id DESC";

    private static final String SELECT_KB_BY_ID_SQL =
            "SELECT " + KB_COLUMNS + " FROM knowledge_base WHERE id = ?";

    private static final String DELETE_KB_SQL = "DELETE FROM knowledge_base WHERE id = ?";

    private final JdbcTemplate jdbcTemplate;
    private final FileStorage fileStorage;

    /**
     * 创建知识库服务。
     *
     * @param jdbcTemplate 用于执行知识库的查询、插入和删除操作
     * @param fileStorage 可插拔文件存储，用于在删除知识库提交后清理对应目录或对象前缀
     */
    public KnowledgeBaseService(JdbcTemplate jdbcTemplate, FileStorage fileStorage) {
        this.jdbcTemplate = jdbcTemplate;
        this.fileStorage = fileStorage;
    }

    /**
     * 创建知识库并根据可见范围确定部门归属和创建人。
     *
     * @param req 创建知识库请求
     * @param user 当前登录用户
     * @return 新创建的知识库信息
     * @throws BizException 当前用户角色无创建权限时抛出
     */
    public KnowledgeBaseDtos.KbResponse create(KnowledgeBaseDtos.CreateKbRequest req, AuthUser user) {
        // 控制器已用 @PreAuthorize 限制入口，服务层再次校验，防止其他调用入口绕过 Web 权限直接建库。
        if (!user.isAdmin() && !"EDITOR".equals(user.role())) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅管理员或编辑可创建知识库");
        }

        Long deptId = switch (req.visibility()) {
            // 非管理员即使传入其他部门也强制使用本人部门，防止编辑跨部门建库越权；管理员未指定时回退到本人部门。
            case DEPT -> user.isAdmin()
                    ? (req.deptId() != null ? req.deptId() : user.deptId())
                    : user.deptId();
            // 私有库只按 owner_id 控制可见性，保留创建人部门作为归属记录，不参与访问判断。
            case PRIVATE -> user.deptId();
            // 公开库对所有用户可见，不绑定部门，避免后续按部门过滤时产生歧义。
            case PUBLIC -> null;
        };

        // INSERT ... RETURNING 在数据库一次往返中完成写入并带回数据库生成的默认值和审计时间。
        return jdbcTemplate.queryForObject(
                INSERT_KB_SQL,
                KnowledgeBaseService::mapRow,
                req.name(),
                req.description(),
                req.visibility().name(),
                deptId,
                user.userId());
    }

    /**
     * 查询当前用户可见的全部知识库，权限条件直接作为 SQL 过滤条件执行。
     *
     * @param user 当前登录用户
     * @return 按创建时间倒序排列的可见知识库列表
     */
    public List<KnowledgeBaseDtos.KbResponse> listVisible(AuthUser user) {
        // 在数据库端前置过滤可见范围，避免将无权访问的数据加载到 JVM 后再剔除而造成泄漏风险和额外开销。
        return jdbcTemplate.query(
                SELECT_VISIBLE_KB_SQL,
                KnowledgeBaseService::mapRow,
                user.isAdmin(),
                user.deptId(),
                user.userId());
    }

    /**
     * 校验指定知识库存在且对当前用户可见，供后续文档上传和查询复用。
     *
     * @param kbId 知识库主键
     * @param user 当前登录用户
     * @return 校验通过的知识库信息
     * @throws BizException 知识库不存在时抛出 {@link ErrorCode#NOT_FOUND}，无权访问时抛出 {@link ErrorCode#FORBIDDEN}
     */
    public KnowledgeBaseDtos.KbResponse requireVisible(Long kbId, AuthUser user) {
        KnowledgeBaseDtos.KbResponse kb = findById(kbId);
        // 先区分“不存在”和“存在但无权访问”，以便准确返回 404 或 403，同时不向无权用户暴露资源详情。
        if (kb == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "知识库不存在");
        }
        if (!canAccess(kb, user)) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权访问该知识库");
        }
        return kb;
    }

    /**
     * 删除指定知识库，仅管理员或知识库所有者可执行。
     *
     * @param kbId 知识库主键
     * @param user 当前登录用户
     * @throws BizException 知识库不存在时抛出 {@link ErrorCode#NOT_FOUND}，无权删除时抛出 {@link ErrorCode#FORBIDDEN}
     */
    @Transactional
    public void delete(Long kbId, AuthUser user) {
        KnowledgeBaseDtos.KbResponse kb = findById(kbId);
        if (kb == null) {
            throw new BizException(ErrorCode.NOT_FOUND, "知识库不存在");
        }

        // 删除权限独立于可见性：只有管理员或所有者可删除，避免公开或部门知识库被其他已登录用户删除。
        boolean isOwner = user.userId() != null && user.userId().equals(kb.ownerId());
        if (!user.isAdmin() && !isOwner) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权删除该知识库");
        }

        // document 和 document_chunk 的外键已配置 ON DELETE CASCADE，只删主表即可由数据库原子级联清理。
        jdbcTemplate.update(DELETE_KB_SQL, kbId);

        // 物理目录删除不可回滚，必须等数据库事务真正提交后再清理。
        Runnable cleanupDir = () -> fileStorage.deleteKbDirectoryQuietly(kbId);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    cleanupDir.run();
                }
            });
        } else {
            cleanupDir.run();
        }
    }

    /**
     * 按主键查询知识库记录，不附加可见性条件，由调用方决定后续处理。
     *
     * @param kbId 知识库主键
     * @return 知识库信息，不存在时返回 {@code null}
     */
    private KnowledgeBaseDtos.KbResponse findById(Long kbId) {
        return jdbcTemplate.query(SELECT_KB_BY_ID_SQL, KnowledgeBaseService::mapRow, kbId)
                .stream()
                .findFirst()
                .orElse(null);
    }

    /**
     * 按与列表查询一致的可见性规则判断单个知识库是否可被当前用户访问。
     *
     * @param kb 已查询到的知识库信息
     * @param user 当前登录用户
     * @return 当前用户可见时返回 {@code true}，否则返回 {@code false}
     */
    private static boolean canAccess(KnowledgeBaseDtos.KbResponse kb, AuthUser user) {
        if (user.isAdmin()) {
            return true;
        }
        return switch (kb.visibility()) {
            case "PUBLIC" -> true;
            // 与 SQL 的等值比较保持同样的 NULL 语义：用户没有部门时不能匹配任何部门知识库。
            case "DEPT" -> user.deptId() != null && user.deptId().equals(kb.deptId());
            case "PRIVATE" -> user.userId() != null && user.userId().equals(kb.ownerId());
            default -> false;
        };
    }

    /**
     * 将数据库查询结果映射为知识库响应对象。
     *
     * @param rs 当前行结果集
     * @param rowNum 当前行号
     * @return 知识库响应对象
     * @throws SQLException 读取结果集列失败时抛出
     */
    private static KnowledgeBaseDtos.KbResponse mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new KnowledgeBaseDtos.KbResponse(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getString("description"),
                rs.getString("visibility"),
                rs.getObject("dept_id", Long.class),
                rs.getObject("owner_id", Long.class),
                rs.getInt("cache_ver"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class));
    }
}
