-- The tabs of a dashboard's current document, `[{"id":…,"title":…}]` in its order, copied at every save as the title
-- is: what the dashboard search finds by tab without reading the documents (contract 01 §2).
ALTER TABLE dashboards ADD COLUMN tabs TEXT NOT NULL DEFAULT '[]';

UPDATE dashboards SET tabs = (
    SELECT json_group_array(json_object('id', json_extract(t.value, '$.id'), 'title', json_extract(t.value, '$.title')) ORDER BY t.key)
    FROM dashboard_versions v, json_each(v.document, '$.tabs') t
    WHERE v.dashboard_id = dashboards.id AND v.version = dashboards.current_version
);
