-- Panel snapshots shared by link (ADR 0034, contract 06 §4d). token_hash is the SHA-256 of the token, never the
-- token. The titles are those of the time of sharing; state is the view state (tab, time range, filter values, time
-- zone) as JSON; image is the PNG as uploaded, image_width x image_height pixels as its IHDR says. No revocation: a
-- row lives until expires_at, then the cleanup job deletes it; purging the dashboard deletes its rows.
CREATE TABLE panel_shares (
    token_hash        TEXT   PRIMARY KEY,
    dashboard_id      TEXT   NOT NULL,
    panel_id          TEXT   NOT NULL,
    dashboard_version INT    NOT NULL,
    dashboard_title   TEXT   NOT NULL,
    panel_title       TEXT,
    "state"           TEXT   NOT NULL,
    image             bytea  NOT NULL,
    image_width       INT    NOT NULL,
    image_height      INT    NOT NULL,
    created_by        TEXT   NOT NULL,
    created_at        BIGINT NOT NULL,
    expires_at        BIGINT NOT NULL,
    CONSTRAINT fk_panel_shares_dashboard_id__id FOREIGN KEY (dashboard_id) REFERENCES dashboards (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_panel_shares_created_by__id FOREIGN KEY (created_by) REFERENCES users (id) ON DELETE RESTRICT ON UPDATE RESTRICT
);
CREATE INDEX panel_shares_dashboard_id ON panel_shares (dashboard_id);
CREATE INDEX panel_shares_expires_at ON panel_shares (expires_at);
