package com.docpilot.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

import java.util.stream.Collectors;

/**
 * 全局异常处理器，将业务异常和常见框架异常统一转换为 {@link ApiResponse} 响应。
 *
 * <p>处理器同时设置 HTTP 状态码和响应体业务码，使前端与网关获得一致的错误语义；未知异常只在服务端记录堆栈。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /**
     * 处理业务异常，按异常携带的错误码映射 HTTP 状态与响应体。
     *
     * @param ex 业务异常
     * @return 与错误码对应的统一失败响应
     */
    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResponse<Void>> handleBizException(BizException ex) {
        ErrorCode errorCode = ex.getErrorCode();
        // 以异常携带的 ErrorCode 为准，保证业务码与 HTTP 状态码一致。
        return ResponseEntity.status(errorCode.getHttpStatus())
                .body(ApiResponse.fail(errorCode.getCode(), ex.getMessage()));
    }

    /**
     * 处理请求体参数校验异常，将字段级错误拼接为可读提示。
     *
     * @param ex Spring 的参数校验异常
     * @return 状态为 400 的统一失败响应
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidationException(MethodArgumentNotValidException ex) {
        // 汇总全部字段错误，前端可一次展示并引导用户完整修正。
        String message = ex.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .collect(Collectors.joining("; "));
        ErrorCode errorCode = ErrorCode.BAD_REQUEST;
        // 仅存在对象级错误时没有字段信息，回退到通用文案避免空 message。
        if (message.isBlank()) {
            message = errorCode.getMessage();
        }
        return ResponseEntity.status(errorCode.getHttpStatus())
                .body(ApiResponse.fail(errorCode.getCode(), message));
    }

    /**
     * 处理方法级鉴权拒绝异常，返回与安全过滤链一致的 403 统一失败响应。
     *
     * <p>{@code @PreAuthorize} 在控制器代理的方法调用阶段才执行并抛出
     * {@link org.springframework.security.authorization.AuthorizationDeniedException}，此时请求已通过安全过滤链，
     * 异常会先交给 Spring MVC 的异常解析器而不是 {@code SecurityConfig} 中的 {@code accessDeniedHandler}，
     * 因此需要在此显式转换，避免被兜底处理器误判为 500。
     *
     * @param ex 方法级或控制器层抛出的访问拒绝异常
     * @return 状态为 403 的统一失败响应
     */
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiResponse<Void>> handleAccessDeniedException(AccessDeniedException ex) {
        ErrorCode errorCode = ErrorCode.FORBIDDEN;
        // @PreAuthorize 的 AOP 校验发生在 DispatcherServlet 调用控制器时，已越过 ExceptionTranslationFilter；
        // 若不在此按 403 处理，就会落入 Exception 兜底处理器被错误转换成 500。
        return ResponseEntity.status(errorCode.getHttpStatus())
                .body(ApiResponse.fail(errorCode.getCode(), errorCode.getMessage()));
    }

    /**
     * 处理请求体无法读取或 JSON 解析失败异常，返回 400 统一失败响应。
     *
     * @param ex 请求体读取或反序列化异常
     * @return 状态为 400、提示为请求体格式错误的统一失败响应
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleHttpMessageNotReadableException(
            HttpMessageNotReadableException ex) {
        ErrorCode errorCode = ErrorCode.BAD_REQUEST;
        // 非法 JSON、字段类型不匹配等属于客户端输入错误而非服务端故障；对外固定提示，避免暴露反序列化内部细节。
        return ResponseEntity.status(errorCode.getHttpStatus())
                .body(ApiResponse.fail(errorCode.getCode(), "请求体格式错误"));
    }

    /**
     * 处理路径/查询参数类型不匹配、缺少必填参数或缺少上传文件字段等客户端请求错误，避免被兜底为 500。
     *
     * @param ex Spring MVC 参数绑定异常
     * @return 状态为 400 的统一失败响应
     */
    @ExceptionHandler({
            MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class,
            MissingServletRequestPartException.class
    })
    public ResponseEntity<ApiResponse<Void>> handleBadRequestBindingException(Exception ex) {
        ErrorCode errorCode = ErrorCode.BAD_REQUEST;
        return ResponseEntity.status(errorCode.getHttpStatus())
                .body(ApiResponse.fail(errorCode.getCode(), "请求参数格式错误或缺少必填项"));
    }

    /**
     * 处理上传大小超限异常，返回通用提示而不透出容器细节。
     *
     * @param ex 上传大小超限异常
     * @return 状态为 413 的统一失败响应
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> handleMaxUploadSizeExceededException(
            MaxUploadSizeExceededException ex) {
        ErrorCode errorCode = ErrorCode.PAYLOAD_TOO_LARGE;
        // 响应固定使用通用提示，避免暴露容器配置或临时目录等实现细节。
        return ResponseEntity.status(errorCode.getHttpStatus())
                .body(ApiResponse.fail(errorCode.getCode(), errorCode.getMessage()));
    }

    /**
     * 处理不支持的 HTTP 请求方法异常，返回标准 405 响应，避免落入兜底处理器变成 500。
     *
     * @param ex HTTP 方法不支持异常
     * @return 状态为 405 的统一失败响应
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodNotSupportedException(
            HttpRequestMethodNotSupportedException ex) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .body(ApiResponse.fail(40500, "不支持的请求方法: " + ex.getMethod()));
    }

    /**
     * 兜底处理未预期异常，记录完整错误日志并返回通用失败响应。
     *
     * @param ex 未被其他处理器捕获的异常
     * @return 状态为 500 的统一失败响应，不包含异常堆栈或原始消息
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleException(Exception ex) {
        // 堆栈只写入服务端日志，对外使用通用文案，防止泄露内部实现和敏感信息。
        log.error("Unhandled exception", ex);
        ErrorCode errorCode = ErrorCode.INTERNAL_ERROR;
        return ResponseEntity.status(errorCode.getHttpStatus())
                .body(ApiResponse.fail(errorCode.getCode(), errorCode.getMessage()));
    }
}
