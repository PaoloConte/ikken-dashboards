-- Log tables an admin exposed to the logs page (contract 08 §1). `connection` is not a foreign key: it holds a
-- connection id or a slug (ADR 0024), and deleting a connection leaves its sources in place, as it does saved
-- queries. `schema` and `table` are reserved words in SQLite, hence the column names.
CREATE TABLE sources (
    id               TEXT   NOT NULL PRIMARY KEY,
    name             TEXT   NOT NULL,
    slug             TEXT   NOT NULL,
    connection       TEXT   NOT NULL,
    data_type        TEXT   NOT NULL,
    schema_name      TEXT   NOT NULL,
    table_name       TEXT   NOT NULL,
    timestamp_column TEXT   NOT NULL,
    -- JSON array of column names and expressions.
    default_select   TEXT   NOT NULL,
    body_column      TEXT,
    severity_column  TEXT,
    service_column   TEXT,
    created_at       BIGINT NOT NULL,
    updated_at       BIGINT NOT NULL
);
CREATE UNIQUE INDEX sources_name_unique ON sources (name);
CREATE UNIQUE INDEX sources_slug_unique ON sources (slug);
CREATE INDEX sources_connection ON sources (connection);
