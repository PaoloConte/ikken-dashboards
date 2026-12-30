# 0031 — *Show logs* on an issue rewrites its condition's query into a query of the rows

**Status:** accepted (2026-11-06; built the same day, amended the same day with point 5). The destination, the
disabled-with-a-reason button, one query per signal and the columns of point 5 are the owner's decisions of that
day; the rewrite rule of point 2 is Claude's, within them.

## Context
*Open in Explore* on an issue (contract 09 §8) hands Explore the condition's query. That query buckets by itself
(§2): it shows how many errors a minute, not the errors. The owner asked for a second button that builds, on its
own, a query of the lines behind the issue (2026-11-06).

A condition is free SQL and nothing else: no log source, no structured filter, nothing that names the table apart
from the statement. What the issue does carry is the condition, the values of each signal (group column → value),
and its range (`alertInvestigationRange`).

Rejected:
- **A link to the logs page**, `source=…&where=…`: it needs a source, which a condition does not have and would have
  to be guessed from the table; the logs page's `where` is limited to 1000 characters; and the condition's own
  `{{from}}`/`{{to}}` predicate would have to be cut out of its `WHERE`, the logs page bringing its own range. The
  owner chose Explore, where the `WHERE` can be kept as written.
- **A source or a "rows query" field on the condition.** Precise, but it asks every author to write the query twice,
  and every existing condition would have none.
- **Parsing the SQL** — for the reasons of ADR 0030.

## Decision
1. **Explore, with the condition's own SQL rewritten on the server** (`GET /api/alerts/issues/{id}/rows-queries`,
   editors and admins, as Explore is). The page asks once when it loads; each condition of the issue gets either
   its queries or a refusal.
2. **The rewrite** (`ConditionRows`, on the lexer of contract 03 §2 and the parenthesis depth: only top-level words
   count, never one in a string, a comment, a quoted name, `{{…}}` or parentheses):
   - `{{interval_seconds}}` is written as the window first, as *Open in Explore* does;
   - the text from the top-level `FROM` to the first `GROUP BY`, `HAVING`, `ORDER BY`, `LIMIT`, `WINDOW`,
     `QUALIFY`, `SETTINGS`, `FORMAT`, `OFFSET`, `FETCH` or `;` is kept **verbatim** — the table, its joins, `FINAL`,
     `PREWHERE`, and the `WHERE` with its `{{from}}`/`{{to}}`, which Explore's time picker then drives;
   - the `SELECT` list becomes `*` — or the columns of point 5 —, the original `WHERE` goes inside parentheses (an `OR` in it stays an `OR`), and
     each group value is one more `AND (expr) = 'value'`, where `expr` is what the `SELECT` list names the column by:
     `col`, `t.col`, `expr AS col`, or `expr col`; with a `SELECT *` the column itself;
   - each piece starts on a line of its own, so a `--` comment ending the author's text cannot swallow it;
   - the values become the database's literals through `DataSource.inline`, `{{from}}` and `{{to}}` left standing;
   - `ORDER BY <instant> DESC` when exactly one log source of the connection names the table, its
     `timestamp_column` being then known; otherwise no order, the condition's time column being a bucket.
3. **What it cannot read, it refuses, and the button says why** — disabled, the reason as text beside it (a
   disabled button's `title` is not shown everywhere): a statement not beginning with `SELECT` (a `WITH`), a
   top-level `UNION`/`INTERSECT`/`EXCEPT` after the `FROM`, no `FROM`, `FROM (` a subquery, SQL the lexer refuses, a
   group column the `SELECT` list does not name, a connection that cannot be opened. **A group column is never left
   out**: the rows would be other signals' too, shown as this one's.
4. **One query per signal** (owner): the *Show logs* of the Investigate panel has every signal's rows — a per-signal
   issue's, its own signal's — and each row of the breaching signals has its own button.
5. **The columns, when the table is known** (owner, 2026-11-06, after using the `SELECT *` of the first cut): when
   the one log source of point 2 names the table, the list is the columns that identify a row — the source's
   instant, then the table's primary, sorting and partition key, as ADR 0030 point 5 counts them — followed by every
   column of the table whose name the condition's code holds anywhere (its `SELECT`, `WHERE`, `GROUP BY`; not a
   string or a comment), in the table's order. A table no log source names stays `SELECT *` (owner), as does a
   `FROM` part that reads more than one table (a top-level `JOIN` or comma), where a bare name can be ambiguous, and a
   catalogue that does not answer.

## Consequences
- The rows of a log source's table carry every column that identifies a row (point 5), so the row detail of ADR 0030
  opens the whole line with no note; another table's are a `SELECT *`, which gives the whole line by itself.
- A name of the condition that only happens to be a column's — an alias `value` over a table with a `value` column —
  brings that column along: one column too many, never one too few.
- **What the rule cannot tell.** An alias used in the original `WHERE` (ClickHouse allows `WHERE t >= …` with `t`
  defined in the `SELECT`) is no longer defined once the list is `*`: Explore shows the database's error, not wrong
  rows. A group value compared as a string with a column of another type relies on the database converting the
  literal (both do for numbers); a value whose text does not round-trip, such as a formatted date, matches nothing.
  A join returns the joined rows, and a CTE is refused rather than inlined.
- No `LIMIT` is added: Explore's own row limit applies (contract 03 §5) and the result says when it cut it.
- The conditions and signals are those the issue page lists: a closed issue no longer holds its breaching signals,
  so it has the unfiltered query only.
