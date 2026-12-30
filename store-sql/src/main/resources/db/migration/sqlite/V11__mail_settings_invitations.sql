-- Email settings of the instance (ADR 0023): one row, id 'instance'. password is encrypted with the master key (ADR 0016).
CREATE TABLE mail_settings (
    id           TEXT    NOT NULL PRIMARY KEY,
    provider     TEXT    NOT NULL,
    host         TEXT    NOT NULL,
    port         INT     NOT NULL,
    security     TEXT    NOT NULL,
    username     TEXT,
    password     TEXT,
    from_address TEXT    NOT NULL,
    from_name    TEXT,
    enabled      BOOLEAN NOT NULL,
    updated_at   BIGINT  NOT NULL
);

-- Invitations nobody accepted yet (ADR 0023): accepting deletes the row. At most one per email.
CREATE TABLE invitations (
    id           TEXT    NOT NULL PRIMARY KEY,
    email        TEXT    NOT NULL,
    display_name TEXT    NOT NULL,
    role         TEXT    NOT NULL,
    language     TEXT    NOT NULL,
    token_hash   TEXT    NOT NULL,
    invited_by   TEXT    NOT NULL,
    created_at   BIGINT  NOT NULL,
    expires_at   BIGINT  NOT NULL,
    sent         BOOLEAN NOT NULL,
    CONSTRAINT fk_invitations_invited_by__id FOREIGN KEY (invited_by) REFERENCES users (id)
);
CREATE UNIQUE INDEX invitations_email_unique ON invitations (email);
CREATE UNIQUE INDEX invitations_token_hash_unique ON invitations (token_hash);
