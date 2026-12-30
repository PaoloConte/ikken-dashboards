-- The PostgreSQL store starts at the schema SQLite reached with V16 (ADR 0026), so a later change is one version number
-- on both: V17 here and V17 in ../sqlite. Drafted from the Exposed tables, then reviewed; the comments of the SQLite
-- scripts say what the columns mean. Timestamps (*_at) are UTC epoch milliseconds, as on SQLite.

CREATE TABLE users (
    id               TEXT    PRIMARY KEY,
    email            TEXT    NOT NULL,
    display_name     TEXT    NOT NULL,
    password_hash    TEXT    NOT NULL,
    "role"           TEXT    NOT NULL,
    disabled         BOOLEAN NOT NULL,
    timezone         TEXT,
    theme            TEXT,
    "language"       TEXT,
    filters_position TEXT,
    created_at       BIGINT  NOT NULL,
    updated_at       BIGINT  NOT NULL
);
ALTER TABLE users ADD CONSTRAINT users_email_unique UNIQUE (email);

CREATE TABLE sessions (
    id_hash      TEXT   PRIMARY KEY,
    user_id      TEXT   NOT NULL,
    created_at   BIGINT NOT NULL,
    last_seen_at BIGINT NOT NULL,
    expires_at   BIGINT NOT NULL,
    CONSTRAINT fk_sessions_user_id__id FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT ON UPDATE RESTRICT
);
CREATE INDEX sessions_user_id ON sessions (user_id);

CREATE TABLE api_tokens (
    id           TEXT   PRIMARY KEY,
    user_id      TEXT   NOT NULL,
    "name"       TEXT   NOT NULL,
    token_hash   TEXT   NOT NULL,
    token_prefix TEXT   NOT NULL,
    created_at   BIGINT NOT NULL,
    last_used_at BIGINT,
    expires_at   BIGINT,
    revoked_at   BIGINT,
    CONSTRAINT fk_api_tokens_user_id__id FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT ON UPDATE RESTRICT
);
CREATE INDEX api_tokens_user_id ON api_tokens (user_id);
ALTER TABLE api_tokens ADD CONSTRAINT api_tokens_token_hash_unique UNIQUE (token_hash);

-- secret is encrypted with the master key (ADR 0016).
CREATE TABLE connections (
    id                 TEXT   PRIMARY KEY,
    "name"             TEXT   NOT NULL,
    slug               TEXT   NOT NULL,
    "type"             TEXT   NOT NULL,
    settings           TEXT   NOT NULL,
    secret             TEXT   NOT NULL,
    read_only_user_sql TEXT,
    guard_limits_sql   TEXT,
    created_at         BIGINT NOT NULL,
    updated_at         BIGINT NOT NULL,
    knowledge          TEXT
);
ALTER TABLE connections ADD CONSTRAINT connections_name_unique UNIQUE ("name");
ALTER TABLE connections ADD CONSTRAINT connections_slug_unique UNIQUE (slug);

CREATE TABLE folders (
    id         TEXT   PRIMARY KEY,
    "name"     TEXT   NOT NULL,
    created_at BIGINT NOT NULL
);
ALTER TABLE folders ADD CONSTRAINT folders_name_unique UNIQUE ("name");

CREATE TABLE dashboards (
    id              TEXT   PRIMARY KEY,
    folder_id       TEXT,
    title           TEXT   NOT NULL,
    current_version INT    NOT NULL,
    created_by      TEXT   NOT NULL,
    created_at      BIGINT NOT NULL,
    deleted_at      BIGINT,
    deleted_by      TEXT,
    CONSTRAINT fk_dashboards_folder_id__id FOREIGN KEY (folder_id) REFERENCES folders (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_dashboards_created_by__id FOREIGN KEY (created_by) REFERENCES users (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_dashboards_deleted_by__id FOREIGN KEY (deleted_by) REFERENCES users (id) ON DELETE RESTRICT ON UPDATE RESTRICT
);
CREATE INDEX dashboards_folder_id ON dashboards (folder_id);

CREATE TABLE dashboard_versions (
    dashboard_id  TEXT,
    "version"     INT,
    "document"    TEXT   NOT NULL,
    author_id     TEXT   NOT NULL,
    created_at    BIGINT NOT NULL,
    "source"      TEXT   NOT NULL,
    message       TEXT,
    restored_from INT,
    CONSTRAINT pk_dashboard_versions PRIMARY KEY (dashboard_id, "version"),
    CONSTRAINT fk_dashboard_versions_dashboard_id__id FOREIGN KEY (dashboard_id) REFERENCES dashboards (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_dashboard_versions_author_id__id FOREIGN KEY (author_id) REFERENCES users (id) ON DELETE RESTRICT ON UPDATE RESTRICT
);

CREATE TABLE dashboard_views (
    user_id      TEXT,
    dashboard_id TEXT,
    viewed_at    BIGINT NOT NULL,
    CONSTRAINT pk_dashboard_views PRIMARY KEY (user_id, dashboard_id),
    CONSTRAINT fk_dashboard_views_user_id__id FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_dashboard_views_dashboard_id__id FOREIGN KEY (dashboard_id) REFERENCES dashboards (id) ON DELETE RESTRICT ON UPDATE RESTRICT
);

-- connection_id is not a foreign key: deleting a connection leaves its saved queries in place (contract 01).
CREATE TABLE saved_queries (
    id            TEXT   PRIMARY KEY,
    owner_id      TEXT   NOT NULL,
    "name"        TEXT   NOT NULL,
    connection_id TEXT   NOT NULL,
    "sql"         TEXT   NOT NULL,
    variables     TEXT   NOT NULL,
    time_range    TEXT   NOT NULL,
    shown         TEXT   NOT NULL,
    table_view    TEXT   NOT NULL,
    chart_view    TEXT,
    created_at    BIGINT NOT NULL,
    updated_at    BIGINT NOT NULL,
    CONSTRAINT fk_saved_queries_owner_id__id FOREIGN KEY (owner_id) REFERENCES users (id) ON DELETE RESTRICT ON UPDATE RESTRICT
);
ALTER TABLE saved_queries ADD CONSTRAINT saved_queries_owner_id_name_unique UNIQUE (owner_id, "name");

CREATE TABLE oauth_authorization_requests (
    id             TEXT   PRIMARY KEY,
    client_id      TEXT   NOT NULL,
    client_name    TEXT   NOT NULL,
    redirect_uri   TEXT   NOT NULL,
    "state"        TEXT,
    code_challenge TEXT   NOT NULL,
    resource       TEXT   NOT NULL,
    scope          TEXT   NOT NULL,
    created_at     BIGINT NOT NULL,
    expires_at     BIGINT NOT NULL
);

CREATE TABLE oauth_codes (
    code_hash      TEXT   PRIMARY KEY,
    user_id        TEXT   NOT NULL,
    client_id      TEXT   NOT NULL,
    client_name    TEXT   NOT NULL,
    redirect_uri   TEXT   NOT NULL,
    code_challenge TEXT   NOT NULL,
    resource       TEXT   NOT NULL,
    scope          TEXT   NOT NULL,
    created_at     BIGINT NOT NULL,
    expires_at     BIGINT NOT NULL,
    used_grant_id  TEXT,
    CONSTRAINT fk_oauth_codes_user_id__id FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT ON UPDATE RESTRICT
);

CREATE TABLE oauth_grants (
    id           TEXT   PRIMARY KEY,
    user_id      TEXT   NOT NULL,
    client_id    TEXT   NOT NULL,
    client_name  TEXT   NOT NULL,
    resource     TEXT   NOT NULL,
    scope        TEXT   NOT NULL,
    created_at   BIGINT NOT NULL,
    last_used_at BIGINT,
    revoked_at   BIGINT,
    CONSTRAINT fk_oauth_grants_user_id__id FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT ON UPDATE RESTRICT
);
CREATE INDEX oauth_grants_user_id ON oauth_grants (user_id);

CREATE TABLE oauth_tokens (
    token_hash TEXT   PRIMARY KEY,
    grant_id   TEXT   NOT NULL,
    kind       TEXT   NOT NULL,
    created_at BIGINT NOT NULL,
    expires_at BIGINT NOT NULL,
    used_at    BIGINT,
    CONSTRAINT fk_oauth_tokens_grant_id__id FOREIGN KEY (grant_id) REFERENCES oauth_grants (id) ON DELETE RESTRICT ON UPDATE RESTRICT
);
CREATE INDEX oauth_tokens_grant_id ON oauth_tokens (grant_id);

-- One row, id 'instance'; api_key is encrypted with the master key (ADR 0016).
CREATE TABLE ai_settings (
    id             TEXT    PRIMARY KEY,
    provider       TEXT    NOT NULL,
    base_url       TEXT,
    api_key        TEXT,
    model          TEXT    NOT NULL,
    fallback_model TEXT,
    enabled        BOOLEAN NOT NULL,
    knowledge      TEXT    NOT NULL,
    updated_at     BIGINT  NOT NULL
);

-- One row, id 'instance'; password is encrypted with the master key (ADR 0016).
CREATE TABLE mail_settings (
    id           TEXT    PRIMARY KEY,
    provider     TEXT    NOT NULL,
    host         TEXT    NOT NULL,
    port         INT     NOT NULL,
    "security"   TEXT    NOT NULL,
    username     TEXT,
    "password"   TEXT,
    from_address TEXT    NOT NULL,
    from_name    TEXT,
    enabled      BOOLEAN NOT NULL,
    updated_at   BIGINT  NOT NULL
);

CREATE TABLE invitations (
    id           TEXT    PRIMARY KEY,
    email        TEXT    NOT NULL,
    display_name TEXT    NOT NULL,
    "role"       TEXT    NOT NULL,
    "language"   TEXT    NOT NULL,
    token_hash   TEXT    NOT NULL,
    invited_by   TEXT    NOT NULL,
    created_at   BIGINT  NOT NULL,
    expires_at   BIGINT  NOT NULL,
    sent         BOOLEAN NOT NULL,
    CONSTRAINT fk_invitations_invited_by__id FOREIGN KEY (invited_by) REFERENCES users (id) ON DELETE RESTRICT ON UPDATE RESTRICT
);
ALTER TABLE invitations ADD CONSTRAINT invitations_email_unique UNIQUE (email);
ALTER TABLE invitations ADD CONSTRAINT invitations_token_hash_unique UNIQUE (token_hash);

-- connection is not a foreign key: it holds a connection id or a slug (ADR 0024). default_select is a JSON array.
CREATE TABLE sources (
    id               TEXT    PRIMARY KEY,
    "name"           TEXT    NOT NULL,
    slug             TEXT    NOT NULL,
    "connection"     TEXT    NOT NULL,
    data_type        TEXT    NOT NULL,
    "schema_name"    TEXT    NOT NULL,
    "table_name"     TEXT    NOT NULL,
    timestamp_column TEXT    NOT NULL,
    default_select   TEXT    NOT NULL,
    body_column      TEXT,
    severity_column  TEXT,
    service_column   TEXT,
    is_default       BOOLEAN DEFAULT FALSE NOT NULL,
    created_at       BIGINT  NOT NULL,
    updated_at       BIGINT  NOT NULL
);
ALTER TABLE sources ADD CONSTRAINT sources_name_unique UNIQUE ("name");
ALTER TABLE sources ADD CONSTRAINT sources_slug_unique UNIQUE (slug);
CREATE INDEX sources_connection ON sources ("connection");
