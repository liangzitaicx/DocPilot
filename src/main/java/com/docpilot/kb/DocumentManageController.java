package com.docpilot.kb;

import com.docpilot.auth.AuthUser;
import com.docpilot.common.ApiResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 文档管理接口控制器，提供管理员或编辑删除文档及其关联索引数据的入口。
 */
@RestController
@RequestMapping("/api/documents")
public class DocumentManageController {

    private final DocumentService documentService;

    /**
     * 创建文档管理接口控制器。
     *
     * @param documentService 用于执行带权限校验的事务化文档删除
     */
    public DocumentManageController(DocumentService documentService) {
        this.documentService = documentService;
    }

    /**
     * 预览指定文档纯文本原文，权限由服务层按所属知识库可见性校验。
     *
     * @param docId 文档主键
     * @param user 当前登录用户
     * @return 文档原文预览响应
     */
    @GetMapping("/{docId}/content")
    public ApiResponse<DocumentDtos.DocumentContentResponse> getContent(
            @PathVariable("docId") Long docId,
            @AuthenticationPrincipal AuthUser user) {
        return ApiResponse.ok(documentService.getContent(docId, user));
    }

    /**
     * 查询指定文档切分后的切片列表（不含向量列），权限由服务层按所属知识库可见性校验。
     *
     * @param docId 文档主键
     * @param user 当前登录用户
     * @return 文档切片列表
     */
    @GetMapping("/{docId}/chunks")
    public ApiResponse<List<DocumentDtos.DocumentChunkResponse>> listChunks(
            @PathVariable("docId") Long docId,
            @AuthenticationPrincipal AuthUser user) {
        return ApiResponse.ok(documentService.listChunks(docId, user));
    }

    /**
     * 删除指定文档、数据库切片和事务提交后的物理文件，并逻辑失效知识库缓存。
     *
     * @param docId 文档主键
     * @param user 当前登录用户
     * @return 删除成功的统一响应
     */
    @DeleteMapping("/{docId}")
    @PreAuthorize("hasAnyRole('ADMIN','EDITOR')")
    public ApiResponse<Void> delete(@PathVariable("docId") Long docId,
                                    @AuthenticationPrincipal AuthUser user) {
        documentService.delete(docId, user);
        return ApiResponse.ok();
    }
}
