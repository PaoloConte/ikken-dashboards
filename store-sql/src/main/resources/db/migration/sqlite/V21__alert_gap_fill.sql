-- Gap filling of alert conditions (contract 09 §3, owner 2026-10-21). gap_fill is none, last_value or static;
-- gap_fill_value is the static fill. recent_buckets holds, for each signal, the buckets a last_value fill may carry
-- into the next evaluation: a JSON object of bucket start (epoch milliseconds) to value.
ALTER TABLE alert_conditions ADD COLUMN gap_fill TEXT NOT NULL DEFAULT 'none';
ALTER TABLE alert_conditions ADD COLUMN gap_fill_value DOUBLE PRECISION;
ALTER TABLE alert_signal_states ADD COLUMN recent_buckets TEXT;
