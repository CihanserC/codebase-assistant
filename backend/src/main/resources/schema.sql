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
-- The commit that was indexed (links to the hosted file point at it), files left out by the max-files limit, and when
-- the code graph was last built (a graph rebuild does not change indexed_at)
ALTER TABLE repo_source ADD COLUMN IF NOT EXISTS commit_sha TEXT;
ALTER TABLE repo_source ADD COLUMN IF NOT EXISTS skipped_files INT NOT NULL DEFAULT 0;
ALTER TABLE repo_source ADD COLUMN IF NOT EXISTS graph_built_at TIMESTAMPTZ;
-- The indexing run whose chunks are live; the chunks of other runs (an interrupted or failed re-index) are removed
ALTER TABLE repo_source ADD COLUMN IF NOT EXISTS index_run TEXT;

-- What a repository is made of (languages, frameworks, entry points, endpoints, data model), as JSON; built from the
-- files while indexing or rebuilding the graph
CREATE TABLE IF NOT EXISTS repo_overview (
    source_id BIGINT      PRIMARY KEY REFERENCES repo_source (id) ON DELETE CASCADE,
    data      JSONB       NOT NULL,
    built_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Architecture rules a repository's owner wrote (YAML, see RuleSet); without a row the defaults apply
CREATE TABLE IF NOT EXISTS architecture_rules (
    source_id  BIGINT      PRIMARY KEY REFERENCES repo_source (id) ON DELETE CASCADE,
    rules      TEXT        NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- The call graph (Java): methods, including those a repository type inherits from a library (declared = false),
-- the calls between them, and which method overrides or implements which
CREATE TABLE IF NOT EXISTS code_method (
    source_id  BIGINT  NOT NULL REFERENCES repo_source (id) ON DELETE CASCADE,
    id         TEXT    NOT NULL,
    type_fqn   TEXT    NOT NULL,
    name       TEXT    NOT NULL,
    signature  TEXT    NOT NULL,
    path       TEXT    NOT NULL,
    start_line INT     NOT NULL,
    end_line   INT     NOT NULL,
    declared   BOOLEAN NOT NULL,
    is_test    BOOLEAN NOT NULL,
    PRIMARY KEY (source_id, id)
);
CREATE TABLE IF NOT EXISTS code_call (
    source_id BIGINT NOT NULL REFERENCES repo_source (id) ON DELETE CASCADE,
    caller    TEXT   NOT NULL,
    callee    TEXT   NOT NULL,
    line      INT    NOT NULL,
    count     INT    NOT NULL,
    PRIMARY KEY (source_id, caller, callee)
);
-- HTTP requests a test sends to the application (MockMvc and the like); they tie it to an endpoint
CREATE TABLE IF NOT EXISTS code_request (
    source_id BIGINT NOT NULL REFERENCES repo_source (id) ON DELETE CASCADE,
    caller    TEXT   NOT NULL,
    method    TEXT   NOT NULL,
    path      TEXT   NOT NULL,
    line      INT    NOT NULL
);
CREATE INDEX IF NOT EXISTS code_request_source ON code_request (source_id);
CREATE TABLE IF NOT EXISTS code_override (
    source_id  BIGINT NOT NULL REFERENCES repo_source (id) ON DELETE CASCADE,
    method     TEXT   NOT NULL,
    overridden TEXT   NOT NULL,
    PRIMARY KEY (source_id, method, overridden)
);

-- Hotspots (often changed and complex code) from the Git history, read when asked for, as JSON
CREATE TABLE IF NOT EXISTS repo_hotspots (
    source_id BIGINT      PRIMARY KEY REFERENCES repo_source (id) ON DELETE CASCADE,
    data      JSONB       NOT NULL,
    built_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Summaries a model wrote of each package (and, under the name '*', of the whole repository). input_hash is a hash
-- of what the model was given, so a summary is written again only when its package changed.
CREATE TABLE IF NOT EXISTS package_summary (
    source_id    BIGINT      NOT NULL REFERENCES repo_source (id) ON DELETE CASCADE,
    package_name TEXT        NOT NULL,
    input_hash   TEXT        NOT NULL,
    summary      TEXT        NOT NULL,
    model        TEXT        NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (source_id, package_name)
);

-- A branch or tag to index (null: the repository's default branch), and the access token for a private repository.
-- The token is never returned by the API; the same URL on another branch or tag is another source.
ALTER TABLE repo_source ADD COLUMN IF NOT EXISTS ref TEXT;
ALTER TABLE repo_source ADD COLUMN IF NOT EXISTS access_token TEXT;
ALTER TABLE repo_source DROP CONSTRAINT IF EXISTS repo_source_location_key;
CREATE UNIQUE INDEX IF NOT EXISTS repo_source_location_ref ON repo_source (location, COALESCE(ref, ''));
