package com.docpilot.auth;

import com.docpilot.common.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 管理员用户与部门管理接口控制器，仅允许 ADMIN 角色进行组织与账号管理。
 */
@RestController
@RequestMapping("/api/admin")
@PreAuthorize("hasRole('ADMIN')")
public class AdminController {

    private final AdminManagementService adminManagementService;

    /**
     * 创建管理员管理接口控制器。
     *
     * @param adminManagementService 用于执行部门与用户管理业务
     */
    public AdminController(AdminManagementService adminManagementService) {
        this.adminManagementService = adminManagementService;
    }

    /**
     * 查询全部部门及关联统计。
     *
     * @return 部门列表的统一成功响应
     */
    @GetMapping("/depts")
    public ApiResponse<List<AdminDtos.DeptResponse>> listDepts() {
        return ApiResponse.ok(adminManagementService.listDepts());
    }

    /**
     * 创建新部门。
     *
     * @param request 部门创建请求
     * @return 新部门信息的统一成功响应
     */
    @PostMapping("/depts")
    public ApiResponse<AdminDtos.DeptResponse> createDept(@Valid @RequestBody AdminDtos.DeptRequest request) {
        return ApiResponse.ok(adminManagementService.createDept(request.name()));
    }

    /**
     * 修改指定部门名称。
     *
     * @param deptId 部门主键
     * @param request 部门修改请求
     * @return 更新后部门信息的统一成功响应
     */
    @PutMapping("/depts/{deptId}")
    public ApiResponse<AdminDtos.DeptResponse> updateDept(
            @PathVariable("deptId") Long deptId,
            @Valid @RequestBody AdminDtos.DeptRequest request) {
        return ApiResponse.ok(adminManagementService.updateDept(deptId, request.name()));
    }

    /**
     * 删除指定部门。
     *
     * @param deptId 部门主键
     * @return 删除成功的统一响应
     */
    @DeleteMapping("/depts/{deptId}")
    public ApiResponse<Void> deleteDept(@PathVariable("deptId") Long deptId) {
        adminManagementService.deleteDept(deptId);
        return ApiResponse.ok();
    }

    /**
     * 查询全部后台用户及其部门名称。
     *
     * @return 用户列表的统一成功响应
     */
    @GetMapping("/users")
    public ApiResponse<List<AdminDtos.UserResponse>> listUsers() {
        return ApiResponse.ok(adminManagementService.listUsers());
    }

    /**
     * 创建后台用户。
     *
     * @param request 用户创建请求
     * @return 新用户公开信息的统一成功响应
     */
    @PostMapping("/users")
    public ApiResponse<AdminDtos.UserResponse> createUser(
            @Valid @RequestBody AdminDtos.CreateUserRequest request) {
        return ApiResponse.ok(adminManagementService.createUser(request));
    }

    /**
     * 修改指定用户的角色、部门与启用状态。
     *
     * @param userId 用户主键
     * @param request 用户修改请求
     * @param operator 当前执行操作的管理员
     * @return 更新后用户公开信息的统一成功响应
     */
    @PutMapping("/users/{userId}")
    public ApiResponse<AdminDtos.UserResponse> updateUser(
            @PathVariable("userId") Long userId,
            @Valid @RequestBody AdminDtos.UpdateUserRequest request,
            @AuthenticationPrincipal AuthUser operator) {
        return ApiResponse.ok(adminManagementService.updateUser(userId, request, operator));
    }

    /**
     * 管理员重置指定用户密码。
     *
     * @param userId 用户主键
     * @param request 重置密码请求
     * @return 重置成功的统一响应，不返回任何密码信息
     */
    @PutMapping("/users/{userId}/password")
    public ApiResponse<Void> resetPassword(
            @PathVariable("userId") Long userId,
            @Valid @RequestBody AdminDtos.ResetPasswordRequest request) {
        adminManagementService.resetPassword(userId, request.newPassword());
        return ApiResponse.ok();
    }
}
