# DocPilot

企业内部文档 RAG 问答平台，后端是 Java 21 + Spring Boot 3.3，前端是 Vue 3 + TypeScript。直接调 OpenAI 兼容 API（默认 SiliconFlow `BAAI/bge-m3` + DeepSeek `deepseek-chat`），没有套 AI 框架。

## 功能

- **文档与知识库**：支持上传 `MD` / `TXT` / `PDF`，按 `PUBLIC` / `DEPT` / `PRIVATE` 控制可见范围；文件默认存 MinIO（也可切到本地目录），上传后 SHA-256 去重，通过 RabbitMQ 异步解析入库（带死信队列和失败重试）。
- **混合检索与权限隔离**：查询前先按当前用户可见知识库过滤，再做 `pgvector` 向量 + `tsvector` 全文双路召回，RRF 融合排序。
- **流式问答与原文引用**：SSE 流式输出，低相关度直接拒答；生成后校验引用编号和关键数字，前端支持定位到原文对应行号。
- **缓存与限流**：Redis 按知识库版本号 `cache_ver` 失效热点问答缓存，并做登录/问答固定窗口限流。
- **账号与审计**：JWT 鉴权（改密/禁用即时失效），管理员可管理部门、用户和查看问答审计日志。

## 界面展示

![智能问答首页](docs/images/chat-home.png)

![问答与引用来源](docs/images/chat-answer.png)

## 部署

### 环境依赖

- JDK 21、Maven 3.9+
- Node.js 18+
- Docker / Docker Compose
- 一个 1024 维 Embedding API Key（如 SiliconFlow `BAAI/bge-m3`）和一个 LLM API Key（如 DeepSeek）

### 1. 配置环境变量

```bash
cp .env.example .env
```

编辑 `.env`，填入两个必填 Key：

```env
DOCPILOT_EMBED_API_KEY=你的向量模型APIKey
DOCPILOT_LLM_API_KEY=你的DeepSeekAPIKey
```

如本机 `5432` 端口已被占用，把 `DOCPILOT_DB_PORT` 和 `DOCPILOT_DB_URL` 一起改为其他端口即可。切换本地磁盘存储可将 `DOCPILOT_STORAGE_TYPE` 设为 `local`。

### 2. 启动基础服务

```bash
docker compose up -d
```

- RabbitMQ 控制台：`http://localhost:15672`（`docpilot` / `docpilot123`）
- MinIO 控制台：`http://localhost:9001`（`minioadmin` / `minioadmin123`）

### 3. 启动后端

启动时 Flyway 会自动执行数据库迁移。

Linux / macOS：

```bash
set -a; source .env; set +a
mvn spring-boot:run
```

Windows PowerShell：

```powershell
Get-Content .env | Where-Object { $_ -match '^\s*[^#].*=' } | ForEach-Object {
  $k, $v = $_ -split '=', 2
  [Environment]::SetEnvironmentVariable($k.Trim(), $v.Trim(), 'Process')
}
mvn spring-boot:run
```

### 4. 启动前端

```bash
cd web
npm install
npm run dev
```

访问 `http://localhost:5173`（Vite 已配置 `/api` 代理到 `http://localhost:8080`）。

### 默认账号

非 `prod` 环境会自动初始化以下测试账号：

- `admin` / `admin123`（管理员）
- `editor_a` / `123456`（研发部编辑）
- `user_a` / `123456`（研发部成员）
- `user_b` / `123456`（产品部成员）

生产部署时设置 `SPRING_PROFILES_ACTIVE=prod` 及 `DOCPILOT_INIT_ADMIN_PASSWORD` 等强口令（见 [`application-prod.yml`](src/main/resources/application-prod.yml)），漏配敏感项会直接启动失败，且不会创建测试账号。

## 技术栈

- 后端：Spring Boot 3 + Spring Security + Flyway
- LLM：DeepSeek + `BAAI/bge-m3`
- 向量库：PostgreSQL + `pgvector`
- 中间件：RabbitMQ + Redis + MinIO
- 前端：Vue 3 + TypeScript + Tailwind

