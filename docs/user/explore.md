# Explore

Explore is the place to look at data with SQL before — or without — making a dashboard. It is available to editors
and administrators.

![Explore in the dark theme](../images/explore-dark.png)

## Running a query

1. Choose the **Connection**. The schema browser on the left lists what the connection's database user can read:
   schemas (PostgreSQL), databases (ClickHouse) or datasets ([BigQuery](bigquery.md)), tables and views, columns with their normalized type; comments
   appear as tooltips. "Filter tables" searches all schemas. Clicking a name inserts it into the query, quoted the
   way the dialect needs.
2. Write one statement in the dialect of the connection and press **Run** (Ctrl+Enter, or Cmd+Enter on a Mac).
   "Cancel" stops a running query, also on the database server.
3. The result appears as a table, with the row count and the duration, or as a chart (below).

What is allowed: one `SELECT` or `WITH` statement, as in dashboard panels, and additionally `EXPLAIN`, `SHOW`, `DESCRIBE`, `DESC`
(not `EXPLAIN ANALYZE`). Everything runs read-only, for at most 60 seconds, and returns at most 10,000 rows; a longer
result is cut and marked "Truncated". These are the built-in limits: an administrator can change them for each
connection ([query limits](connections.md#query-limits)). Explore results are never cached.

## Copying the result as CSV

While the table is shown, the **⋯** menu in the result bar has "Copy as CSV" and "Download as CSV". Both take the
rows of the result as the query returned them — not the order of a column you sorted by clicking its header — with
a header line of the column names, `,` between fields and the values as the database gave them: dates and times in
ISO 8601 (UTC), numbers with a `.`, an empty field for `NULL`. A truncated result gives only its rows, and the menu
says so ("first 10,000 rows"). More than 1,000 rows are not copied: download the file instead. An unsaved query's
file is `query.csv`, a saved one's takes its name.

## Variables and the time range

Write `{{name}}` in the SQL and a row appears under **Variables**: choose its type (`string`, `int`, `float`, `bool`,
`date`, `datetime`, `column`), tick "List" for a list of values separated by commas, and enter the value. Values are
bound as typed parameters, exactly as in dashboards — do not put placeholders in quotes. A `column` is the exception:
its value is written into the query as a quoted name, not bound, so `SELECT {{dim}} … GROUP BY {{dim}}` picks the
column; it is always one name, never a list. The query runs only when every variable has a value.

The built-in variables `{{from}}`, `{{to}}`, `{{interval_seconds}}` and `{{timezone}}` take their values from the time
range picker next to "Run" and from your time zone preference. So a query written here behaves the same in a panel.
For list variables remember the dialects: `x IN {{list}}` on ClickHouse, `x = ANY({{list}})` on PostgreSQL
([details](dashboard-yaml.md#list-filters-the-syntax-differs-per-sql-dialect)).

## Reading one row

In the table, click a row to open it as a panel on the right: every column that holds a value, one under the other
(a null, an empty text, list or map is left out), with JSON
and map values — and any text that reads as JSON — opened as a tree. The box at the top filters the fields by name
and by value, the wrap button lets a long value keep one line and scroll instead of wrapping, and **Copy the line
as JSON** takes the whole row. Escape closes it; below a window of about 1024 px it fills the screen.

When the query reads a table an administrator exposed as a **log source**, the panel fills out with **every column
of that line**, including the ones your `SELECT` left out. That needs the query to read the source's table plainly:
every column one of the table's own (or a key of one of its attribute columns, like `attrs.host`). A `GROUP BY`, a
join or a column computed under an alias of its own is no longer a row of that table, so the panel then shows what
the row itself holds and nothing more.

It also needs your `SELECT` to carry **the columns that identify a row** of that table — its timestamp column and
whatever the table declares as its key. Without them the whole line is not read at all, and the panel tells you
which columns to add. This is on purpose: a log table usually has several rows in the same second, so looking a row
up by its timestamp alone would open *a* line of that second, not the one you clicked — and not necessarily one
that even matches the `WHERE` you wrote. Add the columns the note names and the panel fills out.

Values here are copied, not searched: the log search's buttons for adding a term belong to [Logs](logs.md), which
has a language to write one in.

## Charts

"Chart" next to "Table" draws the result as a chart. The button beside the toggle shows and hides the settings
column: on a window narrower than about 1200 px it starts hidden, so that the chart has the whole width, and the
button brings the settings back whenever you want them. "Chart type" picks between **Line**, **Bar**, **Donut**, **Sankey**, **Billboard** and **Gauge**, and
the settings below it are those of the type you picked: for a line or a bar, the X axis column, one or more numeric Y
axis columns, optionally a Series column, "Stacked", "Smooth lines", the legend position, labels and colours of the
series, the titles of both axes, the vertical axis's minimum and maximum, the rotation of the horizontal axis's labels
and the value format; for a donut, the column whose values name the slices, the numeric column that sizes them, the
legend position, the colours of the slices and the value format; for a sankey, the steps — the columns of nodes,
ticked, from left to right in the order of the result — the numeric column that sizes the flows, the colours of the
nodes and the value format; for a
billboard or a gauge, the numeric columns to show, the column that gives one per row, captions, thresholds and the
value format, and for a gauge its shape, its scale and its colour. These are the same options as the `line`, `bar`,
`donut`, `sankey`, `billboard` and `gauge` views of a dashboard, and what you set here travels with
**Add to dashboard**. Changing the type keeps what both types have — the columns, the colours and the format.

## Saved queries

"Save" / "Save as…" keeps a query with its connection, variables (with their last values), time range (relative
such as "Last 3 days", or the exact start and end), the settings of the chart and whether the table or the chart was
showing under **Saved queries**; opening it brings all of that back. Chart settings are kept also when the query is
saved while the table is showing. Queries saved before this was kept open with "Last 7 days". Saved queries are **private**: only you see yours. They can be renamed and deleted; an MCP client
connected with your token can read them (not change them). If the connection of a saved query is deleted, choose
another connection before running it.

## History

**History**, at the end of the row of Run, lists the last 20 queries you ran on the page, the newest first, each with its SQL colored as in the editor, its connection,
its time range and when it ran. Picking one puts it back — the SQL, the connection, the variables' values and the
time range — **without running it**; undo in the editor takes the SQL back. Running the same query again, with the
same values and range, moves it to the top rather than listing it twice. Only runs that returned a result are
listed — not those that failed or were cancelled — and so are the queries Ask AI or an MCP client ran here.

The history lives in the browser tab's memory only: going to another page and back keeps it, a **reload or closing
the tab loses it**, each tab has its own, and nothing of it reaches the server.

## Add to dashboard

"Add to dashboard" is in the result pane, once the query has run and returned a result. It turns the query **of that result** — not what you may have typed in the editor since — and what is on screen — the table, or the chart with its settings — into a panel: choose the dashboard, the tab and the panel title.
The panel is placed below the existing ones and the dashboard gets a new version with source "Explore".

Every variable of the query must be a **filter of that dashboard** (or built-in). Otherwise Ikken answers "The
dashboard has no filter for …": add the filter to the dashboard first (edit mode's Filters dialog, the YAML editor or MCP), or remove the variable
from the query. Explore cannot create a dashboard; create one with **+ Dashboard** on the home page or through MCP.
