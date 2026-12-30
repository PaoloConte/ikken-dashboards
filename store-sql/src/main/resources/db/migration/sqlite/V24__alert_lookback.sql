-- A sliding window for alert conditions (contract 09 §3, ADR 0032): lookback_seconds is how far back each bucket's
-- value rolls up, rollup is sum, min or max. Both null = no sliding window.
ALTER TABLE alert_conditions ADD COLUMN lookback_seconds INTEGER;
ALTER TABLE alert_conditions ADD COLUMN rollup TEXT;
