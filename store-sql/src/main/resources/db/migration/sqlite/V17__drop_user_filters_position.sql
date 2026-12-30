-- Where the filter bar of a dashboard sits is now the dashboard's own setting (`filters_position` of the document,
-- contract 02 §1), no longer a preference of the reader's, so V16's column goes.
ALTER TABLE users DROP COLUMN filters_position;
