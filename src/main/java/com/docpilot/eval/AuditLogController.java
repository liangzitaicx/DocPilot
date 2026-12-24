package com.docpilot.eval;

import com.docpilot.common.ApiResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 问答审计接口控制器，仅向管理员提供分页查看调用审计日志的入口。
 */
@RestController
@RequestMapping("/api/audit")
public class AuditLogController {

    private final AuditLogService auditLogService;

    /**
     * 创建审计接口控制器。
     *
     * @param auditLogService 用于分页查询问答审计日志
     */
    public AuditLogController(AuditLogService auditLogService) {
        this.auditLogService = auditLogService;
    }

    /**
     * 分页查询最近的问答审计日志。
     *
     * @param page 页码，从 0 开始，默认 0
     * @param size 每页数量，默认 20
     * @return 包含当前页审计日志列表的统一成功响应
     */
    @GetMapping("/logs")
    @PreAuthorize("hasRole('ADMIN')")
    public ApiResponse<List<AuditLogService.AuditLogRow>> logs(
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(auditLogService.listRecent(page, size));
    }
}
