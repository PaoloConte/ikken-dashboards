-- A saved query keeps its time range, and the settings of both result views whichever is showing: shown is 'table'
-- or 'chart'; table_view and chart_view are JSON views of contract 02 (chart_view NULL until a chart was made).
-- Rows from before get the range every Explore session started with, and their one view under its kind.
ALTER TABLE saved_queries ADD COLUMN time_range TEXT NOT NULL DEFAULT '{"last":"7d"}';
ALTER TABLE saved_queries ADD COLUMN shown TEXT NOT NULL DEFAULT 'table';
ALTER TABLE saved_queries ADD COLUMN table_view TEXT NOT NULL DEFAULT '{"type":"table"}';
ALTER TABLE saved_queries ADD COLUMN chart_view TEXT;
UPDATE saved_queries SET table_view = view WHERE json_extract(view, '$.type') = 'table';
UPDATE saved_queries SET shown = 'chart', chart_view = view WHERE json_extract(view, '$.type') <> 'table';
ALTER TABLE saved_queries DROP COLUMN view;
