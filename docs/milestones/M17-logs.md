# M17 — Logs exploration — built 2026-09-21

ADR 0025 and contract 08 (new). Contracts 01, 03, 04, 06 and 07 change with the code, and so do the user docs.

Owner's ask: what HyperDX does — a **source** that says how to read a log table, and a page with the source, the
columns, the sort order, "most importantly a Lucene compatible string that is automatically converted to SQL", plus
a raw SQL `WHERE`; the list shows the picked columns and clicking a line loads the whole row.

## Sources
- A new entity beside connections: `Source(name, slug, connection, data_type, schema, table, timestamp_column,
  default_select, body_column?, severity_column?, service_column?)`, migration V13. `data_type` is stored and only
  `log` exists, so traces and metrics can be added later without a migration.
- Named by a slug like a connection (ADR 0024), made from the name once and never following it, so a shared address
  keeps working after a rename. A source names its connection by **id or slug**, through the same resolver.
- Everything is validated against the live database when it is saved, and the answer lands on the field that is
  wrong: an unknown table, a column the table does not have, a timestamp column that does not hold an instant, and
  every entry of the default select — which may be an **expression with an alias** (`attrs['host'] AS host`), asked
  of the database with `SELECT <entries> FROM <table> WHERE 1 = 0` and, if that is refused, once per entry so the
  answer names the entry that is wrong.
- Admin screen under Admin → Sources: cascading connection → schema → table → columns, every column labelled with
  its native type and its key role, and a warning that this table becomes readable by everyone who can log in.

## The query language
- A recursive-descent parser in `core` for the Lucene subset of contract 08 §2: terms, phrases, `field:value`,
  `attrs.key:value`, `AND`/`OR`/`NOT` (with `+`/`-` and implicit AND), groups, wildcards `*` and `?`, ranges
  `[a TO b]`, `{a TO b}` and comparisons `>`, `>=`, `<`, `<=`, and `field:*` for "has a value". `~` and `^` are
  refused rather than ignored. A problem is one field error on `query` with the **character** it was found at, which
  the page shows under the box with a "Go to character N" link.
- The translator turns the tree into SQL through the datasource's `SqlWriter`: no dialect knowledge in `core`.
  Attribute keys are guarded — `has(attrs, key) AND …` on ClickHouse, `attrs ? key AND …` on PostgreSQL — because a
  missing `Map` key reads as the value type's default, not as NULL, so without the guard `attrs.foo:""` would match
  every row that has no `foo` at all. A numeric comparison goes through a total form, so a key holding text does not
  fail the query.

## Statements `core` writes
Three, each with minted `q<n>` placeholders and the built-ins `{{from}}`, `{{to}}`, `{{interval_seconds}}`, run
through the **unchanged** query pipeline: the lexer reads the whole statement, the statement gate applies, and every
value is bound (ADR 0009 holds — placeholders are values, never identifiers, and identifiers come only from
introspection, quoted by the datasource).
- **The list**: the picked columns plus the table's own key columns, `ORDER BY <ts>`, `LIMIT` in the statement (not
  left to the guard: `ORDER BY` is blocking), one row more than the page to know whether there is another.
- **The row**: every column of one row, found by **every value the list showed for it**, key columns first so the
  database prunes before it compares the rest. A log table's key is rarely unique, so this is what identifies a row.
- **The histogram**: the same `WHERE` without the keyset, `count(*)` per `timeBucket(<ts>, {{interval_seconds}})`,
  stacked by the severity column when the source declares one.

Paging is a keyset, not an offset: the boundary instant is **included** and `LogCursor.skip` counts the rows of it
already shown, because a strict `<` would drop the rest of a crowded instant and a `<=` would read them again.

## The page
Open to every role, and so is its SQL condition (ADR 0025): the box is unusable without the database's own error
message, so that message is shown to everyone who may write there. What is refused instead is a `q<n>` name, which
would capture one of the server's own values.

Histogram as HTML bars (not the chart layer): drag across it to narrow the range, Escape cancels the drag. The
detail is an overlay **over** the end edge from 1024 px — opening it does not move the columns being read — and a
full-screen sheet below that; Escape closes it from anywhere and the focus goes back to the line. Everything that
ran is in the address, so a search can be shared and survives a reload.

## Docs
Contract 08 (new), 01 (the entity, the matrix, `log_search` keeping the query text), 03 §2a (generated SQL), 04 §1a
(`SqlWriter`), 06 §3 (the routes), 07 §5a and §5b (the pages), ADR 0025, `docs/user/logs.md`,
`docs/user/database-users.md` (the user a source should read with) and the index.

## As built
- `SqlWriter` is a member of `DataSource`, so a datasource module owns its dialect and contract 04 §1's promise
  holds: adding a datasource type is still two interfaces and a registration.
- The histogram's count is `count(*)`: `count()` is ClickHouse's own and PostgreSQL refuses it — found by
  `LogsOnRealDatabasesTest`, which is why that test exists.
- The page asks for **no** columns while they are still the source's default, so a default select holding an
  expression survives; once somebody picks, the picked names are the table's own (a viewer never sends an
  expression). The answer says which result columns to show (`shown`), because an expression comes back under its
  alias and the page cannot work that out from what it sent.
- Row identity needed no configuration: `system.tables`' primary, sorting and partition keys — which introspection
  already reports as `key_hints` — are added to the list's select, and every column of the row goes into the detail's
  `WHERE` (owner: *"maybe instead of specifying log_id we should just use primary key and partition values"*).
- No rate limiting on the search, and no cap on how much a viewer may read beyond the guards and the page size; the
  audit event `log_search` keeps the query and the condition **verbatim** (contract 01 §4 amended, owner's choice).

### After the owner's review (same day)
Tried on the owner's own instance against a real log table, and eleven notes came back. What changed:
- **One box, one language.** The query and the raw condition were two boxes joined by an invisible AND; they are now
  one box with a chooser in front of it (`lang=sql` in the address). The other text is kept while the page is open
  but is not sent — a search is what the box says, not what two boxes said together. The SQL box is the code editor
  in a one-line variant (no gutter, Enter runs, a paste of several lines becomes one), which `ui/CodeEditor` now
  offers as `singleLine`.
- **The row it reads as.** The time range and Run moved out of the header to follow the box; the search icon in
  front of the box is gone; the source is a chip with its own prefix, as the column picker is, instead of a select
  of a fixed 220 px; the sort is one arrow instead of two labelled segments.
- **The chart.** One bar per 14 px instead of per 6, and the bar under the pointer says what it counts — the
  instant, each severity, the total, and what dragging does. The legend under it is gone with it (owner): the hover
  names the colours, and so does the dot in front of every row. A little air above the bars, which the second query
  box used to provide. Still HTML bars: the reasons in contract 07 §5a hold.
- **The list.** The row under the pointer is marked, and a column is as wide as its own values need rather than
  taking an equal share, with the end edge of each heading a drag handle (`ui/WidthHandle`, shared with the detail
  panel's own edge). A cell never wraps and carries its value as its tooltip.
- **Air above the bars** (the second query box used to provide it), and the **values of the row detail on the
  baseline of their names**: the value cell inherited the page's own line box, four pixels taller than the key's,
  which dropped every value half a line; and the chevron's slot, when it was in the flow, was what the row took its
  baseline from — it hangs out of flow at every level now, one gutter in the padding beside the name.
- **The axis.** `Formats.timeAxisLabel` reads a wall-clock time written as if it were UTC — what the chart layer
  hands it — and the histogram was giving it the instant itself, so the axis was labelled in UTC while every row and
  the tooltip were in the user's zone. It goes through `wallClockMs(…, zone)` now (owner, same review).
- **The row detail.** A foldable key keeps its name in line with the others — the chevron hangs in the margin at the
  top level and takes a slot of its own deeper down — a key sits at the top of a value several lines tall, the
  children of a key are no longer indented twice, and **any text that reads as JSON** is shown as a tree, not only a
  `Map` or a `jsonb`: the column type does not say which text is a document, as the owner's `fare` column showed.

### Second round of notes (same day)
Tried again on the owner's instance, six more notes. What changed:
- **Softer bars.** A bar is painted in its severity's colour mixed halfway into the surface. It is the largest area
  on the page and sits right above the rows it is read with, where the full data colour of contract 07 §1 shouts;
  the 6 px dots that name a severity keep it, because a mark that small has to.
- **A shorter plot and more air under the search row**: 96 px instead of 120 (72 below 1024), and 16 px above the
  bars instead of 8.
- **The loading page.** The chart's stand-in was `PanelSkeleton`, six lines the width of rows — above a list whose
  own stand-in is six such lines, with the busy line between them, which read as one messy page. It is one quiet
  block the size of the plot now, in the plot's own padding, with the axis row kept empty so nothing moves when the
  counts arrive.
- **The spare width is one cell, not the columns.** `min-w-full` stretched the table to the page and `table-fixed`
  handed the spare pixels back to the columns, so a column that was dragged narrower took them again: it could only
  ever be widened, which is what the owner hit. The columns are given exactly their own widths and what is left goes
  to one filler cell at the end of every row, so the rows still reach the end edge — the owner asked for the lines
  back after the first try, which had the table stopping where the columns did. The filler opens its row like the
  cells do: the middle of a row is often over it, and the browser test caught that immediately. A column may now go
  down to 40 px. The measured widths were also a few characters short — a monospace character at
  `text-xs` is 7.22 px, not 7, and the severity dot in the first cell was unaccounted for, so the instant truncated
  in the column measured for it.
- **A wider detail panel**: it opens at 620 px, where a nested document is readable before anything is dragged.
- **A key over its children.** A folded key says what it holds beside its name, where every other value is read; an
  open one now gives its children a block of their own under the name, indented. Several keys deep in a column
  150 px from the end of the panel was not a document anybody could read.

### Third round (same day)
- **`warn` is orange** (`--severity-warn`, #da960f), the one severity that is not a data colour: the palette's
  yellow read as gold beside the red and blue of the other levels (owner). It is under the palette's contrast floor
  on the light surface, which it may be here because a severity is never carried by colour alone.
- **The rows reach the end edge again** (above), and the filler cell that holds the spare width opens its row.
- One bug found while checking it: the plot's width was measured in an effect declared **after** the one that runs
  the first search, so which of the two reached the request first decided the first histogram's interval — six bars
  over half an hour, or ninety. It is measured before the first run now, and the effect that follows the page's width
  is for the runs after it.

### Not verified
Not tried on a real log table of the owner's own instance. Not checked on a touch device (the drag uses pointer
capture, which is right in principle but was exercised only with a mouse), in Italian, or in a dark theme. The MCP
server has no logs tool and saved searches are addresses only, both out of v1 by decision.
