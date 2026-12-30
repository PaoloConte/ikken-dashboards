# Logs

The Logs page searches a log table with a short query language, or with a line of SQL, over a time range. It is
available to **everyone who can log in**, including viewers.

Before it can be used, an administrator adds a **source**: which table holds the logs and what its columns mean.
Until then the page says "No sources".

## Searching

1. Pick the **source** and the **time range**. The range is the same picker as a dashboard's, and it is what makes a
   log search fast: a log table is usually ordered and partitioned by time, so a narrow range reads little.
2. Type a query and press Enter, or **Run**. Leave it empty to see everything in the range.
3. The bars above the list count the matching lines per time bucket, stacked by severity when the source has one.
   Put the pointer on one to read what it counts: the time, and how many lines of each severity are in it. **Drag across them** to narrow the range to what you dragged over;
   Escape while dragging cancels it.
4. Click a line to see the whole row, with every column the table has that holds a value, not only the ones on
   screen (a null, an empty text, list or map is left out). Maps, JSON and
   any column whose text is JSON are shown as a tree: a folded key says how much it holds beside its name, and an
   open one lists its keys underneath. Escape closes it; its left edge can be dragged to make it wider or narrower.
   Beside a value, buttons add it to the search ("Add … to the search"), exclude it ("Exclude this … from the
   search"), search for it alone ("Search only this …") or show it as a column ("Show … as a column"). **Copy a link
   to this line** copies an address that opens the search with this line open.
5. Scrolling to the end of the list loads the next page ("Loading more lines") — 200 lines at a time, up to ten
   pages. Beyond that the page says "Narrow the range or add a filter to reach older lines."

**Filters**, the pane on the left, lists columns with few values — `app`, `level`, `env` — each with the values the
time range holds and how many lines have each. Tick a value to keep only its lines: values ticked in one column are
either-or, and ticks in different columns must all hold, together with whatever the box says. The values and their
counts are those of the whole range and do not change as you tick or search. **Clear** beside a column, or **Clear
all**, takes the ticks off. The button in front of the source hides the pane and says how many values are ticked
while it is hidden; below 1024 px it opens the pane over the page instead.

**SELECT** picks which columns the list shows; the timestamp is always the first and cannot be removed. Each column
is as wide as its own lines need, and the table stops where its columns do; drag the right edge of a heading either
way to change one, or use the arrow keys once it has the focus. The arrow beside the pickers sorts
by the source's timestamp column — down for the newest first, up for the oldest.

Everything that ran is in the address bar — the language and the ticks included — so a search can be copied to somebody else,
bookmarked, and survives a reload or the browser's back button. The one exception is an SQL condition longer than
1,000 characters, which is left out of the address.

Editors and administrators can carry a search on in Explore: the arrow beside **Run** ("More with this search") has
"Explore query", which opens the search's own SQL there. It is available once a search has run ("Run it first").

## The query language

The box is written in one of two languages, and the chooser in front of it says which: **Lucene**, the short
language below, or **SQL**. It is one or the other — never both at once — so what a result came from is whatever the
box says. Switching keeps what you typed in the other one until you leave the page.

A subset of the Lucene syntax, turned into SQL for the source's database. The ⓘ button at the end of the box shows
the table below without leaving the page.

While you type, a list under the box offers what can come next: the columns and attribute keys that match what you
typed, and once there is a `field:` the forms of the value — equals, is not, starts with, ends with, contains, more
or less than (for numbers and dates), has a value or none — plus the values the facets know. Move with the arrow
keys and take one with Tab, or with Enter once you have moved onto it; Enter otherwise runs the search. The
attribute keys come from a sample of the time range, so a key that only a few lines carry may not be listed; you can
still type it. Values are always sent as parameters, so
nothing you type here can change the shape of the query.

| You write | It means |
|---|---|
| `timeout` | the text appears in the source's message column, in any case (`Timeouts` matches too) |
| `"timed out"` | that phrase appears in it, in any case |
| `level:error` | the column `level` is exactly `error` |
| `attrs.host:web-1` | the key `host` of the attributes column is `web-1` |
| `service:search*` | starts with `search` (`?` is one character) |
| `attrs.latency:>250` | more than 250 — also `>=`, `<`, `<=` |
| `status:[400 TO 499]` | between the two, ends included (`{400 TO 499}` excludes them) |
| `attrs.user_id:*` | the key is there at all |
| `level:error AND service:search` | both — `OR` and `NOT` as well (only in capitals; `&&`, `\|\|` and `!` mean the same), and `AND` is implied between two terms |
| `+level:error -service:cron` | the same as `AND` and `NOT` |
| `(a OR b) AND c` | grouped; `NOT` binds tighter than `AND`, which binds tighter than `OR` |

A value with a space, a colon or a bracket in it goes in quotes: `message:"no route to host"`. A `\` escapes the
next character. `~` (fuzzy), `^` (boost) and `/…/` (regular expressions) are **not** supported and are refused
rather than ignored, so that a query never quietly means something else than it says. A wildcard needs a text
column.

If a query cannot be read, the page says what is wrong and at which character, with a link that puts the cursor
there.

An attributes key that does not exist, or that holds text where a number was compared, simply matches nothing — it
is never an error.

## The SQL condition

With **SQL** chosen, the box takes a raw SQL boolean expression in the dialect of the source's database — for
example `level = 'error' AND app NOT IN ('cron', 'backup')`. It becomes the `WHERE` of the search beside its time
range, and it applies to the bars as well as to the list. Enter runs it, as in the query box. The database's own
error message is shown when it refuses the expression, because otherwise the box would be unusable.

This box is open to every role. It runs as the **database user of the source's connection**, so that user decides
what can be read — see below.

`{{from}}`, `{{to}}` and `{{timezone}}` can be used in it. Names of the form `{{q0}}`, `{{q1}}`… are refused: those
belong to the values Ikken itself binds.

## For administrators: adding a source

Admin → **Sources** → **New source**.

| Field | What it is for |
|---|---|
| Name, Slug | The name people pick from; the slug is what a shared address uses. It is made from the name once and does **not** follow it, so renaming a source keeps old links working |
| Connection | Which database the table is in |
| Default | The source the Logs page opens on. Only one source can have it: turning it on here takes it from whichever had it, and with none marked the page opens on the first by name. A shared address that names a source still wins |
| Schema, Table | The log table itself; the lists come from the connection's database user |
| Timestamp column | Orders the lines and buckets the bars. Must hold an instant or a date |
| Default columns | What the list shows when nobody picks columns. An expression needs an alias: `attrs['host'] AS host` |
| Message column | What a search word with no field looks in |
| Severity column | Optional. Stacks the bars and colours the dot in front of each line |
| Service column | Optional |
| Columns to filter by | The columns the Filters pane lists. **Chosen automatically**: on ClickHouse, the text columns declared `LowCardinality` — the table's author already said they have few values — except the message column; on the other connection types, none. Turn it off to list your own, or none at all |

Everything is checked against the database when you save, and what is wrong is said at the field that names it.

Nothing needs to be configured for the row detail: Ikken reads the table's own primary, sorting and partition key
from the database and uses them, with every other value the line showed, to find the row again.

Deleting a source does not touch the table. A connection that a source names cannot be deleted without saying so
first.

### Which database user a source should use

The Logs page, including its SQL condition, runs as the database user of the source's connection. Give that user
read-only access to **only what everyone in Ikken may see**: it is the boundary, because the condition is a raw
expression and every role may write one.

```sql
-- PostgreSQL: a user that may read one log table and nothing else
CREATE ROLE ikken_logs LOGIN PASSWORD 'change-me';
GRANT CONNECT ON DATABASE "analytics" TO ikken_logs;
GRANT USAGE ON SCHEMA public TO ikken_logs;
GRANT SELECT ON public.app_log TO ikken_logs;
```

```sql
-- ClickHouse: the same idea
CREATE USER ikken_logs IDENTIFIED BY 'change-me';
GRANT SELECT ON telemetry.logs TO ikken_logs;
```

A source can use the same connection as your dashboards, but then a viewer can read, through the condition box,
everything that connection's user can read. A connection of its own is the way to keep the two apart. See
[Read-only database users](database-users.md).

## Limits

- 200 lines a page, at most 10 pages. A search reads its range in steps, from the end the list starts at (the newest
  lines, or the oldest when sorted oldest first), and each step runs for at most
  60 seconds (the histogram's, 30).
- A query is at most 4,000 characters, the SQL condition at most 10,000.
- A search may be answered from the result cache, as a dashboard panel is; **Run** always reads the database
  afresh, so that is the way to see what has arrived since.
- A column of the Filters pane shows its 100 most frequent values; each list is read at most 30 seconds.
- Every search is recorded in the audit log with the query, the SQL condition and the ticks as they were written.
- No live tail, no saved searches beyond the address bar, and no logs tool for the MCP server in this version.
