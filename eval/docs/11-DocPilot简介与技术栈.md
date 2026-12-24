# DocPilot 项目简介与技术栈

## 1. 项目定位

DocPilot 是一个面向研发团队与企业内部资料场景的 **RAG（检索增强生成）知识库问答平台**。它通过“异步文档摄取 + 权限前置混合检索 + 防幻觉引用核验 + 版本化缓存”，让团队能够在隔离部门权限的前提下，基于私有文档获得可溯源的流式问答。

## 2. 技术栈选型

- **后端核心**：Java 21、Spring Boot 3.3.13、Spring Security + JWT（HS256）、`JdbcTemplate`、Jakarta Validation。
- **数据库与迁移**：PostgreSQL 16 + `pgvector`（1024 维 HNSW 向量索引 + `tsvector` GIN 全文索引）、Flyway（`V1–V4`）。
- **中间件**：RabbitMQ 3.13（持久化队列 + DLX/DLQ 死信队列）、Redis 7（热点问答缓存 + `token_version` 缓存 + 接口限流）、MinIO（S3 兼容对象存储）。
- **文档与模型接入**：Apache PDFBox 3.0.3 解析 PDF；零大型 AI 框架封装，直接通过 Spring `RestClient` 调用 SiliconFlow `BAAI/bge-m3`（1024 维）向量接口，通过 JDK 21 `HttpClient` 调用 DeepSeek `deepseek-chat` 流式接口。
- **前端界面**：Vue 3、Vite 6、TypeScript、Tailwind CSS、`lucide-vue-next`、`marked` + `DOMPurify`。

## 3. 主要功能模块

- `common`：统一响应体 `ApiResponse`、业务错误码 `ErrorCode`、全局异常处理 `GlobalExceptionHandler` 与流式 SHA-256 工具 `HashUtils`。
- `auth`：登录认证、JWT 即时吊销（`TokenVersionService`）、Redis 限流（`RateLimitFilter`）、环境变量首管引导（`AdminBootstrapInitializer`）与管理员组织账号 CRUD（`AdminController`）。
- `kb`：可插拔存储接口 `FileStorage`（默认 `MinioFileStorage`，可选 `LocalFileStorage`）、知识库与文档管理、原文与切片行号预览。
- `ingest`：RabbitMQ 拓扑、事务后投递、`DocumentParser`、`TextChunker`、`EmbeddingClient` 与 `IngestConsumer`。
- `retrieval`：基于 PostgreSQL CTE 的权限前置双路召回与 RRF 融合排序。
- `chat`：强约束 Prompt、引用白名单与关键数字边界校验、版本化缓存与虚拟线程 SSE 接口。
- `eval`：问答审计日志静默落库与管理员分页查询。
