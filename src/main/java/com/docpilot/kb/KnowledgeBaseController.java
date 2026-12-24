package com.docpilot.kb;

import com.docpilot.auth.AuthUser;
import com.docpilot.common.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 知识库接口控制器，提供知识库创建、可见列表查询和删除入口。
 */
@RestController
@RequestMapping("/api/kbs")
public class KnowledgeBaseController {

    private final KnowledgeBaseService knowledgeBaseService;

    /**
     * 创建知识库控制器。
     *
     * @param knowledgeBaseService 用于执行知识库业务和权限校验
     */
    public KnowledgeBaseController(KnowledgeBaseService knowledgeBaseService) {
        this.knowledgeBaseService = knowledgeBaseService;
    }

    /**
     * 创建知识库，仅管理员和编辑角色可调用。
     *
     * @param request 创建知识库请求
     * @param user 当前登录用户
     * @return 包含新知识库信息的统一成功响应
     */
    @PostMapping
    @PreAuthorize("hasAnyRole('ADMIN','EDITOR')")
    public ApiResponse<KnowledgeBaseDtos.KbResponse> create(
            @Valid @RequestBody KnowledgeBaseDtos.CreateKbRequest request,
            @AuthenticationPrincipal AuthUser user) {
        return ApiResponse.ok(knowledgeBaseService.create(request, user));
    }

    /**
     * 查询当前登录用户可见的知识库列表。
     *
     * @param user 当前登录用户
     * @return 包含可见知识库列表的统一成功响应
     */
    @GetMapping
    public ApiResponse<List<KnowledgeBaseDtos.KbResponse>> list(@AuthenticationPrincipal AuthUser user) {
        return ApiResponse.ok(knowledgeBaseService.listVisible(user));
    }

    /**
     * 删除指定知识库，由服务层校验管理员或所有者权限。
     *
     * @param kbId 知识库主键
     * @param user 当前登录用户
     * @return 删除成功且不携带数据的统一响应
     */
    @DeleteMapping("/{kbId}")
    public ApiResponse<Void> delete(@PathVariable Long kbId, @AuthenticationPrincipal AuthUser user) {
        knowledgeBaseService.delete(kbId, user);
        return ApiResponse.ok();
    }
}
