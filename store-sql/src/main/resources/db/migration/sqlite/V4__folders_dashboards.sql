CREATE TABLE folders (
    id         TEXT   NOT NULL PRIMARY KEY,
    name       TEXT   NOT NULL,
    created_at BIGINT NOT NULL
);
CREATE UNIQUE INDEX folders_name_unique ON folders (name);

-- title is copied from the current document for listing; current_version only grows.
CREATE TABLE dashboards (
    id              TEXT   NOT NULL PRIMARY KEY,
    folder_id       TEXT,
    title           TEXT   NOT NULL,
    current_version INT    NOT NULL,
    created_by      TEXT   NOT NULL,
    created_at      BIGINT NOT NULL,
    deleted_at      BIGINT,
    deleted_by      TEXT,
    CONSTRAINT fk_dashboards_folder_id__id FOREIGN KEY (folder_id) REFERENCES folders (id),
    CONSTRAINT fk_dashboards_created_by__id FOREIGN KEY (created_by) REFERENCES users (id),
    CONSTRAINT fk_dashboards_deleted_by__id FOREIGN KEY (deleted_by) REFERENCES users (id)
);
CREATE INDEX dashboards_folder_id ON dashboards (folder_id);

-- Immutable rows; document is the canonical JSON of contract 02.
CREATE TABLE dashboard_versions (
    dashboard_id  TEXT   NOT NULL,
    version       INT    NOT NULL,
    document      TEXT   NOT NULL,
    author_id     TEXT   NOT NULL,
    created_at    BIGINT NOT NULL,
    source        TEXT   NOT NULL,
    message       TEXT,
    restored_from INT,
    CONSTRAINT pk_dashboard_versions PRIMARY KEY (dashboard_id, version),
    CONSTRAINT fk_dashboard_versions_dashboard_id__id FOREIGN KEY (dashboard_id) REFERENCES dashboards (id),
    CONSTRAINT fk_dashboard_versions_author_id__id FOREIGN KEY (author_id) REFERENCES users (id)
);
