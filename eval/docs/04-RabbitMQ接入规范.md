# RabbitMQ接入规范

## 摄取链路拓扑

文档摄取主交换机为 `doc.ingest.exchange`，类型为 Direct 且设置为 durable；主队列为 `doc.ingest.queue`，使用路由键 `doc.ingest` 绑定到主交换机。死信交换机为 `doc.ingest.dlx`，死信队列为 `doc.ingest.dlq`，死信路由键为 `doc.ingest.failed`。主队列和死信队列都必须持久化。

## 可靠投递约束

生产者只有在数据库事务真正提交后才能发送摄取消息，避免事务回滚后产生查不到文档记录的“幽灵消息”。消息体只携带 `documentId` 和 `kbId`，不传文件内容。消费者使用手动 ACK，并把 `prefetch` 设置为 **2**，以限制单个消费者的未确认消息数量。

## 重试与死信策略

临时故障最多重试 **3次**，重试间隔按 **1秒、2秒、4秒** 递增；重试前要先把文档状态重置为 `PENDING`。遇到不可重试异常或超过重试上限时，消费者先将文档标记为 `FAILED`，再执行 `basicNack(requeue=false)` 让消息进入死信队列。达到上限后的消息不得重新回到主队列。
