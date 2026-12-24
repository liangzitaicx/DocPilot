package com.docpilot.kb;

/**
 * 知识库可见范围，决定知识库在列表查询和访问校验中的授权规则。
 */
public enum KnowledgeBaseVisibility {

    /** 所有已认证用户均可访问。 */
    PUBLIC,

    /** 仅创建人所属部门内的用户可访问。 */
    DEPT,

    /** 仅创建人本人可访问。 */
    PRIVATE
}
