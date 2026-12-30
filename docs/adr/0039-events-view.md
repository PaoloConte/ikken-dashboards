# 0039 — An `events` view, and the row detail on a dashboard

**Status:** accepted (2026-12-02, owner). Specified in contracts 02 §5.2c, 08 §3e, 11 §1. Extends ADR 0014 and 0030.

## Context
The owner wanted to see *when* discrete things happen: time on the x axis, one lane per kind of event (in their
ClickHouse, the values of `message`), a mark per event, and a click opening the log line with all its fields. Line and
bar charts merge rows of one x and series, and the row detail existed only on the logs page and in Explore, where the
source is the page's own or is looked for in the statement by an editor-only endpoint.

## Decision
1. **A view type `events`** with `time`, `lane`, `colors` and an optional `source`. Not a Gantt: events have no
   duration.
2. **Raw rows, one per event** (owner). No buckets: a mark that stands for a count cannot be opened. The panel's row
   limit applies and the result says when it was cut.
3. **Lanes come from the data** (owner), one per distinct value, in name order; the SQL chooses the events. At most 50
   are drawn (Claude's number, as 24 tiles for a billboard).
4. **The panel names its log source** (owner, over detecting it from the SQL and over showing the query's columns
   only). With it, and the key columns in the `SELECT`, a click reads the whole row; a new viewer-level endpoint
   answers which key columns are missing. Without it, or when the lookup cannot be made, the row's own columns.
5. **Drawn with ECharts**, a scatter series per lane (`large` from 5000 events a lane), not a canvas of our own: the
   time axis, the zoom and the crosshair of the other charts are reused. A click is resolved from the pointer's
   position, since marks share pixels; several events under it are offered as a list.
6. **The row detail is mounted on the page**, over the window's end edge, not inside the panel's cell.
7. **Not in Explore or saved queries** (not asked for).

## Consequences
- A dashboard author vouches that the rows are the source's: nothing checks the statement, so a wrong `source` over a
  table with the same key columns would open another table's row.
- The whole row is read by key, and a log table's key is rarely unique (ADR 0025): the line may be another of the
  same instant.
- The scatter chart is one more ECharts module in the bundle.
- With very many events per lane ECharts draws a lane as one shape: no highlight of the hovered mark.
