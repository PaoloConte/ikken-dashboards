-- One row per user and dashboard they starred (contract 01 §2). A deleted dashboard keeps its rows, left out of the
-- list until it is restored; purging it deletes them.
CREATE TABLE dashboard_favorites (
    user_id      TEXT,
    dashboard_id TEXT,
    CONSTRAINT pk_dashboard_favorites PRIMARY KEY (user_id, dashboard_id),
    CONSTRAINT fk_dashboard_favorites_user_id__id FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_dashboard_favorites_dashboard_id__id FOREIGN KEY (dashboard_id) REFERENCES dashboards (id) ON DELETE RESTRICT ON UPDATE RESTRICT
);
