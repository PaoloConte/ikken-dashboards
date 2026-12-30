-- ConnectionReport.read_only_user_sql of the test run by the last save; NULL when the database user cannot write.
ALTER TABLE connections ADD COLUMN read_only_user_sql TEXT;
