-- settings is the JSON of the non-secret settings; secret is encrypted with the master key (ADR 0016).
CREATE TABLE connections (
    id         TEXT   NOT NULL PRIMARY KEY,
    name       TEXT   NOT NULL,
    type       TEXT   NOT NULL,
    settings   TEXT   NOT NULL,
    secret     TEXT   NOT NULL,
    created_at BIGINT NOT NULL,
    updated_at BIGINT NOT NULL
);
CREATE UNIQUE INDEX connections_name_unique ON connections (name);
