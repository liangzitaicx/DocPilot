# Docker部署指南

## 运行参数与健康检查

DocPilot 应用镜像基于 Eclipse Temurin 21 JRE，容器内以非 root 用户 `docpilot`（UID 10001）运行，服务端口为 **8080**。容器健康检查调用 `GET /api/health`，每 **30秒** 检查一次，单次超时 **5秒**，连续 **3次** 失败会被判定为 unhealthy。容器内存上限建议设置为 **2GB**。

## 编排组件与数据卷

`docker-compose.yml` 启动 PostgreSQL 16（含 pgvector）、Redis 7 和 RabbitMQ 3.13-management 三个依赖服务。用户上传的文件必须挂载到宿主机持久卷 `/app/data/uploads`，否则应用容器重建后文件会丢失。数据库结构迁移由 Flyway 在应用启动时自动执行，无需人工逐个运行 SQL。

## 构建与启动验证

发布镜像前执行 `mvn -q -DskipTests package` 和 `docker compose build --no-cache`。启动命令为 `docker compose up -d`。启动后通过 `docker compose ps` 确认四个服务均为 healthy，再访问 `/api/health` 验证返回状态为 `UP`，最后用测试账号调用登录接口确认应用可用。
