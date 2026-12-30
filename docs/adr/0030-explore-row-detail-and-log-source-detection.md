# 0030 — A row of the Explore table opens its detail, and which source it is of is detected from the SQL

**Status:** accepted (2026-11-06; built the same day, amended the same day with point 5). Points 1–3 and 5 are the
owner's decisions of that day; the rule of point 4 is Claude's, within the owner's choice of detection over a
carried-over source. Point 4 is widened by ADR 0041 (2026-12-17): a result carrying the whole key is the table's
rows whatever else it selects.

## Context
The logs page lets a reader click a line and read every one of its columns in a panel — a key/value list with JSON
and map values as trees, a field filter, a wrap toggle, Copy as JSON (contract 07 §5a, `LogDetailPanel`). The
Explore table has nothing of the kind: a result is a grid of cells truncated at 320 px, so a 2 KB message or a
nested document cannot be read at all without rewriting the query.

The owner asked for the same click in Explore (2026-11-06), noting that a row must really be a log row for the
whole line to be read, and that the key columns would have to be in the `SELECT`.

The obstacle is that **Explore knows nothing of log sources**. It runs ad-hoc SQL on a connection; the row
statement (contract 08 §3) needs a source, for its schema, its table and its instant. Nothing in a `QueryResult`
says which table it came from.

Rejected along the way:
- **Carrying the source over from the logs page** with the SQL and the range (contract 08 §3b), in memory, as
  `ExploreHandoff` already carries the rest. Precise and nearly free — but it does nothing for a query typed in
  Explore, which is where a reader who starts from the schema browser is. The owner chose detection instead
  (2026-11-06), knowing it is a heuristic.
- **A "log source" chooser in the Explore table.** It asks the reader to tell Explore something it cannot know, for
  a panel that is mostly useful without it.
- **Parsing the SQL.** There is no SQL parser in the project and adding one (JSqlParser, Calcite) for a hint in a
  panel is out of proportion; the lexer of contract 03 §2 already knows where strings and comments are, which is
  the part that matters.
- **Writing a term into the Explore SQL** from a value of the panel, as the logs page writes one into its search.
  Explore has no short query language and the term would have to be written per dialect and placed inside a
  statement a person wrote. A value in the Explore panel is **copied**, and that is all (owner).
- **Folding detection into `POST /api/explore/query`**, which already holds the columns and the open connection.
  It would put a catalogue round trip in the hot path of every run, for a panel most readers never open.

## Decision
1. **Clicking a row of the Explore table opens the row detail panel, always**, built from the values the result
   already holds. No request, no source, no key: `SELECT *` already gives the whole line this way. This is the part
   that does not depend on anything being detected, and it is most of the value.
2. **When the result's rows are a log source's rows, every column of the line replaces them**, read through the
   existing `POST /api/logs/row` — automatically, on the click, not behind a button (owner). A lookup that is
   refused or finds nothing leaves the row's own values where they are and says nothing.
3. **Which source is detected on the server from the statement and the result's columns** (owner, over point 1 of
   the rejected list), by `POST /api/explore/log-source`, asked once per result and only when a row is first
   opened.
4. **The rule declines rather than guess** (contract 08 §3e): the source is on the query's connection, the
   statement names its table as an identifier in code or quoted — not in a string or a comment — every result
   column is a column of that table or a first-level key of one of its attribute columns, and exactly one source
   qualifies. A database that cannot answer means *no source*, never an error.
5. **The line is read only when the `SELECT` carries every column that identifies a row** — the source's instant
   and the table's declared key (contract 08 §1.1). With any of them missing, nothing is read and the panel names
   the columns to add (owner, 2026-11-06, on seeing a `SELECT timestamp` open a line he had not clicked).

## Consequences
- The panel is reused, not copied: `LogDetailPanel` and `ValueTree` move to `ikken.web.rowdetail` and take a
  `RowDetail` — the lead columns, the link and the value actions all optional. One class rather than four more
  parameters, a tenth parameter on a `@Composable` having killed the production bundle once (0.2.7).
- **What the rule cannot tell.** A query over another table that shares a log table's column names and names that
  table somewhere in its code passes it, as does a CTE shadowing the name. And, as on the logs page (ADR 0025), a
  log table's key rarely tells two rows of one instant apart, so the line that comes back may not be the row that
  was clicked. Both are bounded: what is shown is a line of that table, or the row's own values.
- **Point 5 came from the first real use, and the first cut was wrong.** `SELECT timestamp FROM supply_searches
  WHERE env = 'production' AND level = 'error'` on a table with several rows a second opened a line chosen by
  `WHERE timestamp = … LIMIT 1`: not the row clicked, and not even bound by the reader's own `WHERE`, which the
  row statement never sees. The panel presented it as the clicked row. Requiring the whole key before reading
  anything is the owner's answer, and it says out loud what the `SELECT` must carry instead of failing quietly.
- **It is not a promise of uniqueness.** When a table declares only its instant as a key — a ClickHouse
  `ORDER BY (timestamp)` — selecting it satisfies point 5 and the lookup can still open another row of that
  second. The rule guarantees that nothing the table offers was left out, which is the same standard the logs page
  holds itself to; it cannot invent a key the table does not have. Making the statement read `LIMIT 2` and say so
  when two rows match was considered and left out (owner chose point 5 instead); it remains the way to close this
  last gap if it is ever felt.
- **A search carried from the logs page does not always detect**, which is the one case that motivated the ask: a
  source whose `default_select` holds an expression under an alias produces a result column that is neither a
  column of the table nor an attribute key, and rule 4 declines. The row's own values still open. If this turns out
  to be the common case on the owner's instances, the carried-over source of the rejected point 1 is the fix, and
  the two can live side by side.
- No arrow-key stepping between rows in Explore, unlike the logs page: sorting and paging are the client's there,
  and nobody asked.
