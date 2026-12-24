package com.docpilot.ingest;

import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 文档摄取消息生产者，负责在数据库事务提交后向 RabbitMQ 投递只包含主键的轻量消息。
 */
@Component
public class IngestProducer {

    private final RabbitTemplate rabbitTemplate;

    /**
     * 创建文档摄取消息生产者。
     *
     * @param rabbitTemplate 用于向摄取主交换机发送消息
     */
    public IngestProducer(RabbitTemplate rabbitTemplate) {
        this.rabbitTemplate = rabbitTemplate;
    }

    /**
     * 发布文档摄取消息；存在事务同步时延迟到事务提交成功后再发送，否则立即发送。
     *
     * @param documentId 待摄取的文档主键
     * @param kbId 文档所属知识库主键
     */
    public void publishAfterCommit(Long documentId, Long kbId) {
        // 消息只传主键，避免将大文件内容复制到 Broker；消费者可回库读取最新状态和磁盘文件。
        IngestMessage message = new IngestMessage(documentId, kbId);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            // 等数据库事务真正提交后再发消息，避免回滚产生“幽灵消息”或消费者先于提交查不到文档记录。
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send(message);
                }
            });
            return;
        }
        // 调用方没有开启事务时记录已自动提交，可直接发送消息。
        send(message);
    }

    /**
     * 将摄取消息发送到主交换机并路由至主队列。
     *
     * @param message 待发送的摄取消息
     */
    private void send(IngestMessage message) {
        rabbitTemplate.convertAndSend(
                IngestRabbitConfig.INGEST_EXCHANGE,
                IngestRabbitConfig.INGEST_ROUTING_KEY,
                message);
    }
}
