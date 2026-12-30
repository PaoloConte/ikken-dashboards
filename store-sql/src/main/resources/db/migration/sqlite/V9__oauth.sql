-- MCP OAuth (ADR 0020, milestone M12). Timestamps (*_at) are UTC epoch milliseconds; codes and tokens are stored hashed.
CREATE TABLE oauth_authorization_requests (
    id             TEXT   NOT NULL PRIMARY KEY,
    client_id      TEXT   NOT NULL,
    client_name    TEXT   NOT NULL,
    redirect_uri   TEXT   NOT NULL,
    state          TEXT,
    code_challenge TEXT   NOT NULL,
    resource       TEXT   NOT NULL,
    scope          TEXT   NOT NULL,
    created_at     BIGINT NOT NULL,
    expires_at     BIGINT NOT NULL
);

-- used_grant_id is not a foreign key: it is set by the first exchange even when that one creates no grant.
CREATE TABLE oauth_codes (
    code_hash      TEXT   NOT NULL PRIMARY KEY,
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
    CONSTRAINT fk_oauth_codes_user_id__id FOREIGN KEY (user_id) REFERENCES users (id)
);

CREATE TABLE oauth_grants (
    id           TEXT   NOT NULL PRIMARY KEY,
    user_id      TEXT   NOT NULL,
    client_id    TEXT   NOT NULL,
    client_name  TEXT   NOT NULL,
    resource     TEXT   NOT NULL,
    scope        TEXT   NOT NULL,
    created_at   BIGINT NOT NULL,
    last_used_at BIGINT,
    revoked_at   BIGINT,
    CONSTRAINT fk_oauth_grants_user_id__id FOREIGN KEY (user_id) REFERENCES users (id)
);
CREATE INDEX oauth_grants_user_id ON oauth_grants (user_id);

CREATE TABLE oauth_tokens (
    token_hash TEXT   NOT NULL PRIMARY KEY,
    grant_id   TEXT   NOT NULL,
    kind       TEXT   NOT NULL,
    created_at BIGINT NOT NULL,
    expires_at BIGINT NOT NULL,
    used_at    BIGINT,
    CONSTRAINT fk_oauth_tokens_grant_id__id FOREIGN KEY (grant_id) REFERENCES oauth_grants (id)
);
CREATE INDEX oauth_tokens_grant_id ON oauth_tokens (grant_id);
