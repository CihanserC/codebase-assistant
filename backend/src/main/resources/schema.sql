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

-- Code graph: the types of a source and the references between them (filled while indexing Java files).
CREATE TABLE IF NOT EXISTS code_node (
    source_id    BIGINT NOT NULL REFERENCES repo_source (id) ON DELETE CASCADE,
    fqn          TEXT   NOT NULL,
    name         TEXT   NOT NULL,
    package_name TEXT   NOT NULL,
    kind         TEXT   NOT NULL,
    path         TEXT   NOT NULL,
    start_line   INT    NOT NULL,
    end_line     INT    NOT NULL,
    method_count INT    NOT NULL DEFAULT 0,
    PRIMARY KEY (source_id, fqn)
);
CREATE INDEX IF NOT EXISTS code_node_package ON code_node (source_id, package_name);
CREATE INDEX IF NOT EXISTS code_node_path ON code_node (source_id, path);

CREATE TABLE IF NOT EXISTS code_edge (
    source_id BIGINT NOT NULL REFERENCES repo_source (id) ON DELETE CASCADE,
    from_fqn  TEXT   NOT NULL,
    to_fqn    TEXT   NOT NULL,
    kind      TEXT   NOT NULL,
    weight    INT    NOT NULL DEFAULT 1,
    PRIMARY KEY (source_id, from_fqn, to_fqn, kind)
);
ALTER TABLE code_node ADD COLUMN IF NOT EXISTS is_test BOOLEAN NOT NULL DEFAULT false;
