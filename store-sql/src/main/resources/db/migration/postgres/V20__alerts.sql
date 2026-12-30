-- Alerts (ADR 0027, contract 09 §1). Timestamps (*_at, failing_since) are UTC epoch milliseconds. A policy, a
-- condition or a destination is named by issues, events and notifications as a plain column, not a foreign key:
-- deleting one keeps the history that names it.

-- settings is JSON (the recipients, or the Slack channel); secret, the Slack bot token, is encrypted with the master
-- key (ADR 0016).
CREATE TABLE alert_destinations (
    id         TEXT   PRIMARY KEY,
    "name"     TEXT   NOT NULL,
    kind       TEXT   NOT NULL,
    settings   TEXT   NOT NULL,
    secret     TEXT,
    created_at BIGINT NOT NULL,
    updated_at BIGINT NOT NULL
);
ALTER TABLE alert_destinations ADD CONSTRAINT alert_destinations_name_unique UNIQUE ("name");

CREATE TABLE alert_policies (
    id                TEXT    PRIMARY KEY,
    "name"            TEXT    NOT NULL,
    grouping          TEXT    NOT NULL,
    close_on_recovery BOOLEAN NOT NULL,
    max_age_seconds   INT,
    enabled           BOOLEAN NOT NULL,
    created_at        BIGINT  NOT NULL,
    updated_at        BIGINT  NOT NULL
);
ALTER TABLE alert_policies ADD CONSTRAINT alert_policies_name_unique UNIQUE ("name");

CREATE TABLE alert_policy_destinations (
    policy_id      TEXT NOT NULL,
    destination_id TEXT NOT NULL,
    CONSTRAINT pk_alert_policy_destinations PRIMARY KEY (policy_id, destination_id),
    CONSTRAINT fk_alert_policy_destinations_policy_id__id FOREIGN KEY (policy_id) REFERENCES alert_policies (id) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT fk_alert_policy_destinations_destination_id__id FOREIGN KEY (destination_id) REFERENCES alert_destinations (id) ON DELETE RESTRICT ON UPDATE RESTRICT
);
CREATE INDEX alert_policy_destinations_destination_id ON alert_policy_destinations (destination_id);

-- connection holds a connection id or slug, as for saved queries and sources; group_columns is a JSON list.
-- failing_since and failure are set while its evaluation fails (contract 09 §4).
CREATE TABLE alert_conditions (
    id                TEXT             PRIMARY KEY,
    policy_id         TEXT             NOT NULL,
    "name"            TEXT             NOT NULL,
    enabled           BOOLEAN          NOT NULL,
    connection        TEXT             NOT NULL,
    "sql"           TEXT             NOT NULL,
    time_column       TEXT             NOT NULL,
    value_column      TEXT             NOT NULL,
    group_columns     TEXT             NOT NULL,
    window_seconds    INT              NOT NULL,
    "operator"        TEXT             NOT NULL,
    threshold         DOUBLE PRECISION NOT NULL,
    "mode"            TEXT             NOT NULL,
    duration_seconds  INT              NOT NULL,
    no_data           TEXT             NOT NULL,
    interval_seconds  INT              NOT NULL,
    delay_seconds     INT              NOT NULL,
    last_evaluated_at BIGINT,
    failing_since     BIGINT,
    failure           TEXT,
    created_at        BIGINT           NOT NULL,
    updated_at        BIGINT           NOT NULL,
    CONSTRAINT fk_alert_conditions_policy_id__id FOREIGN KEY (policy_id) REFERENCES alert_policies (id) ON DELETE RESTRICT ON UPDATE RESTRICT
);
CREATE INDEX alert_conditions_policy_id ON alert_conditions (policy_id);
CREATE INDEX alert_conditions_connection ON alert_conditions (connection);

-- Whether each signal was breaching at its condition's last evaluation: what no_data = ignore keeps. signal_key is
-- the signal's group values as a JSON object.
CREATE TABLE alert_signal_states (
    condition_id TEXT    NOT NULL,
    signal_key   TEXT    NOT NULL,
    breaching    BOOLEAN NOT NULL,
    updated_at   BIGINT  NOT NULL,
    CONSTRAINT pk_alert_signal_states PRIMARY KEY (condition_id, signal_key),
    CONSTRAINT fk_alert_signal_states_condition_id__id FOREIGN KEY (condition_id) REFERENCES alert_conditions (id) ON DELETE RESTRICT ON UPDATE RESTRICT
);

-- At most one open issue per grouping_key (contract 09 §4), kept so by the service in one transaction.
CREATE TABLE alert_issues (
    id           TEXT   PRIMARY KEY,
    policy_id    TEXT   NOT NULL,
    condition_id TEXT,
    signal_key   TEXT,
    grouping_key TEXT   NOT NULL,
    "state"      TEXT   NOT NULL,
    title        TEXT   NOT NULL,
    opened_at    BIGINT NOT NULL,
    closed_at    BIGINT,
    close_reason TEXT,
    closed_by    TEXT
);
CREATE INDEX alert_issues_policy_id ON alert_issues (policy_id);
CREATE INDEX alert_issues_condition_id ON alert_issues (condition_id);
CREATE INDEX alert_issues_grouping_key_state ON alert_issues (grouping_key, "state");

-- last_value and last_at are null for a signal that breaches by having no data (no_data = open).
CREATE TABLE alert_issue_signals (
    issue_id     TEXT             NOT NULL,
    condition_id TEXT             NOT NULL,
    signal_key   TEXT             NOT NULL,
    last_value   DOUBLE PRECISION,
    last_at      BIGINT,
    CONSTRAINT pk_alert_issue_signals PRIMARY KEY (issue_id, condition_id, signal_key),
    CONSTRAINT fk_alert_issue_signals_issue_id__id FOREIGN KEY (issue_id) REFERENCES alert_issues (id) ON DELETE RESTRICT ON UPDATE RESTRICT
);

-- issue_id is null for an evaluation failing or recovering, which concerns a condition only.
CREATE TABLE alert_issue_events (
    id           TEXT   PRIMARY KEY,
    issue_id     TEXT,
    policy_id    TEXT   NOT NULL,
    kind         TEXT   NOT NULL,
    "at"         BIGINT NOT NULL,
    condition_id TEXT,
    signal_key   TEXT,
    "value"      DOUBLE PRECISION,
    message      TEXT,
    CONSTRAINT fk_alert_issue_events_issue_id__id FOREIGN KEY (issue_id) REFERENCES alert_issues (id) ON DELETE RESTRICT ON UPDATE RESTRICT
);
CREATE INDEX alert_issue_events_issue_id ON alert_issue_events (issue_id);

-- One event to send to one destination (contract 09 §5), written pending in the transaction of the event. The first
-- Slack row sent for an issue and destination holds the root ts; the first email row its Message-ID.
CREATE TABLE alert_notifications (
    id               TEXT   PRIMARY KEY,
    event_id         TEXT   NOT NULL,
    destination_id   TEXT   NOT NULL,
    issue_id         TEXT,
    "status"         TEXT   NOT NULL,
    attempts         INT    NOT NULL,
    error            TEXT,
    slack_channel    TEXT,
    slack_ts         TEXT,
    email_message_id TEXT,
    created_at       BIGINT NOT NULL,
    sent_at          BIGINT,
    CONSTRAINT fk_alert_notifications_event_id__id FOREIGN KEY (event_id) REFERENCES alert_issue_events (id) ON DELETE RESTRICT ON UPDATE RESTRICT
);
CREATE INDEX alert_notifications_event_id ON alert_notifications (event_id);
CREATE INDEX alert_notifications_status ON alert_notifications ("status");
CREATE INDEX alert_notifications_issue_id_destination_id ON alert_notifications (issue_id, destination_id);
