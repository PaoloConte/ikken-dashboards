# 03 — Query semantics

**Status:** draft for owner review (2026-09-19); §2, §3, §5, §6 and §10 corrected on 2026-09-19 from the M2 tests
against real PostgreSQL 17 and ClickHouse 26.8 (`milestones/M2-query-backend.md` Findings). *Proposed* = not yet confirmed by the owner. Decided inputs:
ADR 0008, 0009, 0013 and the owner's answers of 2026-09-19 (partial result + `truncated` flag, auto-refresh + short
TTL cache, per-user timezone + `{{timezone}}`, `{{interval_seconds}}`, empty list = no rows). Background:
`docs/spikes/0.2c-readonly-enforcement.md`; all formerly unverified statements were tested in M2.

One `core` query service executes every query: dashboard panels, filter option queries, Explore, MCP ad-hoc queries
and MCP dashboard rendering.

## 1. Pipeline

```
SQL template + variable declarations + values
  → parse placeholders (core)            → QueryTemplate
  → resolve values (built-ins, filters)  → typed bindings
  → statement gate (core, §6)
  → cache lookup (§8)
  → DataSource.execute(template, bindings, guards)   # datasource renders placeholders natively (§3)
  → QueryResult (§9)
```

## 2. Placeholders

- Syntax: `{{name}}`, optional inner whitespace; `name` matches `[a-z][a-z0-9_]*`.
- `core` uses a small SQL lexer (string literals, quoted identifiers, line/block comments, Postgres dollar quoting) —
  not a SQL parser (*Proposed*). The lexer is **dialect-aware**: each datasource declares its lexical rules
  (`SqlSyntax`: backslash escapes, backtick identifiers, `#` and `//` comments, and the rules of GoogleSQL, ADR 0038), because the same text tokenises
  differently — `'\'; COMMIT; DROP TABLE t; --'` is one string in ClickHouse and three statements in PostgreSQL. A placeholder inside a comment is ignored; inside a string literal or quoted
  identifier it is a validation error, because it could not be bound.
- A placeholder stands for **one value** (scalar or list) and can never stand for keywords or SQL fragments (ADR 0009).
  The one exception (owner decision 2026-09-21) is a `column` variable (`02` §2): it stands for a single **identifier**
  — the one a viewer chose from the filter's static option list, or, in Explore, the name the author of the query
  typed (owner, 2026-09-22): what they may write there they can write in the SQL itself. The datasource writes it as
  a quoted identifier (§3), not as a bound value. It is still injection-safe: the datasource quotes it (`04` §1a), so a value can only name an identifier,
  never break out of one. The same variable may appear several times.

## 2a. SQL the server writes itself (M17)

The logs page (`08`) is the one place where `core` generates the statement rather than running one a person wrote.
Two invariants have to survive, and both do because the generated text goes through the **unchanged** pipeline of §1.

- **Values stay bound.** `core` mints placeholder names `q0`, `q1`, … — legal names (§2) that are reserved: a
  `{{q<n>}}` written by hand in the raw condition is a field error (`reserved_variable`), so a person's text can
  never capture one of the server's values. The four built-ins stay usable there; any other name answers
  `unset_variable` as usual.
- **The lexer runs over the whole statement**, not over the generated parts alone. This is not merely convenient:
  a raw condition ending in an unterminated string (`msg = 'abc`) or a trailing `--` would otherwise swallow the
  generated `ORDER BY … LIMIT …` tail. The statement gate then splits at the first `;`, so a `;` in the condition is
  `statement_not_allowed` for free, and a placeholder inside a literal is still refused.
- **Identifiers are never placeholders.** Every column, schema and table name reaching the statement comes from
  introspection of the source's own table and is quoted by the datasource (`04` §1a). A map or JSON **key** is
  different: it is bound (`attrs[{{q3}}]`), so arbitrary key text is safe with nothing to quote. A key of a
  ClickHouse `JSON` column is bound too, but as a **name** (`column` type), which the datasource quotes as it quotes a
  column filter: `attrs.{{q3}}` renders `` attrs.`referenceId` ``, the only form that reads one path rather than the
  whole column (`04` §1a; owner, 2026-09-23).
- Sharp edge, **recorded rather than fixed** because Explore has it today: on ClickHouse the rendered SQL contains
  `{name:Type}`, so a `{x:String}` written by hand in the condition gets a "substitution is not set" error from the
  server.

The query language that becomes the condition, and the three statements of the logs page, are specified in `08`.

## 3. Types and binding

| Variable type | ClickHouse (client-v2, `{name:Type}`) | PostgreSQL (pgjdbc, positional `?`) |
|---|---|---|
| `string` | `String` | `text` |
| `int` | `Int64` | `bigint` |
| `float` | `Float64` | `double precision` |
| `bool` | `Bool` | `boolean` |
| `date` | `Date` | `date` (`LocalDate`) |
| `datetime` | `DateTime64(3, 'UTC')`, sent as `yyyy-MM-dd HH:mm:ss.SSS` (ISO `T…Z` is refused) | `timestamptz` (`OffsetDateTime` UTC; `Instant` is not supported by pgjdbc) |
| list of T | `Array(T)`; client-v2 does not serialise values, the datasource formats the parameter text itself | SQL array via `createArrayOf` |
| `column` | a quoted identifier (`` `col` ``), substituted into the SQL — **not** a parameter | a quoted identifier (`"col"`), substituted into the SQL — **not** a `?` |

Verified: strings are bound as `text` on PostgreSQL through a typed `PGobject` (pgjdbc would send `character varying`);
out-of-range ClickHouse `Date` parameters are refused by the datasource because the server silently clamps them; the
built-in names `from`, `to`, `timezone`, `interval_seconds` are valid ClickHouse parameter names; ClickHouse
parameters travel in the request body (the URL form is cut at 128 KiB).

- An optional variable without a value (`02` §3) is bound as a typed `NULL`: ClickHouse `{v:Nullable(T)}` with the
  text `\N`, PostgreSQL `setNull` with the type name, so `{{v}} IS NULL` alone is enough to type the parameter
  (verified on both).
- Lists are bound as **one array parameter**, not expanded into `IN (?, ?, …)`. This refines the wording of ADR 0009:
  the author uses the dialect's array syntax — ClickHouse `x IN {{v}}` or `has({{v}}, x)`; PostgreSQL
  `x = ANY({{v}})` (`IN {{v}}` is not valid PostgreSQL). An empty list matches no rows on both (owner decision).
- A `column` variable is rendered by textual substitution, not binding: each datasource replaces `{{v}}` with
  `SqlWriter.quoteIdentifier(value)` (`04`), and it is excluded from the parameters map (ClickHouse) and from the
  positional values (PostgreSQL). `DataSource.inline` writes the same quoted identifier. This is the only value that
  reaches the statement as text; it is bounded to an identifier by the quoting, so injection is impossible.
- Each datasource renders placeholders itself: ClickHouse replaces `{{v}}` with `{v:Type}` and sends values as
  server-side parameters; PostgreSQL replaces each occurrence with `?` and binds positionally (a variable used twice
  is bound twice). A literal `?` in author SQL (e.g. the jsonb `?` operator) would be read by pgjdbc as a parameter:
  the datasource doubles it (`??`) in code positions only, using pgjdbc's own scanner.
- Session timezone is forced to UTC on both databases (*Proposed*), so comparing `{{from}}`/`{{to}}` with
  timezone-less columns is deterministic: such columns are interpreted as UTC. Authors bucket in the viewer's zone
  explicitly with `{{timezone}}`.

## 4. Built-in variables

- `from`, `to`: absolute instants. Convention for authors: `ts >= {{from}} AND ts < {{to}}`.
  Relative ranges (`last: 7d`) are resolved **by the server at execution time**: `to` = now truncated to the cache
  TTL step (§8), `from` = `to` − duration. Month presets are calendar months back from `to` **in the viewer's
  timezone** (ADR 0018).
- `interval_seconds`: smallest value of the ladder
  `1, 5, 10, 15, 30, 60, 120, 300, 600, 900, 1800, 3600, 7200, 10800, 21600, 43200, 86400, 604800`
  that is ≥ `(to − from) / points`. `points` is what the asker can show: the web viewer sends `max_points` with each
  panel request — panel width on screen / 2 px for a line chart, / 10 px for a chart that draws bars (`02` §5.1), nothing for a table —
  bounded to 10–1000; 300 when nobody says (MCP render). **Explore sends it too** (owner, 2026-09-22), measured the
  same way on the box its result is drawn in, so a query written there buckets as it would in the panel it becomes.
  A query can override it in the document (`query.interval`: `fixed_seconds`, or `min_seconds` and / or `max_points`
  — contract `02` §4).
- A query with its own `query.time_range` (`02` §4) gets `from`, `to` and `interval_seconds` resolved from that preset
  in place of the requested range — the same way, at the same moment, in the same timezone and for the same
  `max_points` — then `query.interval` applies. The cache key holds the bound values, so nothing else changes.
- `timezone`: the viewer's IANA zone name (user preference, default from the browser). For MCP/Explore it is the
  caller's preference.

## 5. Guards (always applied, every caller)

| Guard | ClickHouse | PostgreSQL |
|---|---|---|
| Read-only | `readonly` sent with every request; the datasource reads `system.settings` — at most once a minute per connection, and again after a query the server refused; the connection test always reads it — and sends each limit only if the user may change it | `BEGIN READ ONLY` → `SELECT set_config('statement_timeout', …)` → query → always `ROLLBACK`. The timeout **must be set by a query**: PostgreSQL refuses `SET TRANSACTION READ WRITE` only after the first query, so with `SET LOCAL` the author's SQL could still switch the transaction to read-write |
| Timeout | `max_execution_time`, `timeout_overflow_mode = throw`; cancellation aborts the HTTP request (the query then disappears from `system.processes`; `KILL QUERY` needs a grant and is not used); client retries disabled | `statement_timeout` (SQLSTATE 57014) + `Statement.cancel()` + socket timeout backstop |
| Row limit N | `max_result_rows = N+1` with `result_overflow_mode = break` (overshoots by whole blocks) **and** the client counts to N+1, then aborts; `wait_end_of_query = 1` so late server errors are not lost | cursor with `setMaxRows(N+1)`; row N+1 ⇒ `truncated` |

Verified consequences:
- ClickHouse users whose profile is already `readonly = 1` refuse every other setting (even the session time zone)
  unless the admin adds `CHANGEABLE_IN_READONLY` constraints; without them only the client-side timeout and row count
  apply. Such connections are **accepted** (owner decision, 2026-09-19); the connection report flags the degraded
  guards so the admin UI can warn and show the constraint SQL. `readonly = 2` profiles accept the limits.
- A ClickHouse settings constraint with a `max` below a guard value is respected: the datasource sends the
  constrained maximum; a result longer than a clamped row limit is reported `truncated`.
- PostgreSQL `infinity` dates / timestamps and float `NaN` / `±Infinity` become JSON `null`.
- PostgreSQL 17 also refuses temp tables and `nextval` / `setval` in a read-only transaction (the spike said temp
  tables were allowed).
- The PostgreSQL datasource refuses any text that pgjdbc's own parser splits into more than one statement:
  `SELECT 1; COMMIT; INSERT …` would otherwise commit the INSERT.
- HikariCP init SQL must be committed (`isolateInternalQueries`), otherwise the first rollback undoes the forced UTC.

- Truncation: the first N rows are returned with `truncated = true`; panels show a warning badge; Explore and MCP
  report it (owner decision). Same policy for all callers; limits differ per caller.
- Default limits (*Proposed*, configurable per instance): panels 10 000 rows / 30 s; filter options 1 000 rows / 10 s;
  MCP ad-hoc 1 000 rows / 30 s; Explore 10 000 rows / 60 s (owner decision 2026-09-20: a person runs it by hand and
  waits for it, and a query moved to a panel keeps its rows). Logs (`08` §3): the list 1 000 rows / 60 s, the
  histogram 5 000 / 30 s, one row 10 / 10 s — the list's page size is in its own `LIMIT`, and the guard sits above it
  so that `truncated` never fires on a full page. Alert conditions (`09` §2): 10 000 rows / 30 s, and a cut
  result fails the evaluation instead of being reported.
- **Per connection** (owner, 2026-09-24): an admin may set a connection's own timeout and / or row limit for each of
  `panels` (incl. the panel editor and `render_dashboard`), `filter_options`, `explore`, `mcp` (`run_query` of MCP
  clients and of the chat) and `alerts` (conditions run by the scheduler, and the run that checks a condition on save, contract 09; the preview is `explore`); an empty value is the default above. Ceilings: 600 s; 100 000 rows, 10 000 for `mcp`,
  whose rows go into a model's context. Logs keep their guards. The guards are chosen once the connection is resolved;
  the result cache key holds the row limit and the connection's `updated_at`, so a change is never served stale.
  `run_query`'s `max_rows` goes up to 10 000 and is cut by the connection's `mcp` limit.
- On the log endpoints the database's own message is shown to **every** role, viewers included: they may write the
  raw condition there (ADR 0025), and without the message it is unusable.
- The real security boundary is the database: the documentation tells operators to configure a least-privilege,
  read-only DB user. The guards above are defence in depth for over-privileged users. PostgreSQL
  `dblink`/FDW/volatile functions are restricted only by grants. On ClickHouse 26.8 (verified): `readonly = 1` refuses the `url`,
  `remote` and `s3` table functions even for an admin user, and a SELECT-only user additionally lacks the
  `READ ON URL / REMOTE / S3` grants; `file()` is confined to the server's `user_files` directory.

### 5.1 Over-privileged database users (ADR 0019: warning)

"Test connection" and saving a connection run a datasource-specific check that the configured DB user cannot write
(the narrow rule of `04` §4, verified against real servers). A write-capable user is **not refused**: the connection is
saved and the admin is warned, with the SQL to create a read-only user, until the connection is saved again with a
user that cannot write. The per-query guards above stay mandatory either way.

## 6. Statement gate (*Proposed*; secondary layer, not the security boundary)

Using the §2 lexer: exactly one statement (a trailing `;` is allowed, anything after it is rejected — pgjdbc would
otherwise execute multi-statement strings); the first keyword must be `SELECT` or `WITH`; for Explore and MCP ad-hoc
queries also `EXPLAIN` (without `ANALYZE`), `SHOW`, `DESCRIBE`/`DESC`. No SQL parser dependency and no function
deny-list in the MVP.

## 7. Auto-refresh

A dashboard-level selector (`off 30s 1m 5m 15m 1h`, default from the document). The browser re-requests the visible
tab's panels at that interval; the server re-resolves relative ranges (§4). Panels in hidden tabs or a hidden browser
tab are not refreshed (*Proposed*).

## 8. Result cache

- In-memory, per server process. Key: connection id + connection `updated_at` + rendered SQL + typed bound values +
  row limit. Value: successful `QueryResult` only. Shared between users (the MVP has no per-user data permissions).
- TTL: `IKKEN_CACHE_TTL_SECONDS`, whole seconds, at least 1, default 10 (owner, 2026-11-24). Relative time ranges hit
  the cache because `to` is truncated to the same step (§4): one setting for both, so a larger TTL also makes the
  newest data appear later (with 60, at the end of each minute — a manual refresh included). The MCP authoring guide
  states the instance's value. Bounded by total size; least-recently-used eviction.
- Single flight: identical concurrent queries share one execution. One caller going away does not cancel it for the
  others; the **last** one going away does (owner, 2026-09-23), so a cancelled logs search ends its statement on the
  database, and a panel whose every viewer has left stops rather than finishing to fill the cache. A viewer
  whose connection closes has left: the read routes end their handler when the client's connection closes (`server`'s
  `cancelledWithClient`; Ktor does not do it by itself), which includes a client that only closes its sending side.
- Explore and MCP ad-hoc queries bypass the cache (*Proposed*); MCP dashboard rendering uses it. The logs list and
  histogram read it, and a manual refresh bypasses it, as a dashboard panel does; a page's cursor is part of the key,
  so a later page simply never hits.
- A **manual refresh** by any viewer bypasses the cache and refreshes the entry; auto-refresh uses the cache
  (ADR 0018).

## 9. Result and errors

`QueryResult`: `columns` (name + normalized type: `string int float bool date datetime other`), `rows`, `truncated`,
`duration_ms`, `cached`. Datetimes travel as UTC instants and are rendered in the viewer's timezone by `web`.
All numeric values travel as JSON numbers; precision loss above 2^53 / for wide decimals is accepted (owner decision).

**Inlined SQL** (owner decision 2026-09-20): every dashboard panel outcome, result or error, also carries the query
with each placeholder replaced by a literal of the dialect that has the bound value (`DataSource.inline`, `04` §1) —
ClickHouse `toDateTime64('…', 3, 'UTC')`, `toDate('…')`, `[…]` (empty: `CAST([] AS Array(T))`), `NULL`; PostgreSQL
`TIMESTAMPTZ '…'`, `DATE '…'`, `ARRAY[…]::t[]`, `NULL::t`; negative numbers parenthesised. It is for people to read
and paste into a database client, **never executed**: execution stays bound (§3). Tests run it on both databases and
compare its rows with the bound query's. Absent when the query never had its values (unknown connection, invalid
template, statement gate, unset variable). Every role sees it, viewers included.

Error kinds (kotlin-itsok error type in `core`): `InvalidTemplate`, `UnsetVariable` (names the filter),
`StatementNotAllowed`, `ConnectionNotFound`, `ConnectionFailed`, `Timeout`, `Busy` (the connection's places were all
taken until this query's own time limit ran out; nothing reached the database, `04` §5), `ReadOnlyViolation`,
`DatabaseError`.
Database error messages are shown to editors/admins and MCP (they need them to fix queries); viewers get a generic
message (*Proposed*).

## 10. Prototype tests (from spike 0.2c) — all executed in M2, results folded into §3 and §5

(a) ClickHouse `readonly` + app settings in one request, incl. a user profile that is already readonly;
(b) PostgreSQL `SET TRANSACTION READ WRITE` after the first statement; (c) `nextval` in a read-only transaction;
(d) client-v2 `List` → `Array(T)` and datetime parameter formats; (e) pgjdbc multi-statement behaviour;
(f) ClickHouse N+1 truncation detection with block-granular `break`.

## 11. Open questions

1. Confirm the *Proposed* items (lexer-only gate, forced UTC session, month presets, `target_points`, default limits,
   error visibility). The cache TTL is settled in §8.
2. Server-side downsampling: postponed (ADR 0018).
