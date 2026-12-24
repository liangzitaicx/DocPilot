package com.docpilot.kb;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.OffsetDateTime;

/**
 * 知识库接口的数据传输对象，集中定义创建请求和响应结构，避免接口模型与数据库字段直接耦合。
 */
public final class KnowledgeBaseDtos {

    /**
     * 禁止实例化仅用于组织数据传输对象的容器类。
     */
    private KnowledgeBaseDtos() {
    }

    /**
     * 创建知识库的请求参数。
     *
     * @param name 知识库名称，不可为空白且最长 128 个字符
     * @param description 知识库描述，可为空且最长 1000 个字符
     * @param visibility 可见范围，不可为空
     * @param deptId 所属部门主键，仅管理员创建部门可见的知识库时可指定
     */
    public record CreateKbRequest(
            @NotBlank @Size(max = 128) String name,
            @Size(max = 1000) String description,
            @NotNull KnowledgeBaseVisibility visibility,
            Long deptId) {
    }

    /**
     * 知识库详情响应，数据库中的可见范围以字符串返回，便于前端直接展示和判断。
     *
     * @param id 知识库主键
     * @param name 知识库名称
     * @param description 知识库描述
     * @param visibility 可见范围，取值为 {@code PUBLIC}、{@code DEPT} 或 {@code PRIVATE}
     * @param deptId 所属部门主键，公开知识库为空
     * @param ownerId 创建人主键
     * @param cacheVer 缓存版本号，用于知识库内容变更后的缓存逻辑失效
     * @param createdAt 创建时间
     * @param updatedAt 更新时间
     */
    public record KbResponse(
            Long id,
            String name,
            String description,
            String visibility,
            Long deptId,
            Long ownerId,
            int cacheVer,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt) {
    }
}
