CREATE EXTENSION IF NOT EXISTS vector;

-- 1. 部门表
CREATE TABLE sys_dept (
    id          BIGSERIAL PRIMARY KEY,
    name        VARCHAR(64) NOT NULL UNIQUE,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- 2. 用户表
CREATE TABLE sys_user (
    id          BIGSERIAL PRIMARY KEY,
    username    VARCHAR(64) NOT NULL UNIQUE,
    password    VARCHAR(128) NOT NULL,
    role        VARCHAR(20) NOT NULL, -- ADMIN / EDITOR / USER
    dept_id     BIGINT NOT NULL REFERENCES sys_dept(id),
    enabled     BOOLEAN NOT NULL DEFAULT TRUE,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- 3. 知识库表
CREATE TABLE knowledge_base (
    id           BIGSERIAL PRIMARY KEY,
    name         VARCHAR(128) NOT NULL,
    description  TEXT,
    visibility   VARCHAR(20) NOT NULL, -- PUBLIC / DEPT / PRIVATE
    dept_id      BIGINT REFERENCES sys_dept(id),
    owner_id     BIGINT NOT NULL REFERENCES sys_user(id),
    cache_ver    INT NOT NULL DEFAULT 1, -- 文档变更时自增，用于逻辑失效热点问答缓存
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- 4. 文档元数据与摄取状态表
CREATE TABLE document (
    id           BIGSERIAL PRIMARY KEY,
    kb_id        BIGINT NOT NULL REFERENCES knowledge_base(id) ON DELETE CASCADE,
    title        VARCHAR(255) NOT NULL,
    file_type    VARCHAR(16) NOT NULL,   -- MD / TXT / PDF
    file_path    VARCHAR(512) NOT NULL,
    file_size    BIGINT NOT NULL,
    content_hash CHAR(64) NOT NULL,      -- SHA-256 去重
    status       VARCHAR(20) NOT NULL,   -- PENDING / PARSING / INDEXING / READY / FAILED
    chunk_count  INT NOT NULL DEFAULT 0,
    retry_count  INT NOT NULL DEFAULT 0,
    error_msg    TEXT,
    uploaded_by  BIGINT NOT NULL REFERENCES sys_user(id),
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uk_doc_kb_hash UNIQUE (kb_id, content_hash)
);

-- 5. 文档切片与向量表 (默认 1024 维，适配 bge-m3 / text-embedding-v3)
CREATE TABLE document_chunk (
    id            BIGSERIAL PRIMARY KEY,
    kb_id         BIGINT NOT NULL REFERENCES knowledge_base(id) ON DELETE CASCADE,
    document_id   BIGINT NOT NULL REFERENCES document(id) ON DELETE CASCADE,
    chunk_index   INT NOT NULL,
    section_path  VARCHAR(255),
    content       TEXT NOT NULL,
    token_count   INT NOT NULL DEFAULT 0,
    embedding     vector(1024) NOT NULL,
    tsv           tsvector GENERATED ALWAYS AS (to_tsvector('simple', content)) STORED,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_chunk_embedding_hnsw
    ON document_chunk USING hnsw (embedding vector_cosine_ops);

CREATE INDEX idx_chunk_tsv_gin
    ON document_chunk USING gin (tsv);

CREATE INDEX idx_chunk_kb_doc
    ON document_chunk (kb_id, document_id);

-- 6. 问答审计与成本日志表
CREATE TABLE chat_audit_log (
    id                        BIGSERIAL PRIMARY KEY,
    session_id                VARCHAR(64) NOT NULL,
    user_id                   BIGINT NOT NULL,
    kb_ids                    BIGINT[] NOT NULL,
    question                  TEXT NOT NULL,
    answer                    TEXT,
    cited_chunk_ids           BIGINT[],
    invalid_citations_removed INT NOT NULL DEFAULT 0,
    refused                   BOOLEAN NOT NULL DEFAULT FALSE,
    cache_hit                 BOOLEAN NOT NULL DEFAULT FALSE,
    top_similarity            REAL,
    latency_ms                INT NOT NULL,
    prompt_tokens             INT DEFAULT 0,
    comp_tokens               INT DEFAULT 0,
    created_at                TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
