-- Repositories / folders that have been indexed.
-- The chunks themselves live in the "vector_store" table created by Spring AI.
CREATE TABLE IF NOT EXISTS repo_source (
    id          BIGSERIAL PRIMARY KEY,
    name        TEXT        NOT NULL,
    location    TEXT        NOT NULL UNIQUE,
    status      TEXT        NOT NULL,
    file_count  INT         NOT NULL DEFAULT 0,
    chunk_count INT         NOT NULL DEFAULT 0,
    error       TEXT,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    indexed_at  TIMESTAMPTZ
);
