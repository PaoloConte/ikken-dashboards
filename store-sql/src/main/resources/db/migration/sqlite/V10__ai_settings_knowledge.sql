-- AI settings of the instance (ADR 0021): one row, id 'instance'. api_key is encrypted with the master key (ADR 0016).
CREATE TABLE ai_settings (
    id         TEXT    NOT NULL PRIMARY KEY,
    provider   TEXT    NOT NULL,
    base_url   TEXT,
    api_key    TEXT,
    model      TEXT    NOT NULL,
    enabled    BOOLEAN NOT NULL,
    knowledge  TEXT    NOT NULL,
    updated_at BIGINT  NOT NULL
);
-- Domain knowledge about the database of a connection, markdown; NULL when there is none.
ALTER TABLE connections ADD COLUMN knowledge TEXT;
