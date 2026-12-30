# 02 — Dashboard document schema

**Status:** draft for owner review (2026-09-19). *Proposed* = design proposal not yet confirmed by the owner. Decided
inputs: ADR 0009, 0013, 0014, 0017 and the owner's answers of 2026-09-19 (filter types, 12-column grid,
`{{interval_seconds}}`, one query per panel, empty multi-select = no rows, auto-refresh, `{{timezone}}`).

YAML is parsed with snakeyaml-engine (YAML 1.2, JSON schema), so `refresh: off` and timestamps stay strings. `time`
is required. Validation reports all errors at once in at most two rounds (shape first, then structure + values + SQL).

The document is a typed model in `shared` (kotlinx.serialization). Canonical storage is JSON; YAML is an equivalent
view for humans and LLMs. Examples here are YAML. Unknown fields are rejected.

`sql` is always written as a literal block (`sql: |`), so a query is read as the lines it was written in rather than
as one quoted line with `\n` in it (owner, 2026-09-21). A block cannot hold three things, and writing the query
drops each: trailing spaces on a line, tabs (four spaces instead) and carriage returns. That is what is written, so
it is also what the YAML editor saves back — the query it shows is the query it stores.

## 1. Top level

```yaml
schema: 1                      # document schema version, for future migrations
title: Revenue overview
description: Optional notes (durable replacement for YAML comments)
time:
  default: { last: 7d }        # or { from: 2026-09-01T00:00:00Z, to: 2026-09-08T00:00:00Z }
refresh: off                   # off | 30s | 1m | 5m | 15m | 1h   (default selection; viewer can change it)
filters: [ ... ]               # §3, dashboard-wide (Proposed: shared by all tabs)
filters_position: top          # top | left | right   (where the filter bar sits for every reader, 07 §3; default top)
filter_groups: [ ... ]         # §3, boxes of the filter bar around filters that belong together
panel_filter_chips: true       # false hides the chips naming the filters a panel follows (07 §3; owner 2026-11-17; default true)
tabs:
  - id: overview
    title: Overview
    description: ...
    panels: [ ... ]            # §4
```

- At least one tab. When there is exactly one tab, the tab bar is hidden (*Proposed*).
- `id`s (tabs, panels) and filter `name`s match `[a-z][a-z0-9_]*`. Tab ids and filter names are unique in the
  document; panel ids are unique in the **document** (not just the tab) so a panel can be addressed as
  `dashboard/panel` by the API and MCP.
- Relative presets for `last`: `5m 30m 60m 3h 6h 12h 24h 3d 7d 1M 3M 6M` (the New Relic-style list in
  `REQUIREMENTS.md`). The viewer's picker selection overrides `time.default` for their session (details in `07`).

## 2. Variables

Available in every panel query and in query-driven filter options as `{{name}}`. Always bound as typed parameters
(contract `03`), never text.

| Built-in | Type | Meaning |
|---|---|---|
| `from`, `to` | `datetime` | selected time range, absolute instants |
| `interval_seconds` | `int` | bucket size computed from the range and a target point count (`03`) |
| `timezone` | `string` | viewer's IANA timezone, e.g. `Europe/Rome` |

Built-in names are reserved. Every filter defines one more variable.

Variable types: `string`, `int`, `float`, `bool`, `date`, `datetime`. A multi-select filter yields a **list** of its
type.

`column` is a seventh type and the one exception to "always a bound value" (`03` §2, §3): its value is a column (or
other identifier) the viewer picks, written into the query as a **quoted identifier** rather than bound, so
`SELECT {{metric}} FROM t` or `ORDER BY {{sort}}` selects the chosen column. It must be a single `input: select` with a
`static` option list of column names; `multi`, `optional` and a `query` options source are not allowed (owner decision
2026-09-21). It is injection-safe because the datasource quotes it (`04` §1a), and a value that is not one of the
listed options is refused when a stored dashboard or a draft is run (`invalid_value` on `filter_values.<name>`): an
unlisted name could be any other column of the query's tables, or a table itself (security audit, 2026-11-20).

Each of its options may carry a **`format`** (§5.5), which says how the values of *that* column read — one choice can
be money where the next is a ratio, and a view holds one format per field, so it cannot follow the choice on its own
(owner, 2026-09-22). Where a view field names the filter with `{{name}}`, the chosen option's format takes the place
of the view's own for that field: the y axis of a `line` or `bar` whose `y` names it, that column of a `table`, the
slices of a `donut` whose `value` names it. An option that says nothing leaves the view's format alone, and a
`format` on an option of any other type of filter is the save error `not_allowed_when` — a format is how a column's
values read, and no other type names a column.

## 3. Filters

```yaml
filters:
  - name: plan                 # variable name → {{plan}}
    label: Plan
    type: string
    input: select              # select | input
    multi: true                # select only; variable becomes a list
    options:
      static:
        - { value: pro, label: Pro }
        - { value: ent, label: Enterprise }
    default: [pro, ent]
  - name: country
    label: Country
    type: string
    input: select
    options:
      query:
        connection: clickhouse-acme   # connection slug (an id is accepted too)
        sql: SELECT code AS value, name AS label FROM countries ORDER BY name
  - name: min_seats
    label: Min seats
    type: int
    input: input
    default: 0
```

- `input: select` requires `options` with exactly one of `static` / `query`. An options query returns a `value` column
  and an optional `label` column; it may use built-in variables and filters declared **before** it (*Proposed*: this
  gives dependent filters without cycles).
- `input: input` is a typed free input (text / number / date by `type`); `multi` is not allowed.
- `default` is optional. A single-value filter without a default and without a value is **unset**: panels that
  reference it do not run and show "select <label>" (*Proposed*).
- `optional: true` (single-value filters only; owner decision 2026-09-20): no value means "do not filter" — the
  variable is bound as SQL `NULL` and panels run; authors write `({{v}} IS NULL OR col = {{v}})`. The viewer shows
  "All" / an empty input. Not available for `multi`: ClickHouse has no `Nullable(Array)`.
- Empty multi-select = empty list = matches no rows (owner decision). There is no implicit "all".
- Filter values are per viewer session, reflected in the URL so a filtered view can be shared (*Proposed*).

**Filter groups** (owner, 2026-09-23). The filter bar can draw a box with a header and a coloured border around
filters that belong together:

```yaml
filter_groups:
  - { id: geo, label: Geography, color: teal }   # id [a-z][a-z0-9_]*, unique among groups; color a palette name (§5)
filters:
  - name: country
    group: geo                                   # optional; left out, the filter stands by itself
```

- `filters` stays one flat list and keeps its meaning for options queries; a filter joins a group with `group`.
  The owner chose this over nesting filters inside groups, which would have changed the shape of `filters` for
  every reader (MCP, validation, the viewer).
- **The filters of a group follow one another** in `filters`; the bar draws the group where its first filter is. A
  group without filters is allowed (the editor makes one empty) and is not drawn.
- A group's colour is chosen when it is made — the first palette colour no other group has, the first one again when
  all are taken — and stored, so it does not change when groups move or go; an editor may change it (07 §3a).
- Deleting a group leaves its filters where they are, in no group. `filter_groups` is left out when empty.

## 4. Panels

```yaml
panels:
  - id: signups_by_channel
    title: New signups by channel
    description: ...
    layout: { x: 4, y: 0, w: 8, h: 8 }
    query:
      connection: clickhouse-acme
      sql: |
        SELECT toStartOfInterval(ts, INTERVAL {{interval_seconds}} SECOND) AS t, channel, count() AS signups
        FROM signups
        WHERE ts >= {{from}} AND ts < {{to}} AND plan IN {{plan}}
        GROUP BY t, channel ORDER BY t
    view: { ... }              # §5
```

- `query.interval` (optional) overrides the automatic bucket size of `{{interval_seconds}}` for that query:
  `{ fixed_seconds }` (exactly this; excludes the others), `{ min_seconds }` (never finer), `{ max_points }` (at most
  this many buckets, 10–1000). Without it the viewer's panel width and chart type decide (`03` §4).
- `query.time_range` (optional, owner 2026-09-24): `{ last: <preset> }`, one of the presets of `time.default.last`
  (relative only, no absolute range). It replaces the dashboard's range for that query: `{{from}}`, `{{to}}` and
  `{{interval_seconds}}` are resolved from it (months in the viewer's time zone, like the dashboard's), and
  `query.interval` still applies. The viewer's time range picker does not change it; the panel shows a chip (`07` §3).
  A filter's options query may have one too: its options then come from that range.
- `query.connection` names a connection by its **slug** or by its **id**; both are accepted and both are unique
  (ADR 0024, contract `01`). Ikken itself writes the slug; documents written before slugs keep their ids and are not
  converted on save.
- Exactly one query on one connection per panel (owner decision). SQL is written in the connection's dialect,
  including how a list variable is used (`IN {{plan}}` on ClickHouse, `= ANY({{plan}})` on Postgres — see `03`).
- Layout: 12-column grid. `x` 0–11, `w` 1–12, `x + w ≤ 12`, `y ≥ 0`, `h ≥ 1` in row units. Panels of a tab must not
  overlap (validation error). Row height in pixels is a UI constant (`07`), not part of the document. On narrow
  screens panels stack in `(y, x)` order (*Proposed*).

## 5. Views (own typed panel model, ADR 0014)

Every field that names a **result column** — a chart's `x`, `y` and `series`, a donut's `label` and `value`, a sankey's `steps` and `value`, a
billboard's or a gauge's `values`, `label` and `max_column`, an events view's `time` and `lane`, a table column's `column` — may instead be a `{{name}}` reference to a `column` filter (§2). It is resolved to the column the
viewer picked before the column is matched in the result (`resolveViewColumns`, shared): with the query written
`SELECT {{dim}}, … GROUP BY {{dim}}` and `series: {{dim}}`, the chart regroups on the column the viewer chooses. The
reference must name a declared `column` filter, else it is the save error `not_a_column_variable`. Resolution happens
wherever the view is drawn or its result shape is checked: the web viewer, the panel workbench, and `render_dashboard`.
It carries the chosen option's `format` (§2) along with the name, where the option has one.

### 5.1 `line` and `bar`

```yaml
view:
  type: bar                    # line | bar
  x: t                         # result column for the x axis
  y: [signups]                 # one or more numeric result columns
  series: channel              # optional: column whose distinct values become series ("long" form)
  stacked: true                # bar: stacked bars; line: stacked areas (Proposed). default false
  smooth: false                # line only: curved segments (monotone, never overshoots the data). default false
  legend: { show: true, position: top }      # top | bottom | left | right ; default show, bottom
  colors:                      # series name → color
    Organic: orange
    Paid search: "#4C6FFF"
  x_axis: { label: "", rotate: 45 }   # rotate: 0 | 45 | 90 degrees; default 0
  y_axis: { label: Signups, min: 0, max: null, format: { kind: number, decimals: 0 } }
  y_options:                   # optional: y column → { type: line | bar, axis: left | right, stacked }
    orders: { type: line, axis: right }
  y2_axis: { label: Orders, min: 0 }  # the right axis: the fields of y_axis
```

- Series naming: without `series`, each `y` column is one series named after the column (or its `labels` entry:
  `labels: { signups: "New signups" }`; a `{{colvar}}` entry of `y` is labelled under that same key, e.g.
  `labels: { "{{metric}}": Margin }`, whichever column it picks). With `series` and one `y` column, each distinct value of the `series` column
  is a series.
- **A series column over several y columns** (owner, 2026-12-16): with `series` and two or more `y` columns, each
  pair of a y column and a value of the series column is a series, drawn as that column's `y_options` say — so the
  bars of one column can stack while the lines of another do not. The series of one value share its name and its
  colour (`colors` maps the value), so that a line is told to go with its bar; the legend has one entry per value,
  which shows and hides all of them together. A y column is named, in the tooltip, by its `labels` entry, else by the
  label of the option its `{{colvar}}` picked (§2), else by the column. The series are drawn per y column in the
  order of `y`, and within one by value.
- X axis kind is inferred from the result column type: date/datetime → time axis, anything else → category axis
  (*Proposed*).
- `x_axis.rotate` turns the tick labels by 45 or 90 degrees (counter-clockwise, reading upwards); any other value is
  `invalid_value`. Level (0), a category axis leaves out the labels that would overlap; turned, it shows **every**
  label, and the plot gives up the height they take. On a time axis it only turns the labels: the ticks stay those
  the width allows (owner, 2026-11-10).
- Colors: a name from the theme palette (adapts to light/dark; palette defined in `07`) or a hex value (used as is in
  both themes). Series without a mapping get palette colors in a stable order (*Proposed*: by series name, so colors
  do not change when data changes).
- "Stacked bars" from the requirements = `type: bar` + `stacked: true`.
- **Two series types and two axes** (owner, 2026-12-04): `y_options` draws a y column as `line` or `bar` (default: the
  view's `type`) and measures it on the `left` axis (`y_axis`, default) or the `right` one (`y2_axis`), with `series`
  too (each of its values then drawn per column, above). Every key must be an entry of `y` (`invalid_value`). The axis is always explicit, never chosen from the data: the document says what is
  drawn. The right axis is drawn only while a series on it is; `y2_axis` without one is kept and does nothing. A
  stack holds the stacked series of one type on one axis: a line is never added on top of bars. A column's
  `stacked` (default the view's) says whether its series is in the stack, so bars can stack beside lines that do not
  (owner, 2026-12-04). A view
  that draws bars — its own type or a column's — sizes `{{interval_seconds}}` and its x axis as a bar chart does.

### 5.2 `donut`

```yaml
view:
  type: donut
  label: channel             # result column whose values name the slices
  value: signups             # one numeric result column: the size of each slice
  legend: { show: true, position: right }
  colors:                    # slice name → color, like a chart's series
    Organic: orange
  format: { kind: currency, currency: EUR, decimals: 0 }   # §5.5
```

- A ring of slices with no axes: one slice per distinct `label` value, in query order, and rows with the same label
  added up. It answers "of what whole, which parts", so the query groups over the selected range instead of bucketing
  by `{{interval_seconds}}`.
- A row whose `label` or `value` is null is left out, and so is a slice whose values add up to a negative number: a
  ring cannot show one. A slice of exactly zero keeps its place in the legend.
- The middle of the ring shows the **total of the slices drawn**, written with `format`, over the word "Total". The
  legend selects slices the way it selects series (`07` §3), so hiding one tells what the rest add up to.
- Slice names and values are in the legend and the tooltip, not drawn on the ring, where they collide in a narrow
  panel. The tooltip gives the value and its share of the total.
- Colors work as in §5.1: a palette name or a hex value, and unmapped slices take palette colors by name.

### 5.2a `billboard` (owner, 2026-09-24, after New Relic's)

```yaml
view:
  type: billboard
  values: [searches, bookings]   # numeric result columns, at least one: each is one big number
  label: app                     # optional: a column naming one tile per row
  labels: { searches: Searches } # value column → caption; default the column name
  format: { kind: number, decimals: 0 }   # §5.5; left out = compact (26.5K, 4.4M)
  thresholds: { warning: 900, critical: 1500, direction: above }   # optional
  size: large                    # small | medium | large; default medium
```

- One **tile** per value column. Without `label`, of the **first row only** — the query is written to return one row
  for the selected range. With `label`, of every row whose label is not null, in query order. At most 24 tiles are
  drawn; a result with more says how many were shown of how many.
- The caption is the column's (`labels`, else its name); with `label`, the row's label when there is one value
  column, and `row · column` when there are more.
- Numbers are **compact by default** (owner): `26.5K`, the magnitude in a lighter weight; a `format` writes them in
  full in its own way. Every tile carries the full value as its tooltip. A null value is `–`.
- `thresholds`: `direction` `above` (default: high is bad) or `below`. A value **at or past** `critical` is critical,
  else at or past `warning` a warning; either may be left out. With `above`, `critical` must be at least `warning`,
  with `below` at most (save error `threshold_order` on `critical`). A crossed threshold colours the number (the
  `warning` / `danger` text colours of `07` §1) and is **named** after the caption — colour is never alone.
- `size` (owner, 2026-10-28): how big the numbers are. Each size is a share of the tile's width and height within
  bounds, so the number still follows the tile; small is about 0.7 of medium, large about 1.35. The caption keeps its
  own size. The number is never taller than its tile less the caption, and a tile may be as low as 32 px: a panel two
  rows high shows its numbers and captions whole, at every size.

### 5.2b `gauge` (owner, 2026-09-24)

```yaml
view:
  type: gauge
  values: [searches]         # as a billboard: values, label, labels, format, thresholds
  shape: arc                 # arc (default) | circle | bar
  min: 0                     # default 0
  max: 1000000               # exactly one of max and max_column
  max_column: quota          # a numeric column of the same row: a target, a quota
  color: orange              # palette name or hex; default the first palette colour
```

- The tiles of a billboard (§5.2a: one per value, per row with `label`, the same captions, format and thresholds),
  each drawn against a scale from `min` to its maximum: `max` (greater than `min`, save error `not_greater`), or the
  `max_column` of the row — exactly one of the two (save error `exactly_one_of` on `max`). A row without a maximum,
  or one not above `min`, draws an empty scale.
- `arc`: three quarters of a circle, open at the bottom, the ends of the scale written under its ends; `circle`: a
  whole ring from the top, clockwise; `bar`: a horizontal bar with the ends of the scale under its ends. The number
  and caption sit inside the arc and the ring, above the bar. The fill stops at the ends of the scale.
- The fill is `color`; a crossed threshold replaces it with the warning or the critical colour and is named after the
  caption, as on a billboard.

### 5.2c `events` (owner, 2026-12-02; ADR 0039)

```yaml
view:
  type: events
  time: at                   # a date or datetime column: where the event is on the x axis
  lane: message              # the column whose distinct values are the lanes of the y axis
  colors: { paid: red }      # lane name → palette name or hex, as a chart's series
  source: app-logs           # optional: slug or id of a log source, for the row detail (contract 08 §3e)
```

- The query returns **one row per event**, not buckets. Every row is a mark at its `time` in the lane of its `lane`
  value; two rows of one lane at the same moment are two events (`eventsData`, `shared`). A row whose time or lane
  is null is left out. Which events are shown is the SQL's to say.
- Lanes come from the data, top to bottom in the order the result first names them (owner, 2026-12-02, over name
  order, which had authors number their lanes): the query's `ORDER BY` orders them — what orders the lanes, then the
  time — and one ordered by time alone gets them in the order of their first events. The events of a lane are put in
  time order whatever the rows' order. A lane with no event in the result is not drawn. At most `MAX_EVENT_LANES`
  (50) are drawn, the first ones, and the rest counted under the plot.
- Raw rows meet the panel's row limit (contract 03 §5): past it the result is cut and the panel says so.
- A click on a mark opens the row (contract 11 §1): the columns of the query, or with `source` the whole row of that
  source's table. An unknown `source` is not a save error: the click shows the columns of the query.
- Not a `ResultChart`: Explore and saved queries do not show it (`show_in_explore` and the chat's `set_query` refuse it).

### 5.2d `sankey` (owner, 2026-12-15; ADR 0040)

```yaml
view:
  type: sankey
  steps: [channel, plan, outcome]   # two or more result columns, left to right
  value: signups                    # one numeric result column: the size of each row's path
  colors: { Paid: red }             # node name → palette name or hex, as a chart's series
  format: { kind: number, decimals: 0 }   # §5.5, for the tooltip
```

- Fewer than two `steps` is the save error `too_few`. Each row is a **path** through the `steps`: one column of nodes per step, a node per distinct value of that step.
  A node is a value *at its step* — the same name in two steps is two nodes — so the flows cannot loop. The query
  groups over the selected range (`GROUP BY channel, plan, outcome`), like a donut's.
- Rows with the same flow between two nodes are added up. A null in a step ends the row's path at the step before;
  a path of fewer than two nodes, or a `value` null, zero or negative, adds nothing (`sankeyData`, `shared`).
- Nodes are drawn left to right by step, within a step in the order the result first names them, the layout of the
  chart library moving them to cut crossings. What passes through a node is the larger of what comes in and what
  goes out. At most `MAX_SANKEY_NODES` (100, Claude's number as the 50 lanes of events) are drawn: past it the nodes
  with the most passing through, with the flows between them, and the count under the plot.
- `colors` map a node name, the same at every step; unmapped names take palette colours as series do (§5.1). A flow
  is drawn in the colour of the node it leaves. No legend: the nodes are named beside them (the last step's on their
  left).
- The tooltip (contract 07 §3) gives a node's step column and what passes through it, and a flow's value and its
  share of what passes through the node it leaves, written with `format`. No click action; horizontal only.
- A `ResultChart`: Explore and saved queries show it.

### 5.3 `table`

```yaml
view:
  type: table
  columns:                     # optional; default = all result columns in query order
    - { column: account, label: Account }
    - { column: mrr, label: MRR, align: right, format: { kind: currency, currency: USD, decimals: 0 } }
    - { column: delta, label: "Δ 30d", format: { kind: percent, decimals: 0 } }
  page_size: 25                # client-side pagination over the returned rows
  tree: { level: level, expanded: 0 }   # optional: rows that open and close, like a pivot
```

Client-side sort by clicking a header (*Proposed*).

**Tree** (2026-12-28, owner: a table that opens collapsed and opens one row's children with a click). `tree.level`
names an integer column with each row's level, 0 at the top; the query returns every row just before the rows under
it (e.g. `GROUPING SETS` for the totals, a `CASE` for the level, an `ORDER BY` that puts each parent first). A row's
children are the rows after it with a higher level, up to the next row at its level or lower; the table only shows
and hides rows, it computes nothing. The first shown column is indented by the depth in the tree and carries a
chevron on the rows with children; closing a row closes what was open under it. `tree.expanded` (default 0) is how
many levels are open on load. What is open is the page's own, not in the URL. Left out of `columns`, the level column
is not shown. A level column missing from the result is `column_not_in_result`, one that is not an integer
`wrong_column_type` (path `tree.level`). *Claude's choices, to confirm:* a sort orders the rows among their siblings
and each takes its rows with it; the pages count the rows shown; a null or negative level is 0; a jump of more than
one level (0 → 2) is still a child of the row before.

### 5.4 `text`

```yaml
- id: notes
  layout: { x: 0, y: 8, w: 12, h: 2 }
  view:
    type: text
    markdown: |
      ## Acquisition
      Signups are counted at email verification.
```

A text panel has no `query` (and `title` is optional); every other view type requires one. Markdown is rendered
sanitized: no raw HTML, no scripts, **no images**; links are allowed and open in a new tab with
`rel="noopener noreferrer"` (ADR 0018).

### 5.5 Value formats (*Proposed minimal set*)

`format.kind`: `number` (`decimals`, `grouping` — default `true`; set `false` for years and ids so `2026` is not shown
as `2,026`), `percent` (`decimals`; value 0.23 → 23%), `currency` (`currency` ISO code,
`decimals`). Dates/datetimes are rendered in the viewer's timezone. Nulls render as empty cells / gaps in lines.

## 6. Validation

Performed by `core` on every save (API, MCP, YAML editor, Explore "add to dashboard") and exposed as a dry-run to MCP
(ADR 0008):

1. Structural: schema, ids, uniqueness, grid bounds and overlaps, enum values, reserved names; a filter's `group`
   must be a declared group (`unknown_group`) and the filters of a group must follow one another
   (`group_not_contiguous`, on the first filter that breaks the run).
2. References: every `{{name}}` in SQL is a built-in or a declared filter (for option queries: declared earlier);
   connections exist (a missing connection is a warning, not an error, so that documents survive connection deletion —
   contract `01`).
3. Result-shape checks (`x`/`y`/`series`, a donut's `label`/`value`, a sankey's `steps`/`value`, a billboard's or a gauge's `values`/`label`/
   `max_column`, an events view's `time`/`lane` and table columns exist in the result, `y`, a donut's and a sankey's `value`, and
   `values` and `max_column` numeric, an events view's `time` a date or datetime; codes `column_not_in_result`,
   `column_not_numeric`, `column_not_time`, produced by one function in `shared`) need query execution: they
   are part of the MCP validate/render tool and of panel rendering errors, **not** of save validation.

Errors carry a JSON-pointer-like path (`tabs[0].panels[2].view.y`) so LLMs can fix them.

## 7. Open questions

1. Confirm the *Proposed* items above.
2. Document limits: maximum panels per tab / document size.

Decided as **later** (additive schema changes): `stat` / KPI view, multiple queries per panel. (The per-panel time
range was added as `query.time_range`, §4.)
