# M20 — An `events` view — built (2026-12-02); the owner's look on the real ClickHouse to come

ADR 0039. Contracts 02 §5.2c, 06, 08 §3e, 11 §1 change with the code, and so do the user docs
(`dashboard-yaml.md`, `dashboards.md`).

Owner's ask (2026-12-02): a Gantt-like panel, time on the x axis and configurable events on the y axis (in their
ClickHouse the values of `message`, but generic), a small vertical line where an event happens, and a click opening the
log popup with every field, provided the primary key is selected. Decided with the owner: the panel names its log
source; raw rows, one per event; lanes from the data.

## Steps
1. **shared**: `EventsView`, `eventsData` (every row kept), `column_not_time`, the structure checks, `ViewType.EVENTS`
   and its conversions.
2. **core / server**: `LogSearchService.rowKeys` and `POST /api/logs/row-keys`, for viewers.
3. **web**: `chart/Events.kt` on an ECharts scatter series per lane; a click resolved from the pointer;
   `viewer/EventDetail.kt` (the row detail on the page, the list of several events); the settings in the panel editor.
4. **mcp**: the type lists, the authoring guide, the schema.
5. **e2e**: an Events tab in the charts lab and a `ChartsTest` case, as a viewer.

## As built
See `docs/STATUS.md`, 2026-12-02.
