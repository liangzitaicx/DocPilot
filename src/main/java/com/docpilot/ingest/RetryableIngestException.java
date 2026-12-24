package com.docpilot.ingest;

/**
 * 标记文档摄取过程中的临时可重试异常，例如 Embedding API 限流、服务端错误或网络超时。
 *
 * <p>MQ 消费者可据此与不可重试异常区分：临时故障进入重试流程，配置或数据错误直接进入死信队列。
 */
public class RetryableIngestException extends RuntimeException {

    /**
     * 使用错误描述创建可重试摄取异常。
     *
     * @param message 临时故障说明
     */
    public RetryableIngestException(String message) {
        super(message);
    }

    /**
     * 使用错误描述和原始原因创建可重试摄取异常。
     *
     * @param message 临时故障说明
     * @param cause 触发重试的底层异常
     */
    public RetryableIngestException(String message, Throwable cause) {
        super(message, cause);
    }
}
