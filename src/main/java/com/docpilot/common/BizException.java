package com.docpilot.common;

/**
 * 业务异常，用于携带稳定的 {@link ErrorCode} 并交由全局异常处理器统一转换为响应。
 */
public class BizException extends RuntimeException {

    private final ErrorCode errorCode;

    /**
     * 使用错误码自带的默认文案创建业务异常。
     *
     * @param errorCode 业务错误码，同时决定响应中的业务码、HTTP 状态码和提示文案
     */
    public BizException(ErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }

    /**
     * 使用自定义详情消息创建业务异常。
     *
     * <p>错误码保持不变，确保上层仍能统一映射响应状态；详情消息用于提供更具体的错误说明。
     *
     * @param errorCode 业务错误码
     * @param detailMessage 对外返回的具体错误说明
     */
    public BizException(ErrorCode errorCode, String detailMessage) {
        // 详情消息只替换对外提示，错误码仍用于确定响应状态和业务分支。
        super(detailMessage);
        this.errorCode = errorCode;
    }

    /**
     * 获取异常携带的业务错误码。
     *
     * @return 业务错误码
     */
    public ErrorCode getErrorCode() {
        return errorCode;
    }
}
