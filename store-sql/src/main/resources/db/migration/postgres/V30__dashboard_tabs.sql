-- The tabs of a dashboard's current document, `[{"id":…,"title":…}]` in its order, copied at every save as the title
-- is: what the dashboard search finds by tab without reading the documents (contract 01 §2).
ALTER TABLE dashboards ADD COLUMN tabs TEXT NOT NULL DEFAULT '[]';

UPDATE dashboards SET tabs = (
    SELECT COALESCE(jsonb_agg(jsonb_build_object('id', t.tab ->> 'id', 'title', t.tab ->> 'title') ORDER BY t.position), '[]'::jsonb)::text
    FROM dashboard_versions v, jsonb_array_elements(v.document::jsonb -> 'tabs') WITH ORDINALITY AS t(tab, position)
    WHERE v.dashboard_id = dashboards.id AND v.version = dashboards.current_version
);

-- The default only filled the existing rows: every insert writes the tabs, as Exposed declares the column.
ALTER TABLE dashboards ALTER COLUMN tabs DROP DEFAULT;
