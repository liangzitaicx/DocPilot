-- 为用户表增加令牌版本号，用于禁用账号、变更权限或重置密码时即时吊销已签发 JWT
ALTER TABLE sys_user
    ADD COLUMN token_version INT NOT NULL DEFAULT 1;
