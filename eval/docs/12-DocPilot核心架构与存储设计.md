# DocPilot 核心架构与存储设计

## 1. 异步文档摄取流程

上传接口 `POST /api/kbs/{kbId}/documents` 支持 `MD`、`TXT`、`PDF` 三类文档，单文件上限 **20MB**，上传后不会在 HTTP 请求内同步解析，而是立即返回 `PENDING` 状态。

1. 通过 `FileStorage` 单趟流式读取文件并同步计算 SHA-256 哈希与字节数，服务端生成 `<kbId>/<uuid>.<ext>` 作为存储 Key。
2. 数据库通过 `UNIQUE (kb_id, content_hash)` 与 `ON CONFLICT DO NOTHING RETURNING` 实现并发去重，重复上传直接返回 `deduplicated=true`。
3. 事务提交后（`afterCommit`）向 RabbitMQ 队列 `doc.ingest.queue` 发送摄取消息。
4. `IngestConsumer` 以手动 ACK 模式抢占文档并置为 `PARSING`，流式下载文件至临时文件解析并按 Markdown 标题分块（默认 chunk-size `500`、overlap `80`），同时记录切片的 `start_line` 和 `end_line`。
5. 置为 `INDEXING` 后在数据库事务外调用 Embedding API（连接超时 **5 秒**、读取超时 **30 秒**，按响应 `index` 还原顺序）。
6. 最后在短事务内替换旧切片、将文档标记为 `READY` 并递增知识库 `cache_ver`。
7. 不可重试异常或达到重试上限时，消息以 `requeue=false` 进入死信队列 `doc.ingest.dlq`，文档标记为 `FAILED`，可调用 `POST /api/documents/{docId}/retry` 手动重跑。

## 2. 可插拔文件存储（MinIO 与本地磁盘）

DocPilot 抽象了 `FileStorage` 接口，默认启用 **MinIO 对象存储**（兼容 S3 协议），也可以通过环境变量 `DOCPILOT_STORAGE_TYPE=local` 切回本地磁盘存储。

- `MinioFileStorage`：默认端口 API `9000`、控制台 `9001`，默认 Bucket 名称为 `docpilot`。首次写入时通过双重检查锁幂等创建 Bucket；删除知识库时按前缀 `<kbId>/` 递归清理全部对象。
- `LocalFileStorage`：默认根目录 `./data/uploads`，严格校验绝对规范路径以防止路径穿越。

## 3. 混合检索与防幻觉策略

问答接口 `POST /api/chat/stream` 采用 `pgvector` 向量检索与 `tsvector` 全文检索双路召回，每路默认 Top-20，经 `FULL OUTER JOIN` + RRF（`rrf-k = 60`）融合后取 Top-5。

- 检索拒答阈值 `min-similarity-threshold` 为 **0.48**。
- 热点问答缓存准入阈值 `cache-min-similarity` 为 **0.55**，且必须同时满足 `refused=false`、`invalidCitationsRemoved=0`、`unverifiedTokens` 为空。
- 缓存 TTL 默认 **60 分钟**，通过将 `knowledge_base.cache_ver` 编入 Redis Key 实现逻辑失效，不使用 `KEYS *`。
