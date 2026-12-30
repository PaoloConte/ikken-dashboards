# 08 — Logs exploration

**Status:** built 2026-09-20 (M17). Decided inputs: ADR 0025 (the page is open to viewers, the raw SQL condition
included, and a row is identified by the table's own key) and the owner's answers of that day. The query language
and the SQL it becomes are specified here; contract 03 §2a says how a statement `core` writes stays injection-safe.

A **source** is what a log table means. A connection says where the database is; a source says which table, which
column is the instant, which columns to show, which one holds the message — so that a search can be built without
writing SQL and without knowing the table.

## 1. The Source entity

| Field | Rule |
|---|---|
| `id`, `slug` | A slug made once from the name, by the rule of ADR 0024; both are accepted as a reference |
| `name` | Unique, at most `MAX_NAME_LENGTH` |
| `connection` | A connection id **or** slug; not a foreign key, so deleting a connection leaves the source in place, as it leaves a saved query |
| `data_type` | `log` only; stored so that traces, metrics and sessions can follow without a migration |
| `schema`, `table` | ClickHouse database / PostgreSQL schema, and the table in it |
| `timestamp_column` | Orders the rows and buckets the histogram; a `date` or `datetime` column |
| `default_select` | Column names, or expressions with an alias (`attrs['host'] AS host`), that the list selects when nobody picked columns; at least one |
| `body_column` | What a search term with no field looks in; a text column. Without it a bare term is refused |
| `severity_column` | Colours a row and stacks the histogram |
| `service_column` | Shown as a badge on a row |
| `facet_columns` | The columns the page offers values of, to tick (§3c). **Absent = automatic**: the ones the datasource names (contract 04 §3). An empty list = none. Each must be a column of the table (`unknown_column`, on `facet_columns[i]`); repeats are dropped |
| `is_default` | The source the logs page opens on when the address names none (owner, 2026-09-22). **At most one source has it**: saving one that does takes it from whichever had it, in the same transaction. With none, the first by name opens, as before. Only an admin sets it; everyone is told which source it is, the page needing it |

`(connection, schema, table)` is deliberately **not** unique: two views of one table with different default selects
are legitimate.

**Saving checks the table against the database it names**, as saving a connection tests it (contract 04 §4): a
source whose columns do not exist would otherwise fail later, on the page, for everyone. Field errors, all of
contract 06 §5: `unknown_table` (`table`), `unknown_column` (the field that names it), `wrong_column_type`
(`timestamp_column` must hold an instant, `body_column` text), `invalid_expression` (`default_select[i]`, carrying
the database's own words). Every entry of `default_select` is asked of the database with
`SELECT <entries> FROM <table> WHERE 1 = 0`; one statement usually settles it, and only when the database refuses is
each entry asked on its own, so the answer names the entry that is wrong. A source cannot be saved while its
database is unreachable.

Administration is admin-only (`MANAGE_SOURCES`); listing and reading columns are open to every role
(`LIST_SOURCES`, ADR 0025). Deleting a connection a source names needs `?confirm=true`, like a connection that
dashboards use.

### 1.1 What identifies a row

The columns introspection reports as `primary_key`, `sorting_key` or `partition_key` (contract 04 §3), plus the
source's instant. Nothing is configured: this is what the table itself says. `sampling_key` is left out, being a
function of a key column rather than a column of its own.

The list selects those columns beside the picked ones, because the next page's cursor and the row detail are built
from them. A table with **no** key at all is read whole (`SELECT *`), so that clicking a row still needs no second
statement.

A log table's key is rarely unique, so the detail reads the first row that matches it (ADR 0025).

## 2. The query language

The part of Lucene that means something against a SQL table. `AND`, `OR`, `NOT` and `TO` are operators only in
**upper case**, as in Lucene.

```
query      := orExpr
orExpr     := andExpr ( (OR | '||') andExpr )*
andExpr    := unary ( (AND | '&&')? unary )*        -- an absent operator is an implicit AND
unary      := (NOT | '!' | '-' | '+')* primary
primary    := '(' query ')' | clause
clause     := field ':' value | value               -- no field = the source's body column
value      := PHRASE | WORD | range | comparison
range      := ('[' | '{') bound TO bound (']' | '}')
comparison := ('>' | '>=' | '<' | '<=') (WORD | PHRASE)
```

Deliberate differences from Lucene, each of which a person would otherwise be surprised by:

- **Two clauses beside each other mean AND**, not the OR of classic Lucene. That is what a search box implies and
  what every log tool of this class does.
- `+` marks a clause required, which is already what AND does here, so it is accepted and does nothing. `-` is `NOT`.
  A double negative is the plain term.
- **Only the first `:` of a term separates the field from the value**, so `timestamp:2026-09-20T17:27:39Z` is one
  value and needs no escaping.
- A `-` or `+` inside a word belongs to it (`date:2026-09-20`); one that starts a term is the operator, and one
  directly before a number is its sign (`delta:>-5`).
- Refused where they stand, each with the offset of the characters that caused it: `~` (fuzzy and proximity), `^`
  (boost), and a term wrapped in slashes (a regular expression). A slash elsewhere is an ordinary character, so
  `path:/api/v1` searches.
- `\x` is a literal `x`, so `\*` is a star and not a wildcard. A quoted term is never read as a wildcard.

### 2.1 Fields

The whole dotted text is tried as a column name first, because ClickHouse nested columns really are named `a.b`;
failing that, the part before the first dot must be a column that holds attributes — a ClickHouse `Map` or `JSON`, a
PostgreSQL `jsonb`, `json` or `hstore` — and the rest addresses a key. Which columns those are is **read from
introspection**, not configured (contract 04 §1a).

A **flat** map (ClickHouse `Map`, `hstore`) takes the whole dotted tail as **one key**, so `attrs.a.b` means the key
`"a.b"`. A **nested** value (`JSON`, `jsonb`) takes the path, so the same text means `a → b`. Both are stated here
because the same query reads differently on the two databases.

Lookup is exact and case-sensitive on both. `attrs:value` is refused — it would ask whether the whole map equals
something — while `attrs:*` asks whether it has anything at all.

### 2.2 What each construct becomes

`C` is the column, quoted by the datasource, or the attribute access; `{{qN}}` is a minted placeholder (contract 03
§2a); `T` is the column's normalized type (contract 03 §9).

| Written | SQL |
|---|---|
| `f:word`, `f:"phrase"` | `C = {{q}}`, the value typed from `T`; a text that is not of that type is refused with the term's offset |
| `f:word` on a column of type `other` | the column as text, then `= {{q}}` |
| a term with no field | a case-**insensitive** look inside the body column |
| `f:val*`, `f:v?l` | `C LIKE {{q}}`, with `*`→`%`, `?`→`_`, and the person's own `%`, `_` and `\` escaped; a non-text column is refused |
| a wildcard with no field | the same, ignoring case |
| `f:*` | `C IS NOT NULL`; `1 = 1` for a column that cannot be null; the key test for an attribute |
| `f:[a TO b]`, `f:{a TO b}` | `>=`/`<=`, `>`/`<`; always bracketed, so a range inside an `OR` binds as it reads |
| `f:>100`, `f:<=9` | one end of the same |
| an attribute equality | **the key test, then the comparison**: ClickHouse answers `attrs['missing']` with the value type's default — an empty string — and not NULL, so without it `attrs.foo:""` would match every row that lacks the key |
| an attribute compared with a number | through the datasource, which never fails on a value that is not one: such a row simply does not match |
| `NOT x` | `NOT (x)` |

**Writing a term back.** The buttons a value of the row detail carries (contract 07 §5a) build their terms with
`logTerm` in `shared`: the value is always a **quoted phrase**, so a colon, a space or a star in it is part of the
value and not syntax, and a field name is escaped wherever one of its characters would otherwise be read as an
operator — including a name that *is* `AND`, `OR`, `NOT` or `TO`. `core` asserts that what is written there parses
back to the field and the value it was built from, so the writer and the parser cannot drift apart. A key holding
the language's own `.` is not addressable under a nested column and is not offered.

**Case sensitivity, stated once because it is not guessable:** a field's value matches case-**sensitively**; a term
with no field matches case-**insensitively** inside the body column. That mirrors Lucene over keyword fields plus a
full-text body.

**NULL.** A person writing `NOT f:x` expects the rows where `f` is absent. SQL does not give that: `NOT NULL` is
NULL, which a `WHERE` reads as false on both databases. Every **leaf** over a nullable column, and every attribute
access, therefore reads its NULL as false, and `NOT` stays a plain `NOT (…)`. Only the leaves, so the SQL a person
reads through `View query` stays legible.

## 3. The three statements

Each is text with minted placeholders and the built-ins `{{from}}`, `{{to}}` and `{{interval_seconds}}`, run through
the one query pipeline of contract 03 §1.

**The list.**

```sql
SELECT <instant, the picked columns, the table's key columns>
FROM <schema>.<table>
WHERE <ts> >= {{from}} AND <ts> < {{to}}  -- one window of the range, below
  AND (<the query as SQL>)        -- omitted when the query is blank
  AND (<the raw condition>)       -- omitted when it is blank
  AND (<the keyset>)              -- omitted at the edge of a window
ORDER BY <ts> DESC                -- or ASC
LIMIT {{qN}}                      -- the request's limit (at most LOG_PAGE_SIZE) + 1
OFFSET {{qM}}                     -- only while stepping over one instant
```

**What the list may select** (owner, 2026-09-21; deeper keys 2026-12-17): a column of the table, and a **key at any
depth** under a column that holds attributes, written `attrs.host` or `attrs.pricing.unitPrice` and selected as
`<the access> AS "attrs.pricing.unitPrice"` — so it comes back, is shown and is searched under the one name. Every
key is a bound value, never text in the statement (a ClickHouse `JSON` key is bound as a name, `03` §2a). The whole
dotted text is a column name first, and the tail is read as a field of the query language is (§2.1): a flat map
takes it whole as one key, a nested value as a path, no step of it empty. A path of two steps or more is **for
showing only** — the search is offered down to the first level (contract 12) — and is read as text, a string without
its quotes and an object as its JSON: on ClickHouse also **inside a first step holding text with JSON in it**
(`if(dynamicType(…) = 'String', JSONExtract…(toString(…), …), toString(<path>))`), which is how a shipper writes an
object whose keys are too many to become paths; on PostgreSQL the `jsonb` path only, since reading text as `jsonb`
fails the whole statement on one value that is not JSON and PostgreSQL 14 has no way to test it first. A key no row
has is an empty column. A picked entry that is neither is dropped, as an unknown column is — a viewer picks from
what the table has, never an expression of their own (ADR 0025). A table with no key is read whole (§1.1), and the
picked keys are selected beside the star, being the one thing it does not bring.

`LIMIT` is written into the statement rather than left to the guard's row limit: `ORDER BY` is a blocking operator,
so without it the database would sort every matching row before the guard could stop it. One row more than the page
is asked for, and a row too many means there is more. The guard sits **above** the limit, so `truncated` never fires
on a full page.

**Windows** (owner, 2026-09-23, as HyperDX does). One statement over a whole range sorts every row that matches
before returning the first, and on a table not sorted by its instant that is the whole range read: a selective search
over three days timed out where the histogram of the same search, reading three columns, did not. So a request reads
**one window** of the range: newest first, the last minute, then 15 minutes, 6 h, 6 h, 12 h, and 24 h at a time until
the range is covered, the last cut to fit; oldest first, the same widths from the start onwards. The cursor names the
window (`window`, counted from where the list starts) and, inside it, the keyset below, absent at a window's edge. A
window with more rows than asked for answers a cursor in the same window; one with fewer answers a cursor at the edge
of the next, and the last window none. So an answer can be short or empty and still go on: the page asks again, each
time for only the rows it still lacks (`limit`), until it has a page or the cursor is gone, and shows each answer's
rows as they arrive. Every request after the first names the **absolute** range the first answer resolved, because a
relative range moves while the windows are read and they are cut from it.

**Paging** is a keyset, not an offset over the result: an offset re-scans, and rows arriving meanwhile make it skip
or repeat. A log table has no column that is unique, so neither naive form works on its own — a strict `<` drops the
other rows sharing the boundary instant, and `<=` reads them again and can loop. The instant is therefore included
and the cursor's `skip` counts how many rows of it the pages so far have shown, so a run of rows sharing one instant
is walked through. That offset stays inside one instant, never over the result. Past `MAX_LOG_SKIP` the search stops
and says the table has no key to tell those rows apart (`too_many_equal_instants`).

**The row detail.** `SELECT * FROM <table> WHERE <each key column> = {{q}} LIMIT 1`, the values being those the list
showed. Only the columns introspection names as key columns are read from the request, so nothing a caller sends
reaches the statement on its own. A column of normalized type `other` — a `jsonb`, a `Map`, an array — is asked
about **only when it is part of the key**: there is no comparable form of one to bind against, and PostgreSQL
refuses `jsonb = text` outright. It costs nothing, because such a column tells two rows of one instant apart no
better than the ones beside it, and it is only ever in the request at all when the table has no key and the list
read it whole (§1.1).

**The histogram.** The same `WHERE` without the keyset, `count(*)` grouped by `timeBucket(<ts>, {{interval_seconds}})`
and, when the source declares a severity column, by it. The bucket width comes from the ladder of contract 03 §4;
the page sends `max_points`. Buckets with no rows are left out, and the page fills the gaps from the resolved
`from`, `to` and `interval_seconds` the answer carries — rendering a sparse answer directly would silently compress
the gaps. The page counts it in the same windows, newest first (`window`, and `next_window` in the answer), each in
the buckets of the whole range, and adds each answer to the bars on screen; a bucket two windows share comes back
from both, and the page sums the two parts. Without `window` the whole range is counted at once.

**Guards** (contract 03 §5): the list 60 s / 1 000 rows (owner, 2026-09-23), the histogram 30 s / 5 000, the row 10 s / 10. The list and
the histogram read the result cache and Run bypasses it (`refresh`), as a dashboard panel's manual refresh does;
the cursor and the window are part of the key, so a later page simply never hits. The guards apply to each window.

### 3a. A link to one line

The row detail carries **Copy a link to this line** (owner, 2026-09-21). The address it copies is the search as it
stands plus `row=<json>`, holding the same values a click sends to the row statement — every column the list read,
not the table's key alone. That is the point of it: a log table's key rarely tells two rows of one instant apart
(§1.1), so a link naming less would open whichever of them the database answered with first. Such a link is long,
and deliberately.

Opening one runs the search and looks the line up **beside** it, not in it: the lookup is the same statement a
click makes and needs no list, so the line opens even when the page around it does not show it. When one of the
rows does turn out to be it, it is marked, which is what lets the arrow keys step on from it (contract 07 §5a).
`row` is read once, when the address is taken over, and is not written back — the address then reads as the search,
as it did before.

The statement needs the source's instant among the values to prune with, and rejects a request without one; a link
always carries it, since the list selects the instant first whatever else is picked. A line the table no longer
holds — merged away, dropped — is said to be **gone**, which is not the same as a search that failed.

### 3b. Carrying a search on into Explore

The Run button carries a menu, and its one entry opens **the list's own SQL, with its values in it**, in Explore
(owner, 2026-09-21). A log search is written in the short language and read as SQL only here, so this is where a
question that has outgrown the page is carried on — grouped, joined, counted — instead of being written again from
memory. It is the statement of the search that ran, which is why the entry waits for one: there is no SQL before
the values are bound, and the page does not write a second one of its own.

**The range is handed over as a range**, not as two instants (owner, 2026-09-21): `{{from}}` and `{{to}}` are left
standing in the text — `DataSource.inline` keeps the names it is given (contract 04) — and Explore is opened on the
range the search ran over, so its time picker goes on driving the query the way the logs page's did. The statement
that *ran* bound them like every other value; only the text handed on says `{{from}}`. Nothing else is kept: the
query's own values are literals, as they are in a panel's **View query**, because there is nothing in Explore that
would give them a value again.

Explore is editors' (contract 01 §3), so the menu is not shown to a viewer at all. It needs the source's
connection, which the sources API gives to whoever may list connections and withholds from a viewer (contract 06
§3): an editor can already read every connection there, so it tells them nothing new.

### 3c. Facets

The page lists, beside the search, the values of a few columns with how many rows of the range hold each, and a
checkbox to keep only the rows of a value (owner, 2026-09-23, from HyperDX's filter pane). Owner decisions:

- **Which columns**: the source's `facet_columns`, or when it lists none, the ones its datasource names. On ClickHouse
  those are the `LowCardinality` text columns — the table's author already declared them to have few values; the
  body column is left out. PostgreSQL declares nothing of the kind, so there it is the list or nothing.
- **The ticks stand beside the box**, not in it: a request carries `facets`, `{ column: [value, …] }`, and they are
  ANDed with the query and the raw condition. This departs on purpose from "one box, one language" (M17): the ticks
  are visible as ticks, and their number stays on the pane's toggle while it is closed, so they are never an AND
  nobody can see.
- **The values are those of the range alone**: the query, the raw condition and the ticks do not change them, so
  the list does not move while a search narrows.

**The condition.** One column's values are ORed, the columns ANDed. Each is written as the query language would
write it — `app:"a" OR app:"b"`, every value a quoted phrase, JSON null as `NOT app:*` — and goes through the same
translator (§2.2), so its values are typed from the column, minted and read against NULL exactly as a typed term's
are. It applies to the list and the histogram, so it is in the SQL a search hands to Explore (§3b). A column the
table does not have is `unknown_column` on `facets.<column>`, a value its type cannot hold `invalid_facet_value`, and
at most `MAX_LOG_FACETS` (20) columns and `MAX_LOG_FACET_VALUES` (100) values of each may be ticked.

**The values.**

```sql
SELECT <C> AS value, count(*) AS n, count(*) OVER () AS distinct_values
FROM <schema>.<table>
WHERE <ts> >= {{from}} AND <ts> < {{to}}
GROUP BY <C>
ORDER BY n DESC, value
LIMIT {{qN}}                      -- MAX_LOG_FACET_VALUES
```

The window count runs over the grouped rows, so it is how many values there are in all, which the page shows beside
the column's name. Not read in windows: it reads one column. Guard 30 s / 1 000 rows; the result cache as the
histogram, Run reading past it.

### 3d. Attribute keys

The query box offers fields as they are typed (contract 07 §5; owner, 2026-10-25): the table's columns, which the
page has, and the keys under the columns holding attributes (§2.1), which nothing else reads, so this does.

```sql
SELECT attribute_key, count(*) AS n
FROM (SELECT <the column's keys, one row each> AS attribute_key
  FROM (SELECT <C> FROM <schema>.<table> WHERE <ts> >= {{from}} AND <ts> < {{to}} LIMIT {{qS}}) AS attribute_sample
) AS attribute_keys
GROUP BY attribute_key
ORDER BY n DESC, attribute_key
LIMIT {{qN}}                      -- MAX_LOG_ATTRIBUTE_KEYS (200)
```

One statement per such column. A **sample**: the first `LOG_ATTRIBUTE_KEY_SAMPLE` (10 000) rows of the range the
database finds, in no order — the box needs to know which keys there are, and expanding every key of every row of
a busy range is a scan of the whole column. A key only rare rows hold may be missing; it can still be typed. Each
key comes back as `steps` the language writes under the column — one key of a flat map, the path of a nested value
— with the type a term on it is read as (§2.2): a flat map's value type, text for a nested value.

The keys are those of the datasource (`04` §1a): ClickHouse a `Map`'s keys and every leaf path of a `JSON`
(`JSONAllPaths`); PostgreSQL the **first level** of a `jsonb` / `json` (it has no function answering every path)
and of an `hstore`. A first-level key holding a `.` would read as a path, so it is not offered. Guard 30 s / 1 000
rows and the result cache, as a facet's values.

**What is offered for a value** is written in `shared` and read back by `core`'s parser in a test, as the row
detail's terms are: `f:"v"`, `-f:"v"`, `f:v*`, `f:*v`, `f:*v*` (text, the value escaped), `>`, `>=`, `<`, `<=`
(a number, a date, an instant, or a key holding a number), `f:*` and `-f:*` while nothing is typed, and the known
values of a facet column (§3c) that hold what is typed, each a phrase.

### 3e. Which source a result's rows are of

A row of the **Explore** table opens the same detail panel a log line does (contract 07 §5), and reads the whole
line with the row statement of §3 when its rows are a source's rows. Explore runs ad-hoc SQL and knows nothing of
sources, so which source — if any — a result came from is answered by `POST /api/explore/log-source`, from the
statement that ran and the result's own column names (owner, 2026-11-06, over carrying a source over from the logs
page: a query typed in Explore should work too; ADR 0030). While the source is looked for and the whole line read,
three bars pulse under the row's own values (owner, 2026-12-02; an `events` panel does the same, contract 11 §1).

There is no SQL parser here, only the lexer of contract 03 §2, so this is a rule, and a strict one. A source
qualifies only when all of these hold:

1. It is on the connection the query ran on — its `connection` is an id or a slug, so both of the connection's
   names are looked for.
2. The statement **names its table**, as a whole identifier in the statement's code or quoted identifiers, never
   inside a string literal or a comment. A bare name is folded the way the dialect folds it and a quoted one taken
   as written — the inverse of `quoteIdentifier` (`shared`): PostgreSQL folds an unquoted name to lower case,
   ClickHouse keeps the case of both.
3. **Every result column is a column of that table**, or a key under one of its attribute columns as the list
   selects one (`attrs.host`, `attrs.pricing.unitPrice`, §3) — which a `GROUP BY`, an expression under an alias of its own and a join
   bringing another table's columns all fail — **unless the result carries every column that identifies a row**
   (below; owner, 2026-12-17, ADR 0041): then the rows are the table's whatever it computed besides, the line is
   looked up by the table's own columns alone, and the panel shows the line, not the computed columns.
4. **Exactly one source qualifies**: two cannot be told apart from the result.

The actor must be an editor, Explore being theirs (contract 01 §3), and a source they may not search is passed
over, the row statement refusing it a moment later. Rule 2 costs nothing, so only the tables left after it are
described, and each once however many sources name it.

**Whether the line may be read is a second question** (owner, 2026-11-06). The answer carries the columns that
identify a row of that table — the source's instant and the table's declared key, `keyColumnsOf` of §1.1 — which
the result does **not** have. Empty, and the row statement has everything the table offers to tell one row from
another, which is what the logs list arranges for itself by selecting those columns beside the picked ones (§1.1).
Anything else and the lookup would prune on **part** of the key: it would answer with the first row matching that
part — a different line, in a `SELECT` of one column almost certainly one — and nothing on screen would say so.
Worse, the statement is the row statement, not the reader's query, so that line need not even satisfy the `WHERE`
they wrote: a `SELECT timestamp … WHERE level = 'error'` could open an `info` line of the same instant. So the
line is **not** read then, and the panel names the columns the `SELECT` wants (contract 07 §5).

The rows are still that source's rows in that case — the source is reported, with the missing columns beside it, so
that the reader is told what to select rather than nothing at all. Note what this does and does not promise: with
every key column selected, the lookup prunes on everything the table declares, which is the same standard the logs
page holds itself to. It is not a promise of uniqueness — a log table's key rarely is (ADR 0025) — only that
nothing available was left out.

**A caller that names its source** (owner, 2026-12-02; ADR 0039) asks the second question alone: an `events` panel
of a dashboard (contract 02 §5.2c) carries `source`, so nothing is looked for in its statement and none of the four
rules applies — a join, an alias or a count beside the key columns changes nothing. `POST /api/logs/row-keys` answers
the source, its table and the key columns the result's columns lack, to anyone who may search that source (viewers
too, as `POST /api/logs/row`). Here an unknown source, one the actor may not search and a table that cannot be
described are refused as on the logs page; the panel then shows the row's own values, as it does with a missing key.
That the rows really are that table's rows is the dashboard author's word.

**A database that cannot answer is not an error here**: a connection that is gone or unreachable, a table that
cannot be described, SQL the lexer refuses — each answers *no source*, the panel showing the values the result
holds whatever this says. Only the right to explore and `MAX_SQL_LENGTH` are refused.

**What it cannot tell**, the owner having chosen the rule knowing it: a query over another table that shares a log
table's column names and names that table somewhere in its code passes, as does a CTE shadowing the name; and, as
on the logs page (ADR 0025), a key rarely tells two rows of one instant apart, so the line that comes back may not
be the row that was clicked. Bounded — a line of that table, or the row's own values — and never an error.

## 4. Open questions

1. `hstore` is supported because it costs a few lines; drop it if nobody has one.
2. Whether a field lookup should fall back to a case-insensitive match on PostgreSQL. Exact on both for now, for
   predictability.
3. Not built: saved searches, live tail, MCP tools over sources or searches (owner decisions, 2026-09-20).
