# DocPilot 认证权限与部署指南

## 1. 认证与 JWT 即时吊销

- 登录接口 `POST /api/auth/login` 使用 BCrypt 校验密码；用户名不存在时也会执行一次预计算的假哈希校验，用于缓解耗时枚举攻击。
- JWT 采用 HS256 签名，密钥长度至少 **32 字节**，默认有效期 **24 小时**，载荷包含 `userId`、`role`、`deptId` 与 `tv`（`token_version`）。
- 数据库 `sys_user` 表通过 Flyway `V4` 新增 `token_version` 列（默认 `1`）。服务端在 Redis 中以 `docpilot:auth:tv:<userId>` 缓存当前版本（TTL **5 分钟**，禁用或不存在账号存哨兵值 `-1`）。
- 当管理员修改用户角色/部门、禁用账号或重置密码时，数据库自动执行 `token_version = token_version + 1` 并删除对应 Redis 缓存，旧 JWT 下一次请求立即返回 `401`（错误码 `40100`）。

## 2. 初始管理员与组织管理

- 非 `prod` 环境：`DevDataInitializer` 幂等初始化 `admin`、`editor_a`、`user_a`、`user_b` 四个开发测试账号。
- 生产环境（`SPRING_PROFILES_ACTIVE=prod`）：不创建默认测试账号；由 `AdminBootstrapInitializer` 在启动时检查 `sys_user` 中是否存在 `ADMIN`，若不存在且配置了 `DOCPILOT_INIT_ADMIN_PASSWORD`，自动创建首个管理员账号（用户名默认 `admin`）。未配置密码时仅输出告警，绝不写入硬编码弱口令。
- 管理员登录后可通过 `/admin` 页面或 `/api/admin/**` 接口管理部门和账号；删除部门前显式校验是否存在关联用户或知识库，非空部门返回 `40900` 拒绝删除。

## 3. 环境变量与生产配置

- 复制 `.env.example` 为 `.env` 后，必须填入 `DOCPILOT_LLM_API_KEY` 与 `DOCPILOT_EMBED_API_KEY`。
- 若本机 `5432` 端口被其他 PostgreSQL 占用，可将 `DOCPILOT_DB_PORT` 与 `DOCPILOT_DB_URL` 统一改为 `5433`。
- 生产部署启用 `SPRING_PROFILES_ACTIVE=prod` 时，`application-prod.yml` 移除数据库、RabbitMQ、Redis、JWT、LLM、Embedding 的敏感默认值，漏配任意必需项将在启动阶段直接失败（Fail-Fast）。
- `docker-compose.yml` 包含 `docpilot-postgres`、`docpilot-rabbitmq`、`docpilot-redis` 与 `docpilot-minio` 四个容器，均已配置 `healthcheck` 健康检查。
