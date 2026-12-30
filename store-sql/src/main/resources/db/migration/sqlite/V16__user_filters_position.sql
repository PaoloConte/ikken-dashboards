-- Where a person wants the filter bar of a dashboard: top (the default, and what a null means), left or right
-- (contract 07 §3). A preference of theirs, like the theme beside it, not something the dashboard says.
ALTER TABLE users ADD COLUMN filters_position TEXT;
