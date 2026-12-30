# Authoring Ikken dashboards

A dashboard is one JSON document: tabs → panels on a grid, each panel = one SQL query on one connection + one view
(`line`, `bar`, `donut`, `sankey`, `billboard`, `gauge`, `events`, `table`) or a `text` panel, plus dashboard-wide filters and a default time range. The exact shape is
`document_schema` (returned with this guide). Unknown fields are refused; leave optional fields out (no `null`).
Viewers choose the time range and filter values; your SQL receives them as variables.

## Workflow
1. **Discover**: `get_domain_knowledge` (the admins' notes on terms, metrics and tables), then `list_connections` → `list_schemas` → `list_tables` → `describe_table`. Never guess table or column names.
2. **Query**: try every panel query with `run_query`, using the variables the panel will use. Aggregate in SQL.
3. **Validate** (optional): `validate_dashboard` checks a document without saving and without running queries.
4. **Create**: `create_dashboard` (whole document). Give the returned `url` to the user. A large dashboard is built in
   steps: `create_dashboard` with the first tab, then one `add_tab` per further tab.
5. **Render**: `render_dashboard` runs the panels like the viewer does. Fix every panel with status `error`. With many
   panels pass `sample_rows: 0` (status, columns and row counts only) or render one `tab_id` at a time.
6. **Change**: `get_dashboard` first (on a large dashboard `get_dashboard_outline`, then `get_panel`), then `add_panel` / `update_panel` / `remove_panel` / `set_filters` for small changes or
   `save_dashboard` for the whole document; render again.

## Variables
Written `{{name}}` in SQL and, for every type but `column`, bound as a typed parameter — a placeholder stands for one
value (or one list), never for a keyword or a piece of SQL, and never inside quotes (`'{{x}}'` is an error; write
`{{x}}`). The one exception is a `column` filter, whose chosen value is written into the query as a quoted identifier
(see Filters below). A placeholder inside a SQL comment is ignored. Names match `[a-z][a-z0-9_]*`.

Built-in (reserved names: @@BUILT_INS@@):

| Variable | Type | Value |
|---|---|---|
| `{{from}}`, `{{to}}` | datetime | the selected time range as absolute instants. Convention: `ts >= {{from}} AND ts < {{to}}` (from inclusive, to exclusive) |
| `{{interval_seconds}}` | int | bucket size for time series: the smallest of @@LADDER@@ seconds that gives at most N buckets over the range. N = @@TARGET_POINTS@@ here and in render_dashboard (e.g. 24h → 300, 7d → 3600, 3M → 43200); in the web viewer N follows the panel's width: about one bucket per 2 px for a line chart, one per 10 px for a chart that draws bars (a `bar` view, or a column `y_options` makes bars), so bars get wider buckets. Override per query with `interval` (below) |
| `{{timezone}}` | string | the viewer's IANA time zone, e.g. `Europe/Rome` |

Every filter adds the variable `{{<filter name>}}` with the filter's type (@@VARIABLE_TYPES@@). A variable that is
neither built-in nor a filter of the dashboard is the validation error `unknown_variable`.
The database session runs in UTC: columns without time zone are compared with `{{from}}` / `{{to}}` as UTC.

`time.default.last` accepts exactly: @@PRESETS@@ (`M` = calendar months in the viewer's time zone).
`refresh` accepts: @@REFRESH@@.
`filters_position` accepts: @@FILTER_POSITIONS@@ — where the filter bar sits for everyone reading the dashboard: above
the panels (`top`, the default) or in a column beside them.

## Filters
- **Groups.** `filter_groups` (`id`, `label`, `color` — one of @@PALETTE@@) draws a box with a colored border and a
  header around the filters whose `group` names it; a filter without `group` stands by itself. The filters of one
  group must follow one another in `filters` (else `group_not_contiguous`). Group filters that belong together, e.g.
  the geography ones; with a handful of filters, groups are not needed. `set_filters` takes `filter_groups` too.
- `input: select` needs `options`: either `static` (fixed values) or `query` (SQL returning a `value` column and
  optionally a `label` column; it may use built-ins and filters declared **before** it, which gives dependent filters).
- `input: input` is a free typed input; no `options`, no `multi`.
- `multi: true` (select only) makes the variable a **list**, bound as one array parameter. The syntax differs per dialect:
  - ClickHouse: `plan IN {{plan}}`
  - PostgreSQL: `plan = ANY({{plan}})` — `IN {{plan}}` is not valid PostgreSQL
  An empty selection is an empty list and matches **no rows**; there is no implicit "all". Give multi filters a `default`.
- A single-value filter without `default` starts **unset**: panels using it do not run until the viewer picks a value
  (`render_dashboard` reports them as `unset_variable`; pass `filter_values` to test them).
- **"All" = an optional filter.** With `optional: true` a single-value filter may stay without a value: `{{name}}` is
  then SQL `NULL` and the panels run, so write `({{name}} IS NULL OR column = {{name}})` — or
  `({{name}} IS NULL OR column LIKE {{name}})` for a free text. The viewer sees "All" in a select and an empty input;
  do not invent a magic value such as `%` for "all". Not allowed with `multi`.
- **`type: column` is a column, not a string.** Each option's `value` is the *name of a column*, and `{{metric}}`
  turns into that column in the SQL — written as a quoted identifier, exactly as if you had typed the column there.
  Nothing is bound: it is not a text value, and it never holds the word the viewer picked.
  - Right: `SELECT {{metric}} FROM accounts`, `sum({{metric}})`, `GROUP BY {{dim}}`, `ORDER BY {{sort}} DESC`.
  - Wrong: `WHERE plan = {{metric}}` — that compares the column `plan` with *another column*, not with a word. To let
    the viewer filter rows by a value, use `type: string` (or `int`, …): that one is bound as a value.
  - Wrong: `'{{metric}}'` (a placeholder inside quotes is an error) and `CASE WHEN {{metric}} = 'mrr' …` (there is no
    text to compare — the column itself is there).
  - Every `value` must be a real column of the tables the panels query — check with `describe_table`. One that is not
    fails the query, the database saying the column does not exist.
  - The result column is named after the chosen column (`mrr`, then `churn`), so a view names it with `{{metric}}`
    (see Views), or the SQL aliases it (`{{metric}} AS value`) and the view names `value`.
  - It must be a single `input: select` with a `static` option list (`{ value: amount, label: Amount }`); `multi`,
    `optional` and a `query` options source are not allowed.

## Time series: bucketing with `{{interval_seconds}}`
ClickHouse:
```sql
SELECT toStartOfInterval(ts, INTERVAL {{interval_seconds}} SECOND) AS t, count() AS events
FROM events WHERE ts >= {{from}} AND ts < {{to}}
GROUP BY t ORDER BY t
```
PostgreSQL (14+):
```sql
SELECT date_bin(make_interval(secs => {{interval_seconds}}), ts, timestamptz '2001-01-01') AS t, count(*) AS events
FROM events WHERE ts >= {{from}} AND ts < {{to}}
GROUP BY t ORDER BY t
```
These buckets are aligned in UTC. For calendar days in the viewer's time zone use `toStartOfDay(ts, {{timezone}})`
(ClickHouse) or `date_trunc('day', ts, {{timezone}})` (PostgreSQL).
Return the bucket as a `date` / `datetime` column: the chart then gets a time axis and shows it in the viewer's time zone.
For one series per category return long form — one row per bucket and category — and set `view.series`:
`SELECT t, channel, count() AS signups … GROUP BY t, channel` with `"x": "t", "y": ["signups"], "series": "channel"`.

Override the bucket size of one query when the data or the chart needs it — `query.interval`:
- `{ "fixed_seconds": 600 }`: always ten-minute buckets (use this instead of hard-coding `toStartOfTenMinutes` so the SQL keeps using `{{interval_seconds}}`);
- `{ "min_seconds": 60 }`: never finer than the data, e.g. a table with one row per minute;
- `{ "max_points": 24 }`: few, wide bars. `fixed_seconds` excludes the other two.

A query may have its own time range — `query.time_range`, e.g. `{ "last": "24h" }`, with the presets of
`time.default.last` only (no absolute range). It replaces `{{from}}`, `{{to}}` and `{{interval_seconds}}` for that query only,
and the viewer's time range picker no longer changes it (the panel shows a chip saying so; drag-to-zoom is off on it).
Use it for a panel that must always show a fixed window (e.g. "last 24h" next to a monthly trend) instead of
hard-coding the range in SQL. `render_dashboard` reports the range such a panel ran with in its `own_range`.

## Render connections (type `render`)
A connection of type `render` reads the metrics of a Render account: one schema `render`, one table per metric (`cpu`,
`memory`, `disk_usage`, `disk_capacity`, `http_requests`, `http_latency`, `bandwidth`; `list_tables` and `describe_table` give the columns). Its SQL is
**SQLite** over the points Render returned, not ClickHouse or PostgreSQL.
- **Filter `resource`** in the `WHERE`, as `resource = 'srv-…'` or `resource IN ('srv-…', 'dpg-…')` (a `{{variable}}` works):
  Render answers nothing without one, so a statement without it is refused before any request. An `OR` or an
  expression around it is refused too, and so is anything but one `SELECT` (no `UNION`, subquery or `WITH`: its own
  `WHERE` would not be read). An empty list matches no row and asks Render for nothing. `http_latency` must also filter `quantile` (`AND quantile = 0.99`). The resource
  ids are Render's (`srv-` services, `dpg-` PostgreSQL, `red-` Key Value); ask the user for them, nothing here lists them.
- Bucket with `bucket(time, {{interval_seconds}})`, which returns a time, so the chart gets a time axis; an alert's
  bucket is the same call with its window. `{{from}}` and `{{to}}` become the range asked of Render; without them it
  answers the last hour. A minute with no point is a missing row, not a zero.
```sql
SELECT bucket(time, {{interval_seconds}}) AS t, status_code, sum(value) AS requests
FROM render.http_requests
WHERE resource = 'srv-…' AND time >= {{from}} AND time < {{to}}
GROUP BY 1, 2 ORDER BY 1
```
- Render allows 30 metrics requests a minute for the whole account: prefer few panels asking wide, and no refresh
  faster than the data changes. Metrics older than about 30 days are not there.

## BigQuery connections (type `bigquery`)
GoogleSQL, one schema per dataset of the key's project (another project's table: `` `project.dataset.table` ``).
- `{{from}}` and `{{to}}` are `TIMESTAMP`: write `TIMESTAMP(col)` around a `DATETIME` column. A list variable is used as
  `col IN UNNEST({{v}})`. Bucket with `TIMESTAMP_SECONDS(CAST(FLOOR(UNIX_SECONDS(ts) / {{interval_seconds}}) AS INT64) * {{interval_seconds}})`.
- Only a `SELECT` runs: there is no `EXPLAIN`, `SHOW` or `DESCRIBE`.
- Each query is billed by the bytes it reads: select only the columns needed, filter on the partitioning column
  (`partition_key` in `describe_table`), and do not refresh faster than the data changes. A `LIMIT` does not reduce it.

## Views
- Any field that names a result column — a chart's `x`, `y`, `series`, a donut's `label`, `value`, a sankey's `steps`, `value`, a billboard's or a
  gauge's `values`, `label`, `max_column`, an events view's `time`, `lane`, a table column's `column` — may be a `{{name}}` reference to a `column` filter instead of a literal name. It resolves to the column the
  viewer picked, so `SELECT {{dim}}, count() c … GROUP BY {{dim}}` with `series: "{{dim}}"` regroups on the chosen
  column. The reference must name a declared `column` filter.
- A `column` filter's options may each carry a `format`, which is how that column's values read. Where a view field
  names the filter, the chosen option's format replaces the view's own for that field — the y axis, that table
  column, a donut's slices, a billboard's or gauge's numbers — so `mrr` can be a currency and `churn` a percentage under one filter. Give it to the
  option, not to the view, whenever the choices are measured in different units.
- `line` (options: @@LINE_OPTIONS@@) and `bar` (options: @@BAR_OPTIONS@@): `x` = one result column; `y` = numeric
  result columns (normalized type int or float — cast decimals or strings in SQL if `render_dashboard` reports
  `column_not_numeric`). Without `series` each `y` column is a series (rename with `labels`); with `series` each
  value is a series per `y` column (below). `stacked: true` = stacked bars / stacked areas. `smooth: true` (line only) = curved lines.
  `legend.position`: @@LEGEND_POSITIONS@@. `y_axis`: `label`, `min`, `max`, `format`.
- **Bars and lines together, two y axes**: `y_options` maps a `y` column to
  `{ "type": "line" | "bar", "axis": "left" | "right" }` (defaults: the view's type, left), and `y2_axis` (the fields of
  `y_axis`) is the right axis. E.g. revenue as bars and orders as a line on the right:
  `"type": "bar", "y": ["revenue", "orders"], "y_options": {"orders": {"type": "line", "axis": "right"}}, "y2_axis": {"label": "Orders"}`.
  Use the right axis only for a unit different from the left one's: with the same unit, two scales make unrelated
  series look related — draw them on one axis instead. `stacked` stacks only series of the same type on the same axis; `stacked` in a column's `y_options` entry
  (default the view's) puts that column in the stack or keeps it out — e.g. bars stacked by channel beside rate lines
  that must not add up: view `stacked` false, `{"type": "bar", "axis": "right", "stacked": true}` on the bar columns.
- **A series column over several `y` columns**: each value of `series` is drawn once per `y` column, as that column's
  `y_options` say, all in the value's colour (`colors` maps values); the legend has one entry per value and the
  tooltip groups by value. E.g. orders stacked by supplier on the right beside a margin line per supplier:
  `"type": "line", "y": ["orders", "margin"], "series": "supplier", "y_options": {"orders": {"type": "bar", "axis": "right", "stacked": true}}`.
  The tooltip names a column by its `labels` entry, else by the label of the option its `{{colvar}}` picked.
- `donut` (options: @@DONUT_OPTIONS@@): a ring of slices, no axes. `label` = the result column that names the slices,
  `value` = the numeric one that sizes them; one slice per distinct label in query order, rows with the same label
  added up. Rows whose label or value is null are left out, and so is a slice whose rows add up to a negative
  number — a ring cannot show it. The middle of the ring shows
  the total of the slices drawn, written with `format`. Use it for the parts of one whole (a share per channel, per
  status) over the selected range, not for a time series: group in SQL, do not bucket by `{{interval_seconds}}`.
- `sankey` (options: @@SANKEY_OPTIONS@@): flows from left to right between the values of successive columns — from
  channel to plan to outcome, from page to page of a journey. `steps` = two or more result columns in order from left
  to right (else `too_few`), each one column of nodes; `value` = the numeric column that sizes each row's path. Write
  **one row per path**, grouped over the selected range: `SELECT channel, plan, outcome, count() AS signups FROM …
  WHERE ts >= {{from}} AND ts < {{to}} GROUP BY channel, plan, outcome`. A node is a value *at its step*: the same name
  at two steps is two nodes, so a journey is written as `step1, step2, step3` columns and cannot loop. Rows with the
  same path are added up; a null in a step ends the row's path at the step before (use it for drop-offs), and a row
  whose value is null, zero or negative is left out. At most @@MAX_SANKEY_NODES@@ nodes are drawn, those with the most
  passing through. `colors` maps a node name (the same at every step); a flow takes the colour of the node it leaves.
  `format` writes the values in the tooltip.
- `billboard` (options: @@BILLBOARD_OPTIONS@@): big numbers, one tile per value. `values` = numeric result columns,
  each a tile, captioned by the column name or its `labels` entry. Without `label` only the **first row** is shown —
  write a query that returns one row for the selected range (`SELECT count() AS searches FROM … WHERE t >= {{from}} AND
  t < {{to}}`); with `label` (a column whose values name the tiles) every row is a tile per value, at most 24.
  Numbers are compact (26.5K) unless `format` is given. `thresholds` (options: @@THRESHOLD_OPTIONS@@; `direction`:
  @@THRESHOLD_DIRECTIONS@@, default `above` = high is bad) colour a number orange at `warning` and red at `critical`,
  at the threshold included; with `above`, `critical` ≥ `warning`, with `below`, `critical` ≤ `warning` (error
  `threshold_order`). `size`: @@VALUE_SIZES@@ (default `medium`) — how big the numbers are; each size still follows
  the panel's size.
- `gauge` (options: @@GAUGE_OPTIONS@@): the tiles of a billboard, each drawn against a scale from `min` (default 0) to a
  maximum: exactly one of `max` (a number greater than `min`) and `max_column` (a numeric column of the same row: a
  target, a quota). `shape`: @@GAUGE_SHAPES@@ (default `arc`, three quarters of a circle; `circle` a whole ring; `bar`
  a horizontal bar). `color`: palette name or `#RRGGBB` (default the first palette colour); crossed `thresholds`
  replace it with orange / red.
- `events` (options: @@EVENTS_OPTIONS@@): moments on a time axis, a lane per kind of event and a mark where each event
  happened — when deploys, errors or logins of each kind occurred. The query returns **one row per event, not
  buckets**: `SELECT at, message FROM app_log WHERE at >= {{from}} AND at < {{to}} AND message IN (…) ORDER BY message, at`.
  `time` = a date or datetime column (else `column_not_time`), `lane` = the column whose distinct values are the lanes,
  top to bottom in the order the rows first name them — `ORDER BY` what orders the lanes, then the time, or the lanes
  follow whichever event came first; choose which events to show in the `WHERE`. At most @@MAX_EVENT_LANES@@ lanes are drawn, and rows past the panel's row
  limit are cut (`truncated`): narrow the `WHERE` rather than the view. A row whose time or lane is null is left out.
  `source` (optional) = the slug of a log source over the same table: a viewer who clicks an event then reads its whole
  row, provided the `SELECT` carries every column that identifies a row of that table (its timestamp and the columns
  marked `primary_key`, `sorting_key` or `partition_key` in `describe_table`). Without `source` the click shows the
  columns of the query, so select what is worth reading. Not available in `show_in_explore`.
- `table` (options: @@TABLE_OPTIONS@@): `columns` picks, orders, labels, aligns (@@ALIGN@@) and formats result columns;
  left out = all columns. For a breakdown that opens level by level (a pivot: supplier > source > market), give
  `tree: { level: <column> }` instead of indenting names in SQL: compute every level's totals in the query
  (`GROUP BY GROUPING SETS ((a), (a, b), (a, b, c))`), return an integer level column
  (`CASE WHEN GROUPING(b) = 1 THEN 0 WHEN GROUPING(c) = 1 THEN 1 ELSE 2 END`) and one name column, and
  `ORDER BY` so that every row comes just before the rows under it. The table opens with level 0 only
  (`expanded: 1` opens one more level); a click opens a row's children. The level column is not shown unless listed.
- `text`: `markdown` only; the panel has **no** `query` and may omit `title`. Links work; images and HTML do not.
- `format.kind`: @@FORMAT_KINDS@@. `percent` shows 0.23 as 23%. `currency` needs `currency` (ISO code, e.g. `EUR`).
  `grouping: false` (number only) removes thousands separators: use it for years and ids, so 2026 is not shown as 2,026.
- `colors`: series name — the slice name for a donut, the node name for a sankey — → palette name (@@PALETTE@@; they adapt to light / dark) or
  `#RRGGBB`. Optional.

## Grid
@@GRID_COLUMNS@@ columns; `layout` = `{x, y, w, h}` in cells: `x` 0–@@GRID_MAX_X@@, `w` 1–@@GRID_COLUMNS@@, `x + w ≤ @@GRID_COLUMNS@@`, `y ≥ 0`, `h ≥ 1`.
Panels of one tab must not overlap (error `overlap`); rows are compared by `y` and `h`, so place the next row at
`y = previous y + previous h`. Typical sizes: a chart `w: 6, h: 8` (two per row) or `w: 12, h: 8`; a table `w: 12, h: 8–10`;
a text note `w: 12, h: 2`. `add_panel` without `layout` places the panel full width, @@NEW_PANEL_ROWS@@ rows high, below the others.
Ids of tabs and panels match `[a-z][a-z0-9_]*`; panel ids are unique in the whole document.

## Alerts
A **policy** (`create_alert_policy`) says how breaches become issues and who is told; **conditions**
(`create_alert_condition`, `list_alert_conditions`) say what is wrong, each referring to one policy by `policy`. A condition's query **buckets by itself**, like a time-series panel, and
returns **one row per bucket and signal**:
- the bucket start, bucketed with `{{interval_seconds}}` (= the condition's `window_seconds`, one of @@ALERT_WINDOWS@@),
  in UTC — the expressions of "Time series" above, without `{{timezone}}`;
- the value, a number, aggregated in the SQL (`avg`, `sum`, `count`, `max`…);
- the group columns that name a signal (`host`, `channel`…), at most @@ALERT_MAX_GROUP_COLUMNS@@ columns and
  @@ALERT_MAX_SIGNALS@@ signals.

Filter on `{{from}}` and `{{to}}`: they are the span one evaluation judges. A duplicate bucket, a time off a bucket
boundary or outside the span, or a null fails the evaluation, and the error names the row. ClickHouse:
```sql
SELECT toStartOfInterval(ts, INTERVAL {{interval_seconds}} SECOND, 'UTC') AS t, host, avg(cpu) AS cpu
FROM metrics WHERE ts >= {{from}} AND ts < {{to}}
GROUP BY t, host
```
- `mode`: `for_at_least` breaches when **every** bucket of `duration_seconds` breaches (a missing bucket breaks the
  streak unless `gap_fill` fills it); `at_least_once` when any bucket does. A count that should alert must return 0,
  not no row.
- **Sliding window**: to judge "the last hour" every minute instead of when an hour's bucket closes, keep a short
  `window_seconds` (60) and set `lookback_seconds` (3600) with `rollup` `sum`, `min` or `max`: each bucket's value
  becomes the rollup of the buckets of the lookback, itself included. Leave the query as it is: `{{from}}` then
  starts `lookback_seconds - window_seconds` earlier by itself; `lookback_seconds - window_seconds + duration_seconds`
  is at most @@ALERT_MAX_DURATION@@. Under `sum` a bucket with no row adds 0, so a count
  needs no gap fill and a signal that falls silent recovers. There is no average: an average of buckets is not the
  average of their rows.
- `duration_seconds` is at most @@ALERT_MAX_DURATION@@. `interval_seconds` (@@ALERT_MIN_INTERVAL@@ to
  @@ALERT_MAX_INTERVAL@@) is how often it runs; `delay_seconds` (default @@ALERT_DEFAULT_DELAY@@, at most
  @@ALERT_MAX_DELAY@@) leaves late data time to arrive.
- `description` is the plain text every notification and the issue page show: what a breach likely means and what
  to do first ("Possibly the proxy is out of bandwidth"). Write one when the user says, or the data shows, the likely
  cause. `severity` (`critical`, `warning` by default, `info`) colours the notifications and routes nothing.
- Always `preview_alert_condition` before saving: it shows each signal's min, max and last value and where the
  condition would have fired, so the threshold is chosen from the data, not guessed. Its range spans at most
  @@ALERT_PREVIEW_DAYS@@ days, @@ALERT_PREVIEW_DAYS_MINUTE@@ with 60-second windows.

## Limits and read-only
- Panel and filter queries: one `@@PANEL_KEYWORDS@@` statement. `run_query` also allows `@@AD_HOC_KEYWORDS@@`
  (not `EXPLAIN ANALYZE`). Everything runs read-only; a trailing `;` is fine, a second statement is refused.
- Panels: at most @@PANEL_ROW_LIMIT@@ rows and @@PANEL_TIMEOUT_SECONDS@@ s; filter option queries: @@OPTIONS_ROW_LIMIT@@ rows and @@OPTIONS_TIMEOUT_SECONDS@@ s;
  `run_query`: @@AD_HOC_ROW_LIMIT@@ rows and @@AD_HOC_TIMEOUT_SECONDS@@ s — unless an admin set other values on the connection. More rows are cut and reported as `truncated` — aggregate or
  bucket instead. Panel results are cached for @@CACHE_SECONDS@@ s.
- One API token runs at most @@MAX_CONCURRENT@@ `run_query` / `render_dashboard` / `preview_alert_condition` calls at a time; more fail with kind
  `too_many_concurrent_queries` — wait and retry.

## Errors
A failed call has `isError` and the JSON text `{ "kind", "message", "details" }`.
- `validation`: `details.errors[]` = `{ path, code, params, message }`. `path` is the JSON path of the value to change,
  e.g. `tabs[0].panels[2].view.y` or `filters[1].options`; for tool arguments it is the argument name. Fix all of them and
  call again; nothing was saved. Frequent codes: `unknown_field` (params.allowed lists the valid names), `required`,
  `invalid_value`, `overlap`, `duplicate_id`, `unknown_variable`, `invalid_template`, `statement_not_allowed`.
- `conflict` with `details.current_version`: the dashboard changed since your `base_version`. Call `get_dashboard`,
  re-apply your change to that document and repeat with the new `base_version`. Every successful change returns the
  new `version`: use it as the next `base_version`.
- Query kinds: `database_error` (the database's message: fix the SQL), `timeout`, `unset_variable`,
  `connection_not_found`, `connection_failed`, `connection_busy` (every place of the connection was taken: nothing ran, wait and repeat),
  `read_only_violation`.
- In `render_dashboard` a panel whose query ran but whose view does not fit has `error.kind = result_shape` and
  `problems[]` with `column_not_in_result` / `column_not_numeric` / `column_not_time` and a path such as `view.y[0]`.

## Example document
```json
@@EXAMPLE@@
```
