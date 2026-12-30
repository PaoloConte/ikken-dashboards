-- One row per user and dashboard: the last time the user opened it ("recently viewed").
CREATE TABLE dashboard_views (
    user_id      TEXT   NOT NULL,
    dashboard_id TEXT   NOT NULL,
    viewed_at    BIGINT NOT NULL,
    CONSTRAINT pk_dashboard_views PRIMARY KEY (user_id, dashboard_id),
    CONSTRAINT fk_dashboard_views_user_id__id FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_dashboard_views_dashboard_id__id FOREIGN KEY (dashboard_id) REFERENCES dashboards (id)
);
