-- ConnectionReport.guard_limits_sql of the test run by the last save; NULL when the guards are complete.
ALTER TABLE connections ADD COLUMN guard_limits_sql TEXT;
