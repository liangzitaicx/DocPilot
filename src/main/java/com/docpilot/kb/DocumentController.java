package com.docpilot.kb;

import com.docpilot.auth.AuthUser;
import com.docpilot.common.ApiResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * 文档接口控制器，提供知识库下的文档上传和分页列表查询入口。
 */
@RestController
@RequestMapping("/api/kbs/{kbId}/documents")
public class DocumentController {

    private final DocumentService documentService;

    /**
     * 创建文档接口控制器。
     *
     * @param documentService 用于执行文档上传和分页查询业务
     */
    public DocumentController(DocumentService documentService) {
        this.documentService = documentService;
    }

    /**
     * 上传文档到指定知识库，仅管理员和编辑角色可调用。
     *
     * @param kbId 知识库主键
     * @param file 上传的文件
     * @param user 当前登录用户
     * @return 包含文档信息和去重标记的统一成功响应
     */
    @PostMapping
    @PreAuthorize("hasAnyRole('ADMIN','EDITOR')")
    public ApiResponse<DocumentDtos.UploadDocumentResult> upload(
            @PathVariable("kbId") Long kbId,
            @RequestParam("file") MultipartFile file,
            @AuthenticationPrincipal AuthUser user) {
        return ApiResponse.ok(documentService.upload(kbId, file, user));
    }

    /**
     * 分页查询指定知识库下当前用户可见的文档列表。
     *
     * @param kbId 知识库主键
     * @param page 页码，从 0 开始，默认 0
     * @param size 每页数量，默认 20
     * @param user 当前登录用户
     * @return 包含当前页文档列表的统一成功响应
     */
    @GetMapping
    public ApiResponse<List<DocumentDtos.DocumentResponse>> list(
            @PathVariable("kbId") Long kbId,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size,
            @AuthenticationPrincipal AuthUser user) {
        return ApiResponse.ok(documentService.listByKb(kbId, page, size, user));
    }
}
