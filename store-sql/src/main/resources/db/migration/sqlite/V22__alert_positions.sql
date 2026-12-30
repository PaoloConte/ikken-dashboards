-- The order of the rows one decision writes (contract 09 §5): they share their time, and on PostgreSQL rows of equal
-- time come back in no particular order, which could send an issue's second event before its first.
ALTER TABLE alert_issue_events ADD COLUMN position INT NOT NULL DEFAULT 0;
ALTER TABLE alert_notifications ADD COLUMN position INT NOT NULL DEFAULT 0;
