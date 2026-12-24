package com.docpilot.ingest;

import com.docpilot.auth.AuthUser;
import com.docpilot.common.ApiResponse;
import com.docpilot.common.BizException;
import com.docpilot.common.ErrorCode;
import com.docpilot.kb.KnowledgeBaseService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 文档手动重试接口控制器，仅允许有权限的管理员或编辑重新投递失败文档的摄取任务。
 */
@RestController
@RequestMapping("/api/documents")
public class DocumentRetryController {

    private static final String SELECT_DOCUMENT_STATE_SQL =
            "SELECT kb_id, status FROM document WHERE id = ?";

    private static final String RESET_FAILED_DOCUMENT_SQL =
            "UPDATE document SET status = 'PENDING', retry_count = 0, error_msg = NULL, updated_at = NOW() "
                    + "WHERE id = ? AND status = 'FAILED'";

    private final JdbcTemplate jdbcTemplate;
    private final KnowledgeBaseService knowledgeBaseService;
    private final IngestProducer ingestProducer;

    /**
     * 创建文档重试控制器。
     *
     * @param jdbcTemplate 用于查询文档状态并原子重置失败文档
     * @param knowledgeBaseService 用于校验当前用户对文档所属知识库的可见性
     * @param ingestProducer 用于在重置事务提交后重新投递摄取消息
     */
    public DocumentRetryController(JdbcTemplate jdbcTemplate,
                                   KnowledgeBaseService knowledgeBaseService,
                                   IngestProducer ingestProducer) {
        this.jdbcTemplate = jdbcTemplate;
        this.knowledgeBaseService = knowledgeBaseService;
        this.ingestProducer = ingestProducer;
    }

    /**
     * 手动重试指定失败文档，重置状态并在事务提交后重新投递摄取消息。
     *
     * @param docId 文档主键
     * @param user 当前登录用户
     * @return 重试任务提交成功的统一响应
     * @throws BizException 文档不存在时抛出 {@link ErrorCode#NOT_FOUND}，无权访问或状态不允许重试时抛出
     *         {@link ErrorCode#FORBIDDEN} 或 {@link ErrorCode#CONFLICT}
     */
    @PostMapping("/{docId}/retry")
    @PreAuthorize("hasAnyRole('ADMIN','EDITOR')")
    @Transactional
    public ApiResponse<Void> retry(@PathVariable("docId") Long docId,
                                   @AuthenticationPrincipal AuthUser user) {
        List<DocumentState> rows = jdbcTemplate.query(
                SELECT_DOCUMENT_STATE_SQL,
                (rs, rowNum) -> new DocumentState(rs.getLong("kb_id"), rs.getString("status")),
                docId);
        DocumentState state = rows.stream().findFirst()
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "文档不存在"));

        // 先校验知识库可见性，避免无权用户通过状态冲突差异探测其不可见知识库中的文档状态。
        knowledgeBaseService.requireVisible(state.kbId(), user);
        if (!"FAILED".equals(state.status())) {
            throw new BizException(ErrorCode.CONFLICT, "仅失败状态的文档允许重试");
        }

        // 条件 UPDATE 再次锁定 FAILED 状态，并发手动重试只有一个请求能影响 1 行并投递消息，防止双发。
        int updated = jdbcTemplate.update(RESET_FAILED_DOCUMENT_SQL, docId);
        if (updated == 0) {
            throw new BizException(ErrorCode.CONFLICT, "文档状态已变化，请刷新后重试");
        }
        // 事务提交后再向 MQ 投递消息，避免状态回滚后消费者收到任务却抢占不到 PENDING 文档。
        ingestProducer.publishAfterCommit(docId, state.kbId());
        return ApiResponse.ok();
    }

    /**
     * 文档重试所需的最小状态快照。
     *
     * @param kbId 文档所属知识库主键
     * @param status 文档当前摄取状态
     */
    private record DocumentState(Long kbId, String status) {
    }
}
