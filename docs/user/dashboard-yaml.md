# Dashboard YAML reference

A dashboard is one document. The YAML editor shows and saves it as YAML; MCP tools and the HTTP API exchange the same
document as JSON. This page describes the document as YAML; every field, type and rule is identical in JSON.

Where you meet it: a dashboard's `···` menu → **Edit YAML** (editors and administrators); a dashboard made with
**+ Dashboard** opens in edit mode, and its YAML is in that same menu. The editor validates while you type and
previews the result ([Working with dashboards](dashboards.md#the-yaml-editor)).

## A minimal dashboard

```yaml
schema: 1
title: Orders
time:
  default: { last: 7d }
tabs:
  - id: main
    title: Main
    panels:
      - id: revenue
        title: Revenue by channel
        layout: { x: 0, y: 0, w: 12, h: 8 }
        query:
          connection: postgres-shop
          sql: |
            SELECT date_bin(make_interval(secs => {{interval_seconds}}), created_at, timestamptz '2001-01-01') AS t,
                   channel, sum(amount) AS revenue
            FROM orders
            WHERE created_at >= {{from}} AND created_at < {{to}}
            GROUP BY t, channel ORDER BY t
        view:
          type: line
          x: t
          y: [revenue]
          series: channel
```

One tab, one panel: a PostgreSQL query bucketed by the built-in variable `{{interval_seconds}}` over the time range
the viewer chose, drawn as one line per channel.

## Rules of the format

- **Unknown fields are refused** everywhere (error `unknown_field`, with the list of allowed names). Leave optional
  fields out; an explicit `null` is read as "left out" only for a field that is absent by default (such as
  `description`), and is the error `wrong_type` for one with a default value (such as `refresh`, `multi`, `stacked`,
  `page_size`).
- YAML 1.2: only `true` / `false` are booleans, so `refresh: off` and `last: 7d` need no quotes. Duplicate keys,
  aliases of a list or a mapping (`b: *a` where `&a` marks one), several documents in one text and texts above 1 MB
  (the limit of a request) are refused.
- **Comments are not kept.** The stored form is canonical: when you open the editor again, comments are gone, fields
  at their default value are left out, and the layout of the text is Ikken's. Use `description` fields for notes.
- Ids of tabs, panels and filter groups and names of filters match `[a-z][a-z0-9_]*`. Tab ids are unique among tabs,
  panel ids are unique in the **whole document**, filter names and group ids are unique.
- Every save is validated first; nothing is saved while there are errors. Errors carry the path of the value to
  change, for example `tabs[0].panels[2].view.y`. A connection id that does not exist is only a **warning**: the
  dashboard is saved and the panel shows "Connection not found". A connection that exists but cannot be opened is a
  warning too (`connection_unavailable`); the SQL of its queries is then not checked.

## Time range and refresh

`time.default` is the range the dashboard opens with; the viewer changes it with the time range picker. Exactly one
form:

```yaml
time:
  default: { last: 24h }
# or an absolute range: from inclusive, to exclusive, ISO-8601 instants
time:
  default: { from: 2026-09-01T00:00:00Z, to: 2026-10-01T00:00:00Z }
```

`time.default.last` accepts exactly: `5m`, `30m`, `60m`, `3h`, `6h`, `12h`, `24h`, `3d`, `7d`, `1M`, `3M`, `6M`
(`M` = calendar months in the viewer's time zone).

`refresh` accepts: `off`, `30s`, `1m`, `5m`, `15m`, `1h` — the auto-refresh the dashboard opens with (default `off`).

`filters_position` accepts: `top` (the default, above the panels), `left`, `right` — a column of filters beside the
panels, for everyone who reads the dashboard. The column needs a window at least 1024 px wide; narrower, the filters
go back above the panels.

`panel_filter_chips` (default `true`) shows after each panel's title a chip with the value of every filter its query
uses. Set it to `false` when the filters apply to the whole dashboard and the chips would only repeat the filter bar.

## Queries

```yaml
query:
  connection: postgres-shop
  sql: SELECT channel, count(*) AS orders FROM orders GROUP BY channel
```

- `connection` is the **slug** of a connection, not its name: the administration page of
  [Connections](connections.md) shows it beside each name, the MCP tool `list_connections` returns it, and so does
  `GET /api/connections` (as editor or administrator, with an API token:
  `curl -H "Authorization: Bearer ikk_…" http://localhost:8080/api/connections`). A connection **id** is accepted too,
  which is how dashboards written before slugs existed name theirs.
- `sql` is one `SELECT` or `WITH` statement in the dialect of the connection. A trailing `;` is fine; a second
  statement is refused. It runs read-only, for at most 30 seconds, and at most 10,000 rows are used (more are cut and
  the panel shows "Truncated"): aggregate in SQL. These are the built-in limits; an administrator can change them per
  connection ([Query limits](connections.md#query-limits)).

## Variables

Variables are written `{{name}}` in SQL. They are **bound as typed parameters**, never pasted into the text:

- a placeholder stands for one value (or one list) — not for a table name, a keyword or a piece of SQL;
- never put it in quotes: `'{{country}}'` is an error, write `{{country}}`;
- a placeholder inside a SQL comment is ignored;
- a variable that is neither built-in nor a filter of the dashboard is the error `unknown_variable`.

Built-in variables (reserved names): `from`, `to`, `interval_seconds`, `timezone`

| Variable | Type | Value |
|---|---|---|
| `{{from}}`, `{{to}}` | datetime | The selected time range as absolute instants. Convention: `ts >= {{from}} AND ts < {{to}}`. |
| `{{interval_seconds}}` | int | Bucket size for time series: the smallest of 1, 5, 10, 15, 30, 60, 120, 300, 600, 900, 1800, 3600, 7200, 10800, 21600, 43200, 86400, 604800 seconds that gives at most *N* buckets over the range. *N* is what the panel can show: the viewer asks for about one bucket per 2 px of panel width for a line chart and one per 10 px for a bar chart (a half-width bar chart over 24h gets 30-minute buckets, the same panel as lines 5-minute ones); 300 when nobody says, as in MCP's `render_dashboard` (24h → 300, 7d → 3600). A query can override this with `interval` — see below. |
| `{{timezone}}` | string | The viewer's IANA time zone (their preference, else the browser's), e.g. `Europe/Rome`. |

The database session runs in UTC: columns without time zone are compared with `{{from}}` / `{{to}}` as UTC.

A query can override the bucket size with `interval`:

```yaml
query:
  connection: postgres-shop
  sql: …
  interval: { fixed_seconds: 600 }        # always ten-minute buckets
  # interval: { min_seconds: 60 }         # never finer than a minute (a table with one row per minute)
  # interval: { max_points: 24 }          # at most 24 buckets, however wide the panel is
```

`fixed_seconds` excludes the other two; `min_seconds` and `max_points` can be combined. `fixed_seconds` and
`min_seconds` are 1 to 2,592,000 (30 days), `max_points` 10 to 1,000.

A query can have its own time range with `time_range`, in place of the dashboard's:

```yaml
query:
  connection: postgres-shop
  sql: …
  time_range: { last: 24h }               # always the last 24 hours, whatever the time range picker says
```

It takes the presets of `time.default.last` and sets `{{from}}`, `{{to}}` and `{{interval_seconds}}` of that query
(`interval` still applies). The panel shows a chip with its range, and dragging across its chart does not zoom.

Bucketing a time series:

```sql
-- ClickHouse
SELECT toStartOfInterval(ts, INTERVAL {{interval_seconds}} SECOND) AS t, count() AS events
FROM events WHERE ts >= {{from}} AND ts < {{to}} GROUP BY t ORDER BY t

-- PostgreSQL 14+
SELECT date_bin(make_interval(secs => {{interval_seconds}}), ts, timestamptz '2001-01-01') AS t, count(*) AS events
FROM events WHERE ts >= {{from}} AND ts < {{to}} GROUP BY t ORDER BY t
```

These buckets are aligned in UTC. For calendar days in the viewer's time zone use `toStartOfDay(ts, {{timezone}})`
(ClickHouse) or `date_trunc('day', ts, {{timezone}})` (PostgreSQL). Return the bucket as a date or datetime column:
the chart then has a time axis, shown in the viewer's time zone.

## Filters

Filters are dashboard-wide and appear in the filter bar. Each defines the variable `{{name}}`.

Variable types: `string`, `int`, `float`, `bool`, `date`, `datetime`, `column`

`column` is special: instead of a bound value, the chosen value is written into the query as a quoted identifier, so
`SELECT {{metric}} FROM t` selects the column the viewer picked. A `column` filter must be a single `select` with a
static list of column names; `multi`, `optional` and a query-driven option list are not allowed. A `{{column-filter}}`
reference may also be used in a view field that names a result column (a chart's `x`, `y`, `series`, a donut's `label`,
`value`, a sankey's `steps` and `value`, a billboard's or gauge's `values` and `label`, a gauge's `max_column`, a table column's `column`), so the
chart follows the chosen column.

Each choice of a `column` filter may say how that column reads, with the same `format` a view uses (`kind`,
`decimals`, `currency`, `grouping`). Where a view field names the filter, the chosen option's format is used instead
of the view's own — the y axis of a chart, a donut's or a sankey's values, a billboard's or gauge's numbers (the first value column
whose choice has a format speaks for all of them), that column of a table — so one filter can switch a panel between
money, a percentage and a plain count:

```yaml
filters:
  - name: metric
    label: Metric
    type: column
    input: select
    default: mrr
    options:
      static:
        - value: mrr
          label: MRR
          format: { kind: currency, currency: USD, decimals: 2 }
        - value: churn
          label: Churn
          format: { kind: percent, decimals: 1 }
        - value: signups      # no format: the panel's own is kept
          label: Signups
```

```yaml
filters:
  - name: channel            # used in SQL as {{channel}}
    label: Channel
    type: string
    input: select            # a dropdown; needs options
    multi: true              # the variable is a list
    options:
      static:
        - { value: web, label: Web }
        - { value: shop }
    default: [web, shop]
  - name: country
    label: Country
    type: string
    input: select
    options:
      query:                 # must return a column "value", optionally "label"
        connection: postgres-shop
        sql: SELECT code AS value, name AS label FROM countries ORDER BY name
  - name: min_amount
    label: Min amount
    type: float
    input: input             # a typed free input; no options, no multi
    default: 0
```

- `input: select` requires `options` with exactly one of `static` (not empty) and `query`. An options query may use
  the built-in variables and the filters declared **before** it — that is how dependent filters are made; a filter
  declared later is the error `variable_declared_later`. It runs with a limit of 1,000 rows and 10 seconds, the
  built-in limits an administrator can change per connection ([Query limits](connections.md#query-limits)).
- `input: input` allows neither `options` nor `multi`.
- `default` has the form of the type: a string, an integer, a number, `true` / `false`, a date `"2026-09-01"`, an
  instant `"2026-09-01T00:00:00Z"`; a list of those when `multi: true`.
- A single-value filter **without default starts unset**: panels that use it do not run and show "Select <label>"
  until the viewer picks a value.
- With **`optional: true`** a single-value filter may stay without a value, meaning "do not filter": the variable is
  then SQL `NULL` and the panels run. Write `({{country}} IS NULL OR country = {{country}})`. A select shows "All"
  (and "Clear" goes back to it); a free input is simply empty. Not allowed with `multi`.
- A panel is affected by a filter only if its SQL uses the variable.

### Filter groups

Filters that belong together can be shown in one box with a header: declare the groups in `filter_groups` (`id`,
`label`, `color`) and give each of their filters `group: <id>`. A filter's group must be declared, and the filters of
one group must follow one another in `filters`.

### List filters: the syntax differs per SQL dialect

With `multi: true` the variable is a list, bound as one array parameter:

| Database | Write | Not |
|---|---|---|
| ClickHouse | `channel IN {{channel}}` | |
| PostgreSQL | `channel = ANY({{channel}})` | `channel IN {{channel}}` is not valid PostgreSQL |
| [BigQuery](bigquery.md) | `channel IN UNNEST({{channel}})` | |

An empty selection is an empty list and matches **no rows**; there is no implicit "all". Give list filters a
`default` with the values that should be selected at first.

## Tabs, panels and the grid

Each tab has its own grid of 12 columns. `layout` places a panel in cells: `x` 0–11, `w` 1–12 with `x + w ≤ 12`,
`y ≥ 0`, `h ≥ 1` rows. Panels of one tab must not overlap (error `overlap`): put the next row at
`y = previous y + previous h`. Typical sizes: a chart `w: 6, h: 8` (two per row) or `w: 12, h: 8`; a table
`w: 12, h: 8` to `10`; a text note `w: 12, h: 2`. With exactly one tab the tab bar is hidden. On narrow screens
panels are shown one below the other.

A panel has a `query` and a `view`, except a `text` panel, which has no query and may omit `title`.

## Views

`view.type` is one of `line`, `bar`, `donut`, `sankey`, `billboard`, `gauge`, `events`, `table`, `text`.

- **`line`, `bar`** — `x` is one result column: a date or datetime column gives a time axis, anything else a category
  axis in query order (a time axis is sorted by time; rows without an x value are left out). `y` lists numeric result
  columns (normalized type int or float; cast decimals or text in SQL).
  Without `series`, each `y` column is a series (rename them with `labels`). With `series` — the long form, one row
  per x and series value — each value is a series, in alphabetical order. With `series` and several `y` columns, each
  value is drawn once per column, all in the value's colour; the legend has one entry per value, which shows and hides
  them together, and the tooltip lists, under each value, its columns (named by `labels`, else by the label of the
  option a `{{colvar}}` picked). `stacked: true` gives stacked bars / stacked areas;
  `smooth: true` (line only) curved lines.
  `y_options` draws a `y` column as `line` or `bar` (default: the view's type) and on the `left` or
  `right` axis (default left); `y2_axis` is the right axis, with the fields of `y_axis`. The right axis is for a column
  in another unit, such as orders beside revenue:
  `y_options: { orders: { type: line, axis: right } }`, `y2_axis: { label: Orders }`. A stack holds the stacked
  series of one type on one axis; a column's `stacked` (default the view's `stacked`) puts it in the stack or keeps it
  out, so bars can stack while the lines beside them do not: `y_options: { b2b: { type: bar, stacked: true } }`.
  With `series`, the same per column: `y: [orders, margin]`, `series: supplier`,
  `y_options: { orders: { type: bar, axis: right, stacked: true } }` stacks the orders of the suppliers on the right
  beside a margin line per supplier on the left.
- **`donut`** — a ring of slices, no axes. `label` is the result column whose values name the slices and `value` the
  numeric one that sizes them: one slice per distinct label in query order, rows with the same label added up. Rows
  whose label or value is null are left out, and so is a slice whose rows add up to a negative number — a ring
  cannot show it. The middle of the ring shows the total of
  the slices drawn, written with `format`; the legend and the tooltip give the names, the values and each slice's
  share. Use it for the parts of one whole over the selected range (a share per channel, per status), not for a time
  series: group in SQL instead of bucketing by `{{interval_seconds}}`.
- **`sankey`** — flows from left to right, such as signups from channel to plan to outcome. `steps` lists two or more
  result columns in order from left to right, each a column of nodes, and `value` is the numeric column that sizes the
  flows. Write the query to return **one row per path**, grouped over the selected range, for example
  `SELECT channel, plan, outcome, count() AS signups FROM signups WHERE ts >= {{from}} AND ts < {{to}} GROUP BY channel, plan, outcome`.
  A node is a value at its step: the same name in two steps is two nodes, so a journey is written as `step1`,
  `step2`, `step3` columns. Rows with the same path are added up; a null in a step ends that row's path at the step
  before it (handy for drop-offs), and rows whose value is null, zero or negative are left out. At most 100 nodes are
  drawn — those with the most passing through — and the panel says how many there were. A flow takes the colour of
  the node it leaves; the tooltip gives a node's total and a flow's share of the node it leaves, written with
  `format`.
- **`billboard`** — big numbers. `values` lists numeric result columns, each shown as one number captioned by the
  column name (or its `labels` entry). Without `label` only the **first row** is shown, so write the query to return
  one row for the selected range; with `label`, a column whose values name the tiles, every row is shown (up to 24
  tiles), one per value column. Numbers are compact (26.5K, 4.4M) unless you give a `format`; the full value is in
  the tooltip. `thresholds: { warning: 900, critical: 1500 }` colours a number orange from 900 and red from 1500 and
  names the level beside its caption; `direction: below` turns it round, for numbers where low is bad. `size`
  `small`, `medium` (the default) or `large` sets how big the numbers are; each size still grows and shrinks with
  the panel.
- **`gauge`** — the numbers of a billboard, each drawn against a scale: `shape` `arc` (the default, three quarters of
  a circle), `circle` (a whole ring) or `bar`; the scale runs from `min` (default 0) to `max`, or to `max_column`, a
  numeric column of the same row (a target or a quota) — one of the two. `color` is the fill (a palette name or
  `#RRGGBB`); `thresholds` work as on a billboard and replace it with orange or red.
- **`events`** — when things happened: time on the x axis, a lane per kind of event, a mark for each event. The query
  returns **one row per event**, not buckets, for example
  `SELECT at, message FROM app_log WHERE at >= {{from}} AND at < {{to}} AND message IN ('deploy', 'restart') ORDER BY message, at`.
  `time` is a date or datetime column; `lane` is the column whose distinct values become the lanes, top to bottom in the
  order the rows first name them: put what orders the lanes first in the `ORDER BY` and the time after it, or the
  lanes follow whichever event came first. Which events are shown is up to the `WHERE`. Rows whose time or lane is null are left out. At most 50 lanes
  are drawn, and rows past the panel's row limit are cut, which the panel says: narrow the query. Clicking a mark
  opens the event with the columns the query selected. With `source`, the slug of a [log source](logs.md) over the
  same table, it shows **every column of that row** instead, provided the `SELECT` carries the columns that identify
  a row of the table (its timestamp and its key columns); otherwise the panel says which ones to add. Where several
  events share a mark, the click lists them to choose from.
- **`table`** — `columns` picks, orders, labels, aligns and formats result columns; left out, every column is shown.
  `page_size` defaults to 25. With `tree: { level: <column> }` the rows become a tree that opens and closes, like a
  pivot: the query returns an integer level for each row (0 at the top) and puts every row just before the rows under
  it. The table opens with the level-0 rows only (`expanded: 1` opens one more level), a chevron opens a row's
  children, and sorting by a column orders the rows among their siblings. The query computes the totals, for
  example with `GROUP BY GROUPING SETS ((supplier), (supplier, source), (supplier, source, market))`.
- **`text`** — `markdown`. Links work (they open in a new tab); images and raw HTML are not rendered.
- **Formats** (`y_axis.format`, donut, sankey, billboard and gauge `format`, table `columns[].format`): `kind` `number`, `percent` (0.23 is shown as 23%) or
  `currency` (needs `currency`, an ISO 4217 code such as `EUR`); `decimals` 0–20; `grouping: false` (kind `number`
  only) removes thousands separators, for years and ids.
- **Colors** — `colors` maps a series name — a slice name for a donut, a node name for a sankey, a lane name for events — to a palette name or to `#RRGGBB`.
  Palette names: `blue`, `orange`, `green`, `pink`, `purple`, `yellow`, `red`, `teal` (they adapt to the light and dark
  theme). Series without a mapping get, in the alphabetical order of their names, the palette colors no mapping
  uses (the whole palette again once those are used up).

When a query runs but the view does not fit its result (a column named in `x` / `y` / `series` / `label` / `value` /
`time` / `lane` / `columns` is missing, a `y` or `value` column is not numeric, or a `time` column is not a date or a
datetime), the panel says so instead of drawing.

## A complete example

Two tabs, three filters (a static list filter, a query-driven filter, a free input), a stacked bar chart on
ClickHouse, a table and a text panel on PostgreSQL.

```yaml
schema: 1
title: Revenue overview
description: Accounts and signups for the sales team.
time:
  default: { last: 7d }
refresh: 5m
filters:
  - name: plan
    label: Plan
    type: string
    input: select
    multi: true
    options:
      static:
        - { value: pro, label: Pro }
        - { value: ent, label: Enterprise }
        - { value: free }
    default: [pro, ent]
  - name: country
    label: Country
    type: string
    input: select
    options:
      query:
        connection: postgres-shop
        sql: SELECT code AS value, name AS label FROM countries ORDER BY name
  - name: min_seats
    label: Min seats
    type: int
    input: input
    default: 0
tabs:
  - id: overview
    title: Overview
    panels:
      - id: notes
        layout: { x: 0, y: 0, w: 12, h: 2 }
        view:
          type: text
          markdown: |
            ## Acquisition
            Signups are counted at **email verification**. See the [handbook](https://example.com/handbook).
      - id: signups_by_channel
        title: New signups by channel
        description: Verified signups
        layout: { x: 0, y: 2, w: 12, h: 8 }
        query:
          connection: clickhouse-events
          sql: |
            SELECT toStartOfInterval(ts, INTERVAL {{interval_seconds}} SECOND) AS t, channel, count() AS signups
            FROM signups
            WHERE ts >= {{from}} AND ts < {{to}} AND plan IN {{plan}}
            GROUP BY t, channel ORDER BY t
        view:
          type: bar
          x: t
          y: [signups]
          series: channel
          stacked: true
          legend: { position: top }
          colors:
            Organic: orange
            Paid search: "#4C6FFF"
          y_axis: { label: Signups, min: 0, format: { kind: number, decimals: 0 } }
  - id: accounts
    title: Accounts
    panels:
      - id: accounts_table
        title: Accounts
        layout: { x: 0, y: 0, w: 12, h: 10 }
        query:
          connection: postgres-shop
          sql: |
            SELECT account, mrr, delta, renewal_year
            FROM accounts
            WHERE seats >= {{min_seats}} AND country = {{country}}
            ORDER BY mrr DESC
        view:
          type: table
          page_size: 25
          columns:
            - { column: account, label: Account }
            - { column: mrr, label: MRR, align: right, format: { kind: currency, currency: USD, decimals: 0 } }
            - { column: delta, label: "Δ 30d", format: { kind: percent, decimals: 1 } }
            - { column: renewal_year, label: Renewal, format: { kind: number, grouping: false } }
```

The connection slugs are examples: use those of your installation. Both examples on this page are checked by the
project's tests against the same validation a save performs.

## Field reference

Generated from the document model of this version (the same source as the JSON Schema that MCP clients receive).
Types named like `Filter` refer to the table of that name. "Required: no" fields may be left out.

<!-- BEGIN GENERATED: document fields (UserDocsTest) -->

#### The document

| Field | Type | Required | Description |
|---|---|---|---|
| `schema` | integer | yes | Document schema version: always 1. |
| `title` | string | yes |  |
| `description` | string | no | Notes for people opening the dashboard. |
| `time` | `TimeSettings` | yes |  |
| `refresh` | `off`, `30s`, `1m`, `5m`, `15m`, `1h` | no | Auto-refresh the viewer starts with. Default off. |
| `filters` | list of `Filter` | no | Dashboard-wide filters, shared by all tabs. Each defines the SQL variable {{name}}. Order matters: an options query may only use filters declared before it. |
| `filters_position` | `top`, `left`, `right` | no | Where the filter bar sits: top (default) above the panels; left or right in a column beside them. A column needs a screen at least 1024 px wide; narrower, the filters go back above the panels. |
| `filter_groups` | list of `FilterGroup` | no | Boxes the filter bar draws around filters that belong together, each with a header and a colored border. A filter joins one with its `group`; the filters of a group must follow one another in `filters`. A group without filters is not drawn. |
| `panel_filter_chips` | boolean | no | Whether each panel shows, after its title, a chip with the value of every filter its query uses and that has a value. Default true; turn it off when the filters are intrinsic to the whole dashboard. |
| `tabs` | list of `Tab` | yes | At least one. With exactly one tab the tab bar is hidden. |

#### `TimeSettings`

| Field | Type | Required | Description |
|---|---|---|---|
| `default` | `TimeDefault` | yes | Time range the viewer starts with; it feeds {{from}}, {{to}} and {{interval_seconds}}. |

#### `TimeDefault`

Exactly one form: {"last": "7d"} or {"from": …, "to": …}.

| Field | Type | Required | Description |
|---|---|---|---|
| `last` | string | no | Relative range ending now. One of: 5m, 30m, 60m, 3h, 6h, 12h, 24h, 3d, 7d, 1M, 3M, 6M (M = calendar months). |
| `from` | instant (ISO-8601 string) | no | Start, inclusive. ISO-8601 instant, e.g. 2026-09-01T00:00:00Z. |
| `to` | instant (ISO-8601 string) | no | End, exclusive. ISO-8601 instant, after from. |

#### `Filter`

| Field | Type | Required | Description |
|---|---|---|---|
| `name` | string | yes | Variable name used in SQL as {{name}}. Pattern [a-z][a-z0-9_]*, unique, not one of the built-ins from, to, interval_seconds, timezone. |
| `label` | string | yes | Caption shown in the filter bar. |
| `type` | `string`, `int`, `float`, `bool`, `date`, `datetime`, `column` | yes | Type the value is bound with in SQL. `column` is special: its values are column names, not text — the chosen one is written into the query as that column, a quoted identifier (so `SELECT {{name}} FROM t`), never bound as a string; it must be a single select with a static option list of real columns. To filter rows by a text the viewer picks, use `string`. |
| `input` | `select`, `input` | yes | select = a dropdown and requires options; input = a typed free input and allows neither options nor multi. |
| `multi` | boolean | no | select only. true makes {{name}} a list of type: use it as `x IN {{name}}` on ClickHouse and `x = ANY({{name}})` on PostgreSQL. An empty selection matches no rows. Default false. |
| `options` | `FilterOptions` | no |  |
| `default` | any value | no | Initial value: string → JSON string, int → integer, float → number, bool → boolean, date → "YYYY-MM-DD", datetime → ISO-8601 instant string; a JSON array of those when multi. Without a default a single-value filter starts unset, and panels that use it do not run until the viewer picks a value. |
| `optional` | boolean | no | true = the filter may be left without a value, which means "do not filter": {{name}} is then bound as SQL NULL and the panels still run, so write `({{name}} IS NULL OR column = {{name}})`. The viewer sees "All" in a select and an empty input. Not allowed with multi. Default false. |
| `group` | string | no | id of the entry of filter_groups this filter is drawn in. Left out, the filter stands by itself. The filters of one group must follow one another in `filters`. |

#### `FilterOptions`

Exactly one of static and query.

| Field | Type | Required | Description |
|---|---|---|---|
| `static` | list of `StaticOption` | no | Fixed choices; not empty. |
| `query` | `PanelQuery` | no | Query returning a `value` column and optionally a `label` column. It may use the built-in variables and filters declared before this one. |

#### `StaticOption`

| Field | Type | Required | Description |
|---|---|---|---|
| `value` | any value | yes | A value of the filter's type, in the same JSON form as default. |
| `label` | string | no | Shown instead of the value. |
| `format` | `ValueFormat` | no | type column only: how the values of that column read — money, a ratio, a plain number. A view field that names this filter with {{name}} takes it over the format of its own (a table column's, the y axis's, a donut's, a billboard's or gauge's), so one choice can be a currency and the next a percentage. Left out, the view keeps its own. |

#### `ValueFormat`

| Field | Type | Required | Description |
|---|---|---|---|
| `kind` | `number`, `percent`, `currency` | yes | number; percent (0.23 is shown as 23%); currency. |
| `decimals` | integer | no | Fraction digits, 0–20. |
| `currency` | string | no | ISO 4217 code such as USD; required for kind currency, not allowed otherwise. |
| `grouping` | boolean | no | Thousands separators. Default true; set false (kind number only) for years and ids, so 2026 is not shown as 2,026. |

#### `PanelQuery`

| Field | Type | Required | Description |
|---|---|---|---|
| `connection` | string | yes | Connection slug (preferred) or id, from list_connections. |
| `sql` | string | yes | One SELECT or WITH statement in the dialect of the connection. Variables are written {{name}} and bound as typed parameters: never inside quotes, never for identifiers or SQL fragments. |
| `interval` | `QueryInterval` | no |  |
| `time_range` | `PanelTimeRange` | no |  |

#### `QueryInterval`

Overrides how {{interval_seconds}} is chosen for this query. Without it the viewer asks for as many buckets as the panel can show at its width on screen: about one per 2 px for a line chart, one per 10 px for a bar chart, 300 when nobody says.

| Field | Type | Required | Description |
|---|---|---|---|
| `fixed_seconds` | integer | no | Exactly this bucket size in seconds, e.g. 600 for ten-minute buckets whatever the time range. Not allowed together with the other two. |
| `min_seconds` | integer | no | Never finer than this, in seconds: e.g. 60 for a table that holds one row per minute. |
| `max_points` | integer | no | At most this many buckets over the time range (10–1000), instead of what fits the width of the panel: e.g. 24 for a bar chart with few, wide bars. |

#### `PanelTimeRange`

This panel's own time range, in place of the dashboard's: it feeds {{from}}, {{to}} and {{interval_seconds}} of this query, and the viewer's time range picker does not change it. Without it the panel follows the dashboard.

| Field | Type | Required | Description |
|---|---|---|---|
| `last` | string | yes | Relative range ending now. One of: 5m, 30m, 60m, 3h, 6h, 12h, 24h, 3d, 7d, 1M, 3M, 6M (M = calendar months). |

#### `FilterGroup`

| Field | Type | Required | Description |
|---|---|---|---|
| `id` | string | yes | Pattern [a-z][a-z0-9_]*, unique among the groups. |
| `label` | string | yes | Header of the box. |
| `color` | string | yes | Color of the border and header, a palette name: blue, orange, green, pink, purple, yellow, red, teal. |

#### `Tab`

| Field | Type | Required | Description |
|---|---|---|---|
| `id` | string | yes | Pattern [a-z][a-z0-9_]*, unique among tabs. |
| `title` | string | yes |  |
| `description` | string | no |  |
| `panels` | list of `Panel` | no | Panels of one tab must not overlap on the grid. |

#### `Panel`

| Field | Type | Required | Description |
|---|---|---|---|
| `id` | string | yes | Pattern [a-z][a-z0-9_]*, unique in the whole document (not only in its tab). |
| `title` | string | no | Required unless the view is text. |
| `description` | string | no | Shown as a hint next to the title. |
| `layout` | `Layout` | yes |  |
| `query` | `PanelQuery` | no | Required for every view but text, where it is not allowed. |
| `view` | `View` | yes |  |

#### `Layout`

Place on the 12-column grid of the tab, in cells. x + w must not exceed 12.

| Field | Type | Required | Description |
|---|---|---|---|
| `x` | integer | yes | Left column, 0–11. |
| `y` | integer | yes | Top row, 0 or more. |
| `w` | integer | yes | Width in columns, 1–12. |
| `h` | integer | yes | Height in rows, 1 or more. A chart or table reads well from 6 rows up. |

#### `View` with `type: events`

| Field | Type | Required | Description |
|---|---|---|---|
| `type` | `events` | yes |  |
| `time` | string | yes | Result column with the moment of each event: a date or datetime column. A row without one is left out. |
| `lane` | string | yes | Result column whose distinct values become the lanes, one under the other in the order the rows first name them: ORDER BY what orders the lanes, then the time. A row without one is left out. |
| `colors` | map of string → string | no | Lane name → color: a palette name (blue, orange, green, pink, purple, yellow, red, teal; they adapt to light and dark) or #RRGGBB. Unmapped lanes get palette colors. |
| `source` | string | no | Slug (preferred) or id of a log source whose table the rows come from. With it, and with every column that identifies a row of that table in the SELECT, opening an event reads the whole row; without it the event shows the columns of the query. |

#### `View` with `type: billboard`

| Field | Type | Required | Description |
|---|---|---|---|
| `type` | `billboard` | yes |  |
| `values` | list of string | yes | Numeric result columns, at least one: each is shown as one big number. |
| `label` | string | no | Result column whose values name the tiles: every row is shown, one tile per value column. Left out, only the first row is shown. |
| `labels` | map of string → string | no | Value column name → the caption under its number. Default: the column name. |
| `format` | `ValueFormat` | no | How the numbers are written. Left out, they are compact: 26.5K, 4.4M. |
| `thresholds` | `Thresholds` | no | Colours a number that crosses them: warning, then critical. |
| `size` | `small`, `medium`, `large` | no | How big the numbers are: small, medium (default) or large. Each size still grows and shrinks with its tile. |

#### `View` with `type: bar`

| Field | Type | Required | Description |
|---|---|---|---|
| `type` | `bar` | yes |  |
| `x` | string | yes | Result column of the x axis. A date or datetime column gives a time axis, anything else a category axis in query order. |
| `y` | list of string | yes | Numeric result columns, at least one; each is a series unless `series` is set, which then splits each of them into a series per value. |
| `series` | string | no | Result column whose distinct values become the series (long form: one row per x and series value). |
| `stacked` | boolean | no | Stacked instead of side-by-side bars. Default false. |
| `legend` | `Legend` | no |  |
| `colors` | map of string → string | no | Series name → color: a palette name (blue, orange, green, pink, purple, yellow, red, teal; they adapt to light and dark) or #RRGGBB. Unmapped series get palette colors. |
| `labels` | map of string → string | no | y column name → series name shown in the legend and tooltip; with `series` and several y columns, the name of the column in the tooltip under each series value. |
| `x_axis` | `XAxis` | no |  |
| `y_axis` | `YAxis` | no |  |
| `y_options` | map of string → `YOption` | no | y column name → how that column's series is drawn: `type` (line or bar; default the view's), `axis` (left or right; default left) and `stacked` (default the view's `stacked`: a column's series stacks with the other stacked ones of its type and axis). With `series`, each of its values is drawn per y column as that column says, in the value's color: e.g. bars of orders stacked by supplier on the right axis beside a line of margin per supplier on the left. Every key must be an entry of `y`. Put a column on the right axis when its unit differs from the others', e.g. orders beside revenue: with the same unit, two axes make unrelated lines look related. |
| `y2_axis` | `YAxis` | no | The right axis, as `y_axis`: it is drawn only while a series of `y_options` with `axis: right` is. |

#### `View` with `type: line`

| Field | Type | Required | Description |
|---|---|---|---|
| `type` | `line` | yes |  |
| `x` | string | yes | Result column of the x axis. A date or datetime column gives a time axis, anything else a category axis in query order. |
| `y` | list of string | yes | Numeric result columns, at least one; each is a series unless `series` is set, which then splits each of them into a series per value. |
| `series` | string | no | Result column whose distinct values become the series (long form: one row per x and series value). |
| `stacked` | boolean | no | Stacked areas instead of lines. Default false. |
| `smooth` | boolean | no | Curved segments between points. Default false. |
| `legend` | `Legend` | no |  |
| `colors` | map of string → string | no | Series name → color: a palette name (blue, orange, green, pink, purple, yellow, red, teal; they adapt to light and dark) or #RRGGBB. Unmapped series get palette colors. |
| `labels` | map of string → string | no | y column name → series name shown in the legend and tooltip; with `series` and several y columns, the name of the column in the tooltip under each series value. |
| `x_axis` | `XAxis` | no |  |
| `y_axis` | `YAxis` | no |  |
| `y_options` | map of string → `YOption` | no | y column name → how that column's series is drawn: `type` (line or bar; default the view's), `axis` (left or right; default left) and `stacked` (default the view's `stacked`: a column's series stacks with the other stacked ones of its type and axis). With `series`, each of its values is drawn per y column as that column says, in the value's color: e.g. bars of orders stacked by supplier on the right axis beside a line of margin per supplier on the left. Every key must be an entry of `y`. Put a column on the right axis when its unit differs from the others', e.g. orders beside revenue: with the same unit, two axes make unrelated lines look related. |
| `y2_axis` | `YAxis` | no | The right axis, as `y_axis`: it is drawn only while a series of `y_options` with `axis: right` is. |

#### `View` with `type: donut`

| Field | Type | Required | Description |
|---|---|---|---|
| `type` | `donut` | yes |  |
| `label` | string | yes | Result column whose values name the slices. Rows with the same name are added up; the ring follows query order. |
| `value` | string | yes | Numeric result column with the size of each slice. A row whose label or value is null is left out, and so is a slice whose rows add up to a negative number — a ring cannot show it. |
| `legend` | `Legend` | no |  |
| `colors` | map of string → string | no | Slice name → color: a palette name (blue, orange, green, pink, purple, yellow, red, teal; they adapt to light and dark) or #RRGGBB. Unmapped slices get palette colors. |
| `format` | `ValueFormat` | no | How the slice values and the total in the middle of the ring are written. |

#### `View` with `type: gauge`

| Field | Type | Required | Description |
|---|---|---|---|
| `type` | `gauge` | yes |  |
| `values` | list of string | yes | Numeric result columns, at least one: each is shown as one gauge. |
| `label` | string | no | Result column whose values name the gauges: every row is shown, one gauge per value column. Left out, only the first row is shown. |
| `labels` | map of string → string | no | Value column name → the caption under its number. Default: the column name. |
| `shape` | `arc`, `circle`, `bar` | no | arc (default): three quarters of a circle, open at the bottom; circle: a whole ring from the top; bar: a horizontal bar. |
| `min` | number | no | Where the scale starts. Default 0. |
| `max` | number | no | Where the scale ends, a number greater than min. Exactly one of max and max_column. |
| `max_column` | string | no | Numeric result column holding where the scale ends, read from the same row as the value (a target, a quota). Exactly one of max and max_column. |
| `color` | string | no | Colour of the fill: a palette name (blue, orange, green, pink, purple, yellow, red, teal; they adapt to light and dark) or #RRGGBB. Default the first palette colour; a crossed threshold replaces it. |
| `format` | `ValueFormat` | no | How the numbers are written. Left out, they are compact: 26.5K, 4.4M. |
| `thresholds` | `Thresholds` | no | Colours a gauge whose value crosses them: warning, then critical. |

#### `View` with `type: sankey`

| Field | Type | Required | Description |
|---|---|---|---|
| `type` | `sankey` | yes |  |
| `steps` | list of string | yes | Result columns, at least two, in order from left to right: each is one column of nodes, its values the nodes. A row is a path through them; a null ends the path at the step before. |
| `value` | string | yes | Numeric result column with the size of each row's path. Rows with the same path are added up; a row whose value is null, zero or negative is left out. |
| `colors` | map of string → string | no | Node name → color: a palette name (blue, orange, green, pink, purple, yellow, red, teal; they adapt to light and dark) or #RRGGBB. A name has the same color at every step; unmapped names get palette colors. A flow takes the color of the node it leaves. |
| `format` | `ValueFormat` | no | How the values in the tooltip are written. |

#### `View` with `type: table`

| Field | Type | Required | Description |
|---|---|---|---|
| `type` | `table` | yes |  |
| `columns` | list of `TableColumn` | no | Columns to show, in order. Left out = every result column in query order, but the tree's level column. |
| `page_size` | integer | no | Rows per page, 1 or more. Default 25. With a tree, the rows shown count, not the closed ones. |
| `tree` | `TableTree` | no | Makes the rows a tree that opens and closes, like a pivot: the query gives each row its level and returns every parent just before its children. |

#### `View` with `type: text`

| Field | Type | Required | Description |
|---|---|---|---|
| `type` | `text` | yes |  |
| `markdown` | string | yes | Markdown. Links are allowed; raw HTML and images are not rendered. |

#### `Thresholds`

| Field | Type | Required | Description |
|---|---|---|---|
| `warning` | number | no | A number at or past this is a warning. |
| `critical` | number | no | A number at or past this is critical. |
| `direction` | `above`, `below` | no | above (default): high numbers are bad, so critical must be at least warning; below: low numbers are bad, so critical must be at most warning. |

#### `Legend`

| Field | Type | Required | Description |
|---|---|---|---|
| `show` | boolean | no | Default true, for a chart with one series too. |
| `position` | `top`, `bottom`, `left`, `right` | no | Default bottom. |

#### `XAxis`

| Field | Type | Required | Description |
|---|---|---|---|
| `label` | string | no | Axis caption. |
| `rotate` | integer | no | Degrees the tick labels are turned by: 0, 45 or 90. Default 0, level, where a category axis leaves out the labels that would overlap; turned, a category axis shows every label. |

#### `YAxis`

| Field | Type | Required | Description |
|---|---|---|---|
| `label` | string | no | Axis caption, e.g. the unit. |
| `min` | number | no | Fixed lower bound; left out = automatic, including zero. |
| `max` | number | no | Fixed upper bound; left out = automatic. |
| `format` | `ValueFormat` | no | How axis ticks and tooltip values are written. |

#### `YOption`

| Field | Type | Required | Description |
|---|---|---|---|
| `type` | `line`, `bar` | no | line or bar; left out = the type of the view. |
| `axis` | `left`, `right` | no | left (y_axis) or right (y2_axis). Default left. |
| `stacked` | boolean | no | true stacks this series on the other stacked ones of its type and axis; left out = the view's `stacked`. |

#### `TableColumn`

| Field | Type | Required | Description |
|---|---|---|---|
| `column` | string | yes | Result column name. |
| `label` | string | no | Header text; default = the column name. |
| `align` | `left`, `center`, `right` | no |  |
| `format` | `ValueFormat` | no |  |

#### `TableTree`

| Field | Type | Required | Description |
|---|---|---|---|
| `level` | string | yes | Integer result column with each row's level: 0 is the top. A row without one is at level 0. Not shown unless named in columns. |
| `expanded` | integer | no | Levels open when the panel loads: 0 (default) shows only the level-0 rows, 1 also their children, and so on. |

<!-- END GENERATED -->
