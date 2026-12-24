package com.docpilot.ingest;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 文档摄取链路的 RabbitMQ 拓扑与消息序列化配置，声明主链路和死信链路的持久化交换机、队列及绑定。
 */
@Configuration
public class IngestRabbitConfig {

    public static final String INGEST_EXCHANGE = "doc.ingest.exchange";
    public static final String INGEST_QUEUE = "doc.ingest.queue";
    public static final String INGEST_ROUTING_KEY = "doc.ingest";
    public static final String INGEST_DLX = "doc.ingest.dlx";
    public static final String INGEST_DLQ = "doc.ingest.dlq";
    public static final String INGEST_FAILED_ROUTING_KEY = "doc.ingest.failed";

    /**
     * 创建文档摄取主交换机。
     *
     * @return 持久化的 Direct 类型主交换机
     */
    @Bean
    public DirectExchange ingestExchange() {
        // 设为 durable 使交换机和绑定在 Broker 重启后仍然存在，避免重启期间或之后的消息无法路由。
        return new DirectExchange(INGEST_EXCHANGE, true, false);
    }

    /**
     * 创建文档摄取主队列，并绑定死信交换机与死信路由键。
     *
     * @return 持久化且配置了死信转发参数的主队列
     */
    @Bean
    public Queue ingestQueue() {
        // 主队列持久化可保留排队消息；显式配置 DLX，使拒绝、过期或超过重试次数的消息进入死信链路。
        return QueueBuilder.durable(INGEST_QUEUE)
                .deadLetterExchange(INGEST_DLX)
                .deadLetterRoutingKey(INGEST_FAILED_ROUTING_KEY)
                .build();
    }

    /**
     * 创建文档摄取死信交换机。
     *
     * @return 持久化的 Direct 类型死信交换机
     */
    @Bean
    public DirectExchange ingestDlx() {
        // 死信交换机同样持久化，确保主队列失败消息在 Broker 重启后仍能进入死信队列等待排查。
        return new DirectExchange(INGEST_DLX, true, false);
    }

    /**
     * 创建文档摄取死信队列。
     *
     * @return 持久化的死信队列
     */
    @Bean
    public Queue ingestDlq() {
        // 死信队列持久化可避免 Broker 重启时丢失待人工排查或重放的失败消息。
        return QueueBuilder.durable(INGEST_DLQ).build();
    }

    /**
     * 将主队列绑定到主交换机。
     *
     * @param ingestQueue 文档摄取主队列
     * @param ingestExchange 文档摄取主交换机
     * @return 使用 {@value #INGEST_ROUTING_KEY} 路由键的主链路绑定
     */
    @Bean
    public Binding ingestBinding(@Qualifier("ingestQueue") Queue ingestQueue,
                                 @Qualifier("ingestExchange") DirectExchange ingestExchange) {
        return BindingBuilder.bind(ingestQueue).to(ingestExchange).with(INGEST_ROUTING_KEY);
    }

    /**
     * 将死信队列绑定到死信交换机。
     *
     * @param ingestDlq 文档摄取死信队列
     * @param ingestDlx 文档摄取死信交换机
     * @return 使用 {@value #INGEST_FAILED_ROUTING_KEY} 路由键的死信绑定
     */
    @Bean
    public Binding dlqBinding(@Qualifier("ingestDlq") Queue ingestDlq,
                              @Qualifier("ingestDlx") DirectExchange ingestDlx) {
        return BindingBuilder.bind(ingestDlq).to(ingestDlx).with(INGEST_FAILED_ROUTING_KEY);
    }

    /**
     * 创建 RabbitMQ 消息转换器，以 JSON 序列化和反序列化消息体。
     *
     * @return 基于 Jackson 的 JSON 消息转换器
     */
    @Bean
    public MessageConverter messageConverter() {
        // 采用 JSON 便于在管理界面直接排查消息内容，同时避免 Java 原生序列化的类版本耦合与反序列化风险。
        return new Jackson2JsonMessageConverter();
    }
}
