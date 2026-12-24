package com.docpilot.common;

import org.springframework.http.HttpStatus;

/**
 * DocPilot 的业务错误码定义，将稳定的业务码与对应的 HTTP 状态码绑定。
 *
 * <p>业务码供前端判断业务分支，HTTP 状态码供网关和监控识别错误类别。
 */
public enum ErrorCode {

    /** 请求参数不合法。 */
    BAD_REQUEST(40000, "请求参数错误", HttpStatus.BAD_REQUEST),

    /** 未认证或登录状态已过期。 */
    UNAUTHORIZED(40100, "未认证或登录已过期", HttpStatus.UNAUTHORIZED),

    /** 已认证用户没有执行该操作的权限。 */
    FORBIDDEN(40300, "没有权限执行此操作", HttpStatus.FORBIDDEN),

    /** 请求的资源不存在。 */
    NOT_FOUND(40400, "请求的资源不存在", HttpStatus.NOT_FOUND),

    /** 请求与资源当前状态冲突。 */
    CONFLICT(40900, "资源状态冲突", HttpStatus.CONFLICT),

    /** 上传内容超过服务端允许的大小。 */
    PAYLOAD_TOO_LARGE(41300, "上传内容过大", HttpStatus.PAYLOAD_TOO_LARGE),

    /** 请求过于频繁，已触发接口限流。 */
    TOO_MANY_REQUESTS(42900, "请求过于频繁，请稍后再试", HttpStatus.TOO_MANY_REQUESTS),

    /** 服务端发生未预期异常。 */
    INTERNAL_ERROR(50000, "服务器内部错误", HttpStatus.INTERNAL_SERVER_ERROR);

    private final int code;
    private final String message;
    private final HttpStatus httpStatus;

    /**
     * 创建错误码项。
     *
     * @param code 业务错误码
     * @param message 默认对外提示
     * @param httpStatus 对应的 HTTP 状态码
     */
    ErrorCode(int code, String message, HttpStatus httpStatus) {
        this.code = code;
        this.message = message;
        this.httpStatus = httpStatus;
    }

    /**
     * 获取业务错误码。
     *
     * @return 业务错误码
     */
    public int getCode() {
        return code;
    }

    /**
     * 获取默认对外提示。
     *
     * @return 默认错误提示
     */
    public String getMessage() {
        return message;
    }

    /**
     * 获取对应的 HTTP 状态码。
     *
     * @return HTTP 状态码
     */
    public HttpStatus getHttpStatus() {
        return httpStatus;
    }
}
