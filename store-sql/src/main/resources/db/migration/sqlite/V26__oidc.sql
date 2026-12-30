-- Sign-in through an OpenID Connect provider (ADR 0035, contract 01 §2). A user without a password keeps the empty text
-- in users.password_hash: the column cannot lose NOT NULL on SQLite without rebuilding a table eleven others refer to.
-- refresh_token is encrypted with the master key. A login request lives for ten minutes; state_hash is the SHA-256 of
-- the state sent to the provider.
ALTER TABLE sessions ADD COLUMN via_oidc INTEGER NOT NULL DEFAULT 0;

CREATE TABLE user_identities (
    issuer           TEXT   NOT NULL,
    subject          TEXT   NOT NULL,
    user_id          TEXT   NOT NULL,
    refresh_token    TEXT,
    last_verified_at BIGINT NOT NULL,
    failing_since    BIGINT,
    created_at       BIGINT NOT NULL,
    CONSTRAINT pk_user_identities PRIMARY KEY (issuer, subject),
    CONSTRAINT fk_user_identities_user_id__id FOREIGN KEY (user_id) REFERENCES users (id)
);
CREATE UNIQUE INDEX user_identities_issuer_user_id_unique ON user_identities (issuer, user_id);

CREATE TABLE oidc_login_requests (
    state_hash    TEXT    NOT NULL PRIMARY KEY,
    nonce         TEXT    NOT NULL,
    code_verifier TEXT    NOT NULL,
    return_path   TEXT,
    popup         BOOLEAN NOT NULL,
    consent_asked BOOLEAN NOT NULL,
    expires_at    BIGINT  NOT NULL
);
CREATE INDEX oidc_login_requests_expires_at ON oidc_login_requests (expires_at);
