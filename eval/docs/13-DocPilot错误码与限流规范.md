# DocPilot 错误码与限流规范

## 1. 统一响应格式

所有 REST 接口（SSE 正常流除外）均返回统一 JSON 结构，包含 `code`、`message` 和 `data` 三个字段。成功时 `code` 为 `0`，失败时 `code` 为五位业务错误码。

## 2. 业务错误码清单

- `40000`（HTTP `400` / `BAD_REQUEST`）：请求参数错误、JSON 格式非法、字段类型不匹配、缺少上传文件，或管理员尝试禁用/降级自己。
- `40100`（HTTP `401` / `UNAUTHORIZED`）：未登录、用户名或密码错误、JWT 已过期、账号已被禁用，或令牌 `token_version` 与服务端不一致导致令牌已被即时吊销。
- `40300`（HTTP `403` / `FORBIDDEN`）：已认证但无对应角色权限，或无权访问目标部门的知识库与文档。
- `40400`（HTTP `404` / `NOT_FOUND`）：请求的部门、用户、知识库或文档不存在。
- `40900`（HTTP `409` / `CONFLICT`）：部门名称重复、用户名已存在、尝试删除仍关联用户或知识库的部门，或修改会导致系统没有启用管理员账号。
- `41300`（HTTP `413` / `PAYLOAD_TOO_LARGE`）：上传文档超过 **20MB** 限制。
- `42900`（HTTP `429` / `TOO_MANY_REQUESTS`）：触发 Redis 固定窗口限流，提示“请求过于频繁，请稍后再试”。
- `50000`（HTTP `500` / `INTERNAL_ERROR`）：服务端未预期内部异常。

## 3. 接口限流规则

DocPilot 通过 `RateLimitFilter` 在 Redis 中基于固定 **60 秒** 时间窗口执行原子 `INCR` 计数限流：

- 登录接口 `POST /api/auth/login`：按客户端 IP（优先取 `X-Forwarded-For` 第一段）限流，默认每分钟 **10 次**，Redis Key 前缀为 `docpilot:rl:login:`。
- 问答接口 `POST /api/chat/stream`：注册在 JWT 认证过滤器之后，优先按已认证用户 ID 限流（未认证回退 IP），默认每分钟 **20 次**，Redis Key 前缀为 `docpilot:rl:chat:`。
- 容错策略：Redis 异常时限流过滤器记录告警日志并降级放行，避免缓存抖动拖垮核心登录与问答入口。
