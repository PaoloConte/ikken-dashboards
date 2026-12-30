# M2 — Query backend

**Reads:** `contracts/03-query-semantics.md` (all), `contracts/04-datasource-spi.md` (all), `contracts/01-domain-model.md`
(Connection, §3, §4), `contracts/06-http-api.md` (connections + explore rows, §5), `contracts/02-dashboard-schema.md` §2
(variables), ADR 0009, 0013, 0016, `docs/spikes/0.2c-readonly-enforcement.md`, `milestones/M1-store-auth.md` Findings
(conventions already established in code).

## Goal
An admin can create connections through the API (secrets encrypted with the master key); an editor can browse their
schema and run guarded, parameterised, read-only ad-hoc queries against real ClickHouse and PostgreSQL servers.
Dashboards do not exist yet: the query service is exercised through `/api/explore/query` and tests.

## Part A — core, store, server
- `shared`: variable types and typed values, time range (`last` preset | absolute), `QueryResult`, connection and
  schema-browser DTOs.
- `core`:
  - `Connection` model + store port; `ConnectionService` (admin CRUD; editors list id / name / type only; secrets are
    write-only; save runs `DataSource.test()` and refuses write-capable users — `03` §5.1; delete returns references
    = none yet, keep the `confirm` flow of `06` for later).
  - `SecretCipher` port (implemented in `server`: AES-256-GCM, random nonce per secret, key from `IKKEN_MASTER_KEY`
    (base64, 32 bytes) or `IKKEN_MASTER_KEY_FILE`; server refuses to start without a valid key — ADR 0016).
  - Datasource SPI of `04` §1 (`DataSourceFactory`, `DataSource`, `BoundQuery`, `Guards`), registry connection id →
    open `DataSource` (recreated on change, closed on delete).
  - Query engine of `03`: SQL lexer + `{{name}}` placeholders (§2), typed bindings and validation of supplied values
    (§3), built-ins `from` / `to` / `interval_seconds` / `timezone` with server-side resolution of relative ranges
    (§4), statement gate (§6), result cache with TTL + single flight (§8), error kinds (§9), audit line for ad-hoc
    queries with a SQL hash, never the text (`01` §4). Instance defaults of §5 / §8 as constants for now.
- `store-sql`: `connections` table + Flyway `V2`; sync test stays green.
- `server`: `/api/connections…` (incl. `test`, schemas / tables / table) and `POST /api/explore/query`; wiring of the
  datasource factories.

## Part B — `datasource-postgres` and `datasource-clickhouse`
Implement `04` for each database: settings + TLS, `test()` with version and the write-capability rule of `04` §4,
`execute` with placeholder rendering and the three guards of `03` §5, introspection of `04` §3, normalised result
types. PostgreSQL: pgjdbc + HikariCP. ClickHouse: Java client-v2 with `{name:Type}` server-side parameters.

Integration tests with **Testcontainers** against real servers must include the prototype tests of `03` §10 (a)–(f)
and the write-capability check with a read-only and a write-capable user. Docker on the dev machine needs the
workaround in `STATUS.md` Known issues (`DOCKER_CONFIG` pointing to an empty directory) — configure it for the Gradle
test task without touching the user's `~/.docker`.

Every **(unverified)** statement in `03` and `04` must end up verified or corrected: results go under *Findings*, and
contract text that turns out wrong is listed there for the owner (contracts are not edited by the implementer).

## Out of scope
Dashboards, saved queries, UI, MCP.

## Verification
`./gradlew build` with unit tests (lexer, placeholders, bindings, time range + interval ladder, gate, cache) and the
Testcontainers suites; fat jar + curl: create connections to locally started ClickHouse / Postgres containers, browse
schema, run queries with variables and a time range, see truncation, timeout, read-only refusal and a rejected
write-capable user.

## Findings
(filled in during implementation)

### Part A
Recorded on 2026-09-19. Part A is built and unit-tested against fake datasources only; nothing here was run against
a real database (Part B).

#### Verified facts
- ClickHouse lexical rules (official syntax reference, read on 2026-09-19): `--`, `#!`, `# ` and `//` line comments;
  `/* */` comments **nest**; strings accept both `''` and backslash escapes; identifiers are quoted with `"` or
  backticks and follow the same escaping rules as strings; heredoc `$tag$…$tag$` exists.
- PostgreSQL lexical rules (docs "4.1 Lexical Structure"): `''` only, backslashes are ordinary characters unless the
  string is `E'…'` (with `standard_conforming_strings = on`, the default since 9.1); `""` inside quoted identifiers;
  `--` and nesting `/* */` comments; dollar quoting whose tag is an identifier without `$` and which does not start
  right after an identifier; backtick and `#` are operator characters.
- Consequence: **one dialect-agnostic lexer is not safe.** `SELECT '\'; COMMIT; DROP TABLE t; --'` is one string for
  ClickHouse and three statements for PostgreSQL, so a lexer with ClickHouse rules would let it through the
  single-statement gate. The lexer is therefore parameterised by `SqlSyntax` (four flags), supplied by each
  `DataSource`.

#### Deviations from the spec / contracts
- **SPI addition not in `04` §1:** `DataSource.syntax: SqlSyntax` (see above). Values Part B must confirm against
  the real servers — PostgreSQL: all four flags false; ClickHouse: all four true.
- **SPI functions return `Result<T, CoreError>`**, not `Result<T, QueryError>`: `QueryError` is a sealed
  sub-interface of `CoreError` (same reason as M1: an `ItsError` belongs to one hierarchy). Extra error outside `03`
  §9: `CoreError.WriteCapableUser(readOnlyUserSql)`.
- "Typed values" live in `core` (`QueryValue`: JVM `LocalDate`, `kotlin.time.Instant`), not in `shared`; `shared`
  has the wire form `VariableValue(name, type, list, value: JsonElement)`.
- `DataSource.execute` fills `QueryResult.durationMs` (and `cached = false`); only the cache sets `cached = true`.
- The result cache exists and is tested, but no M2 endpoint uses it: Explore bypasses it (`03` §8) and panels are M5.
- `Main.kt` registers **no datasource factory yet** (`TODO(M2 Part B)`): until Part B, every connection `type` is
  answered `400 validation`.
- `DELETE /api/connections/{id}` deletes immediately; the `confirm` flow of `06` is a `TODO(M4)` in the route.

#### Choices made where the contracts are silent — open points for the owner
1. **Explore request `variables`** (`06` gives no shape): a list of `{ name, type, list?, value }`. `value`: JSON
   string / integer / number / boolean, `"YYYY-MM-DD"` for `date`, ISO-8601 instant string for `datetime`, an array
   when `list`, `null` = unset. Validation is strict (no `"5"` for an int, no `1` for a bool, non-finite floats
   refused). Variables the SQL does not use are ignored, not validated. A placeholder that is neither a built-in nor
   a declared variable with a value is `unset_variable`.
2. **Time range wire form**: `{"last": "7d"}` or `{"from": instant, "to": instant}` (`from < to`). `last` =
   count (1–99999) + unit `m h d w M`; no seconds, no years. **Month presets are counted in UTC**, not in the
   viewer's zone (`03` §4 does not say). Ranges longer than 300 × 1 week use the largest ladder step (604800).
3. `timezone` must be a JVM-known region id (`ZoneId.getAvailableZoneIds()`); offsets such as `+01:00` are refused.
   The databases' tz data may differ from the JVM's.
4. **Statement gate** (conservative): a statement starting with `(` is refused (first token is not a keyword);
   `EXPLAIN` is refused when the word `ANALYZE` / `ANALYSE` appears anywhere outside literals and comments, even as
   an identifier; an empty statement is refused.
5. A `{{` in code that is not a well-formed placeholder is `invalid_template`; inside a literal only a well-formed
   placeholder is an error.
6. PostgreSQL servers running with `standard_conforming_strings = off` would lex differently from `core`. Not
   handled; Part B could refuse such servers in `test()` or force the setting per session — owner decision.
7. **Cache bound**: 2 000 000 cells (rows × columns) in total, LRU; a single larger result is not cached. The key
   uses the SQL template + typed values instead of the rendered SQL (equivalent for one connection). Shared
   executions run in a server-owned coroutine scope, so they are not cancelled when the first caller disconnects.
8. **Connections API**: `port` is required (defaults are in `settingsSchema()`, which no endpoint exposes yet — M3
   needs one for the admin form; `04` §1 does not define `ConnectionSettingsSchema`, here it is `defaultPort` +
   `defaultTlsPort`). `type` cannot change on update. On update `password: null` keeps the stored secret, which is
   decrypted to run the mandatory test. `POST /api/connections/test` needs the password (it cannot test a saved
   connection with its stored secret). `GET /api/connections` returns one DTO whose `settings`, `created_at`,
   `updated_at` are null for editors; the decision is taken in `core` (`VisibleConnection`). No
   `GET /api/connections/{id}` (not in `06`).
9. **Errors over HTTP**: all `03` §9 kinds + `write_capable_user` answer `422` with `kind` = snake_case name;
   `write_capable_user` carries the SQL in `error.details.read_only_user_sql`. An unknown connection id is
   `404 not_found` on `PUT`/`DELETE` but `422 connection_not_found` on the schema browser and Explore.
   `connection test` answers `200` with `write_capable: true` (a report, not a failure); only saving refuses.
10. **Master key**: exactly one of `IKKEN_MASTER_KEY` / `IKKEN_MASTER_KEY_FILE` (both set = refused); the file holds
    the same base64 text. Startup fails with an `IllegalStateException` (exit code 1, stack trace on stderr) before
    the store is opened. Stored secret = base64(12-byte nonce ‖ ciphertext ‖ 16-byte tag), no key id / version
    prefix (rotation is out of the MVP). A secret that cannot be decrypted (key changed) is `connection_failed`.
11. **Audit**: `connection_created|updated|deleted` and `adhoc_query` (`user_id`, `connection_id`, `sql_sha256`,
    `duration_ms`, `row_count`, `error` = error kind class name; failed queries are audited too).
12. The registry closes a datasource as soon as its connection is updated or deleted; queries in flight on it fail
    with whatever the driver reports.
13. `DataSourceFactory.open` must not do I/O or throw (documented in the SPI); e.g. HikariCP must not fail fast at
    pool creation.

#### Verification done
`./gradlew build` green. Fat jar: without a key and with an invalid key the process exits with code 1 and the
message above; with a key it starts, applies `V2`, and answers setup → `GET /api/connections` `[]` → create with
an unregistered type `400` → Explore on an unknown connection `422 connection_not_found`.

### Part B — PostgreSQL
Recorded on 2026-09-19. Everything marked **[T]** is asserted by a Testcontainers test in `datasource-postgres`
against `postgres:17` with pgjdbc 42.7.13 + HikariCP 7.1.0 (41 tests); **[S]** was read in the pgjdbc / HikariCP
source jars of those versions. Versions checked on Maven Central: Testcontainers 2.0.5 (artifact
`testcontainers-postgresql`, class `org.testcontainers.postgresql.PostgreSQLContainer`), HikariCP 7.1.0.

#### (unverified) statements of `03` / `04` — results
- `03` §5 "`SET TRANSACTION READ WRITE` is refused after the first statement": **refuted as worded, true after the
  first *query*.** [T] `BEGIN READ ONLY; SET LOCAL statement_timeout…; SET TRANSACTION READ WRITE; INSERT` succeeds —
  `SET` takes no snapshot. After any `SELECT` it fails with `25001 transaction read-write mode must be set before any
  query`. The datasource therefore sets the timeout with `SELECT set_config('statement_timeout', …, true)` (a query,
  same effect as `SET LOCAL`), after which both `SET TRANSACTION READ WRITE` and
  `set_config('transaction_read_only','off',true)` are refused [T]. **Correction for `03` §5:** "refused after the
  first query; the guard's own timeout statement is that query".
- `03` §10 (c): [T] `nextval` and `setval` fail with `25006` in a read-only transaction.
- `03` §10 (e) / §6 "pgjdbc would execute multi-statement strings": **verified, and worse than assumed** [T]: with
  autocommit off + read-only, `SELECT 1; COMMIT; INSERT …` runs all three and the INSERT **is committed**. The
  read-only transaction is no protection against multi-statement strings, so the datasource itself refuses any SQL
  that pgjdbc's own parser splits into ≠ 1 statement (`StatementNotAllowed`), independently of the `core` gate.
- Spike 0.2c "[V] temp tables are still allowed in a READ ONLY transaction": **refuted on PostgreSQL 17** [T]:
  `CREATE TEMP TABLE` and `SELECT … INTO TEMP` fail with `25006 cannot execute CREATE TABLE in a read-only
  transaction`. (`04` §4 ignoring the TEMP privilege is therefore even safer than stated.)
- `03` §5 timeout: [T] `statement_timeout` → SQLSTATE `57014` → `Timeout`; a query that calls
  `set_config('statement_timeout','0', …)` on itself is still stopped. Row limit: [T] `setMaxRows(N+1)` +
  `setFetchSize` with autocommit off streams (10⁹-row series answered in < 5 s); no `cancel` is needed to stop at N+1.
- `03` §3 binding: [T] `OffsetDateTime` UTC → `timestamptz`; `createArrayOf` with `text/int8/float8/bool/date/
  timestamptz` elements incl. empty arrays; `= ANY({{v}})` with an empty list matches nothing. **Deviation in the
  driver:** a Java `String` is sent as `character varying`, not `text`; the datasource binds a `PGobject` of type
  `text` to honour the contract table.
- `03` §3 forced UTC: [T] with the JVM in `Asia/Tokyo` (pgjdbc sends the JVM zone at connection start) the session is
  UTC, `timestamp` columns compare as UTC wall time with `{{from}}`.
- `04` §4 catalog queries: [T] `pg_roles.rolsuper` + `has_any_column_privilege(oid,'INSERT, UPDATE')` /
  `has_table_privilege(oid,'DELETE, TRUNCATE')` over relations outside `pg_*` / `information_schema` detect: each of
  the four privileges, a **column-level** `UPDATE (col)` grant, table ownership, membership of a group role,
  `pg_write_all_data`, superuser. Not write-capable: a role with only PUBLIC's TEMP + schema CREATE, `SELECT`-only,
  `pg_read_all_data`, and the role created by the suggested SQL. The comma-separated privilege list means "any of".
- `04` §3: [T] `information_schema.schemata` filters by grants. **Deviation:** tables and columns come from
  `pg_catalog` only (`information_schema.tables` has no materialized views), with the visibility predicate that
  `information_schema.tables` uses, so a role sees only relations it owns or has a privilege on [T].
- `04` §2 TLS: [T] all modes against a server with a self-signed certificate: `none` = `sslmode=require`; `system` =
  `verify-full` + `DefaultJavaSSLFactory`; `custom_ca` = `verify-full` + an own `SSLSocketFactory` fed the PEM through
  `sslfactoryarg` (pgjdbc's `sslrootcert` takes a file path only [S]); host-name mismatch and untrusted CA are
  `ConnectionFailed`.
- Part A: `SqlSyntax` for PostgreSQL = all four flags false — confirmed, **provided** `standard_conforming_strings`
  is on; every pooled session forces it (`SET standard_conforming_strings = on`), tested with a role whose default is
  `off` [T]. This settles Part A open point 6 by forcing the setting.

#### Literal `?` in author SQL
[S] `org.postgresql.core.Parser.parseJdbcSql`: in a `PreparedStatement` every `?` **in code** is a parameter and `??`
is a literal `?`; literals, quoted identifiers, comments and dollar quotes are skipped (so `??` must *not* be used
there). The datasource doubles `?` in code only, finding the regions with the driver's own public scanner functions
(`Parser.parseSingleQuotes` …) so it cannot disagree with the driver [T: jsonb `?`, `?|`, and `?` in a string, quoted
identifier, dollar quote, `E''` string and comments]. `org.postgresql.core.Parser` is a public class but not
documented API — a pgjdbc upgrade must re-run these tests.
- **SPI change in `core`:** `BoundQuery.render` got an optional first parameter `text: (String) -> String` applied to
  the SQL between placeholders (default = identity; ClickHouse is unaffected).
- **Comments are replaced by a space before sending** [T]: pgjdbc counts `SELECT 1; -- note` as two statements. Side
  effect: comment tags / `pg_hint_plan` hints in author SQL never reach the server.
- [S] JDBC escapes (`{fn …}`, `{d '…'}`, `{ts …}`, `{oj …}`) in code are always processed for prepared statements and
  cannot be switched off; they are not valid PostgreSQL otherwise, so nothing valid is altered.

#### Other verified facts
- [S][T] HikariCP leaves `connectionInitSql` uncommitted unless `isolateInternalQueries = true`; with autocommit off
  the first rollback silently undid `SET TIME ZONE 'UTC'`. Caught by a test; the flag is set.
- [S][T] autocommit off + `setReadOnly(true)` makes pgjdbc open each transaction with `BEGIN READ ONLY`. Session
  changes made by a query (`set_config(…, false)`) disappear with the rollback [T].
- [T] Cancelling the calling coroutine sends `PGConnection.cancelQuery()`; the backend is idle within 3 s. Known
  PostgreSQL limitation: a cancel request is asynchronous, so in theory it can hit the next query of that session.
- [T] Socket backstop: `setNetworkTimeout(timeout + 5 s)` per transaction (HikariCP resets it on return [S]); a
  frozen server (container paused mid-query) → `Timeout` after ~6 s. A server frozen *before* the query instead fails
  HikariCP's liveness check → `ConnectionFailed` after the 10 s pool wait.
- [S][T] The pool is created lazily by the first call with HikariCP's fail-fast check, so `open()` does no I/O and
  wrong password / unknown database / closed port answer `ConnectionFailed` in < 5 s with the server's message; a
  failed creation is retried by the next call.

#### Choices — open points for the owner
1. Pool: max 5 connections, `minimumIdle = 0` (no idle connections held on the customer's database), a query waits
   10 s for a free connection and then fails as `ConnectionFailed` (no dedicated error kind exists).
2. Introspection and `test()` use guards 10 s / 10 000 rows; more than 10 000 tables in a schema would be cut silently.
3. Result normalisation is by type OID: `int2/4/8, oid` → int; `float4/8, numeric` → float (as double); `bool`;
   `date`; `timestamp, timestamptz` → datetime; `text, varchar, bpchar, name, "char"` → string; everything else
   (uuid, json, arrays, enums, interval, time, bytea as `\x…`, money) → other, as PostgreSQL's text form.
   **`NaN` / `±Infinity` become JSON `null`** (JSON has no such numbers). `infinity` dates / timestamps come out as
   pgjdbc's sentinel values — not handled, not tested.
4. `SQLSTATE 57014` is `Timeout` also when a DBA cancels the query by hand. Only `25006` is `ReadOnlyViolation`; the
   refused `SET TRANSACTION READ WRITE` (`25001`) is a `DatabaseError`.
5. `readOnlyUserSql`: role `ikken_readonly`, password placeholder `'change-me'`, per-schema grants shown for `public`
   (works on every server version; `pg_read_all_data` would be shorter but needs PostgreSQL ≥ 14 and exposes every
   schema). Executed as-is by a test.
6. Column key hints: only `primary_key`. Domains are normalised through one level of base type only.
7. `settingsSchema()`: `defaultTlsPort` = 5432 (PostgreSQL has no separate TLS port).
8. Not covered: PostgreSQL versions other than 17; `dblink` / FDW / volatile-function side effects (grants only, as
   `03` §5 says); an end-to-end run through the HTTP API (fat jar + curl of the milestone's *Verification*).

### Part B — ClickHouse
Recorded on 2026-09-19. Everything below was observed against `clickhouse/clickhouse-server:26.8` (26.8.7.19) with
client-v2 **0.10.0**, either by the Testcontainers suite of `datasource-clickhouse` (53 tests: `SyntaxTest`,
`ParametersTest`, `GuardsTest`, `ConnectionTest`, `IntrospectionTest`, `ResultTypesTest`, `TlsTest`) — marked **[T]** —
or by reading the client-v2 0.10.0 / Apache HttpClient sources — marked **[S]**. Fat jar + curl against a local
container: test connection, refused write-capable user, schema browser, Explore with variables and time range,
truncation, read-only refusal and the 30 s timeout all answered as specified.

#### Client version
0.10.0 (latest on Maven Central; 0.9.9 and 0.9.8 exist). Tried first, and nothing needed the fallback: typed
parameters, TLS with PEM content (`setRootCertificate` accepts PEM text in 0.10.0 [S]), binary reader and error codes
all work. Not compared with 0.9.8. Testcontainers 2.0.5 (`testcontainers-clickhouse`; its wait strategy is HTTP, no
JDBC driver needed [S]).

#### (unverified) statements of `03` / `04` — results
- **`SqlSyntax` for ClickHouse: all four flags true — confirmed [T].** Backslash escapes the quote in `'…'`, `"…"` and
  `` `…` ``; `''` also works; backticks quote identifiers; `# ` and `#!` start a comment but `#x` is a syntax error;
  `//` and `--` comments; `/* */` **nests**; heredoc `$tag$…$tag$` is a string.
- **`03` §3 datetime format — verified [T]:** `{name:DateTime64(3, 'UTC')}` accepts `yyyy-MM-dd HH:mm:ss.SSS`
  (parsed as UTC whatever the session time zone) and epoch seconds with a fraction; it **refuses** ISO-8601 with
  `T…Z`. The datasource sends the text form, truncated to milliseconds. 1900-01-01 … 2299-12-31 keep their value.
  Comparisons with `DateTime`, `DateTime64(3)` and `DateTime('Europe/Rome')` columns are instant comparisons.
- **`03` §3 list serialisation — verified [T], and the contract's premise is wrong [S]:** client-v2 does **not**
  serialise parameter values; it sends `String.valueOf(value)` as `param_<name>`. The datasource therefore formats
  the text itself: scalars in ClickHouse's escaped (TSV) form (`\\ \' \t \n \r \0`), arrays as `[…]` with quoted
  string / date / datetime items. All six types as scalar and as `Array(T)`, empty lists of every type, `IN {{v}}`,
  `has({{v}}, x)` and a variable used twice (sent once) pass. `Bool` takes `true` / `false`.
- **Built-in names `from`, `to`, `timezone`, `interval_seconds` are accepted as parameter names [T]** — no prefix or
  mapping is applied.
- **`03` §5 read-only, prototype (a) — verified with a correction [T]:**
  - user with `readonly = 0`: `readonly=1` and the limits are accepted in the same request, in either order.
  - user whose profile is `readonly = 1`: re-sending `readonly=1` is accepted, but **every other setting is refused**
    (`Cannot modify 'max_execution_time' setting in readonly mode`, code 164), including `session_timezone`.
  - user whose profile is `readonly = 2`: the limits are accepted, `readonly=1` is refused (2 cannot be lowered to 1).
  - working approach implemented: before each query the datasource reads `system.settings` (`value` of `readonly`
    and the `readonly` column = "this user may not change it", which also reflects `CHANGEABLE_IN_READONLY`
    constraints), always sends `readonly` (`2` if the profile is 2, else `1`) and sends each limit only if the user
    may change it. A plain `readonly = 1` profile therefore runs **without** server-side timeout, row limit,
    UTC session and cancel-on-disconnect: only the client-side timeout (guard + 2 s, then the connection is aborted)
    and client-side row counting apply, and the abandoned query keeps running on the server. A profile with
    `max_execution_time … CHANGEABLE_IN_READONLY` etc. gets the full guards [T].
  - refused with `ReadOnlyViolation` for a write-capable user [T]: `INSERT` (values and select), `CREATE TABLE`,
    `DROP`, `TRUNCATE`, `ALTER`, `CREATE TEMPORARY TABLE`, `SET readonly = 0`, `SELECT … SETTINGS readonly = 0`,
    `SELECT … SETTINGS max_execution_time = …`, and the `url()` table function. Multi-statement strings are a
    server syntax error (`DatabaseError`). A `readonly = 1` profile refuses the `INSERT` its grants allow.
  - **correction to `03` §5:** "`readonly` modes do not restrict table functions" is wrong for `url()` on 26.8 (refused
    under `readonly=1`); `file` / `remote` / `s3` were not tested.
  - consequence for authors: with `readonly=1` **any `SETTINGS` clause in a query is refused**. With a `readonly = 2`
    user the clause is allowed, so an author can override `max_execution_time`; the client-side timeout still ends
    the query and the server stops it when the connection closes [T].
- **`03` §5 timeout — verified [T]:** `max_execution_time` accepts fractional seconds; with
  `timeout_overflow_mode=throw` the server answers code 159 at the limit → `Timeout`. Cancelling the coroutine or the
  client-side timeout aborts the HTTP request; with `cancel_http_readonly_queries_on_client_close=1` the query
  disappears from `system.processes` [T]. `KILL QUERY` is **not** usable: it needs `SELECT ON system.processes`,
  which a least-privilege user does not have. The `query_id` is still set (it is the handle client-v2 needs to abort).
- **`03` §5 row limit, prototype (f) — verified [T]:** `max_result_rows=11` + `result_overflow_mode=break` on a
  1 000 000-row result returned far more than 11 rows (65 409 over HTTP in the manual check): `break` cuts at block
  granularity, so the client counts to N+1 itself. Both are used: the server gets `max_result_rows = N+1` + `break`
  so it stops early, the client returns N rows and `truncated`. Exactly N rows → not truncated. `break` did not
  change the result of subqueries, joins, `UNION ALL` or `ORDER BY … LIMIT` subqueries (manual check; the docs say
  the limit is "also checked for subqueries" — not reproduced).
- **`04` §3 — verified [T]:** `system.databases`, `system.tables` and `system.columns` **are filtered by grants**
  (a user with `SELECT(id, day) ON shop.orders` sees one database, one table, two columns) and are readable without
  any grant on `system`. `system.grants` and `system.processes` are not readable without a grant.
- **`04` §4 — verified [T]:** effective `readonly` from `system.settings`; grants from `SHOW GRANTS FINAL`, which
  resolves privileges inherited through roles (plain `SHOW GRANTS` only lists `GRANT role TO user`) and works under
  `readonly=1`. Write / DDL privileges = `ALL`, `INSERT`, `TRUNCATE`, `OPTIMIZE`, `UNDROP TABLE` and anything
  starting with `ALTER`, `CREATE` (except `CREATE TEMPORARY TABLE`) or `DROP`; column lists are ignored. Results:
  `admin` and the stock `default` user → write-capable; INSERT through a role → write-capable; SELECT-only users →
  not; `readonly = 1` / `2` profiles → not, even with an `INSERT` grant. `readOnlyUserSql` =
  ``CREATE USER ikken_readonly IDENTIFIED BY '<password>'; GRANT SELECT ON `<database>`.* TO ikken_readonly;`` — the
  user it creates passes the check, queries and browses [T]. It deliberately does **not** set `readonly = 1` (see
  prototype (a)).

#### Other verified facts
- client-v2 **retries** requests the server refused with `TIMEOUT_EXCEEDED` or `READONLY` (3 retries by default [S];
  a 1 s timeout took 3 s [T]) → `setMaxRetries(0)`.
- client-v2 cannot read an error the server writes **into a result it is already streaming** (`__exception__` block
  after HTTP 200): the reader fails with "Failed to read value…" and the code is lost [T][S]. Hence
  `wait_end_of_query=1` on every request (an HTTP parameter, accepted even under a `readonly = 1` profile): the server
  buffers the (row-limited) result and every error arrives as an HTTP error with its code.
- `QueryResponse.close()` **drains** an unread chunked response (Apache `ChunkedInputStream.close`) [T][S]; for a cut
  result that means downloading everything. The datasource aborts the connection instead
  (`EofSensorInputStream.abort()`), which is reachable only when the response is not LZ4-wrapped →
  `compressServerResponse(false)`.
- Parameters in the URL are cut by the server's form parser at 128 KiB **of URL-encoded text** (20 000 integers
  fail); in the request body (`useHttpFormDataForQuery(true)`) the limit is 128 KiB of raw text per parameter
  (20 000 integers pass, 100 000 are a `DatabaseError`) [T]. Bodies also keep values out of URLs.
- A `Date` parameter outside 1970-01-01 … 2149-06-06 is **silently clamped** by the server; the datasource refuses
  such a value with `DatabaseError` instead [T].
- Error mapping [T]: code 159 → `Timeout`; 164 → `ReadOnlyViolation`; 516 / 192 / 193 / 194 (authentication) and
  every non-server exception (refused connection, TLS failure, malformed CA) → `ConnectionFailed`; other codes →
  `DatabaseError`.
- TLS [T]: `system` = client default (`STRICT`, JVM trust store) fails against a private CA; `custom_ca` with the
  signing CA works, with another CA fails; `none` = `SSLMode.TRUST` works. Not tested: hostname mismatch.
- The binary reader reports `Nullable` / `LowCardinality` columns with their inner type and returns
  `DateTime*` as `ZonedDateTime` built from the epoch value, so instants are exact also in the repeated DST hour [T].

#### Result normalisation (decision, recorded per the `QueryResult` KDoc)
`int` = `Int8…Int256`, `UInt8…UInt256` (JSON numbers of any size); `float` = `Float32/64`, `Decimal*` (exact decimal
text as a JSON number), **NaN / ±Inf → JSON `null`**; `bool` = `Bool`; `string` = `String`, `FixedString`, `Enum8/16`
(the name), `UUID`; `date` = `Date`, `Date32`; `datetime` = `DateTime`, `DateTime64` → ISO-8601 UTC instant;
everything else is `other` = a JSON string: the value's text for scalars (`IPv4`, intervals as ISO-8601 periods…),
**JSON text** for `Array` (array), `Tuple` (array), `Map` (object), with nested datetimes as UTC instants.

#### Choices — open points for the owner
1. **Plain `readonly = 1` profile users are accepted in degraded mode** (no server-side limits, see above). The
   alternative is to refuse them in `test()`; the documentation should recommend a SELECT-only user (the generated
   SQL) or `CHANGEABLE_IN_READONLY` constraints for the six settings the datasource sends (`max_execution_time`,
   `timeout_overflow_mode`, `max_result_rows`, `result_overflow_mode`, `session_timezone`,
   `cancel_http_readonly_queries_on_client_close`).
2. One extra `system.settings` round trip per query (not cached on purpose: `readonly` is then always sent with
   the right value even if the profile changes). Cacheable later if latency matters.
3. `wait_end_of_query=1` trades streaming for reliable errors; results are row-limited, so the buffer is small,
   except under a degraded `readonly = 1` profile where the server buffers the full result.
4. A settings constraint with a `max` below the guard (e.g. `max_execution_time` max 10) makes every query fail with
   the server's constraint error; not handled.
5. `CREATE TEMPORARY TABLE` is ignored by the write check (same reasoning as PostgreSQL `TEMP`); source / access
   management / `SYSTEM` privileges are not counted as write privileges (narrow rule of `04` §4).
6. Client pool: 5 connections per datasource (`04` §5); extra requests wait up to the client's 10 s default.
7. Introspection uses a fixed 10 s timeout and no row limit; temporary tables are excluded from `listTables`.
8. Contract corrections to apply: `03` §3 (client does not serialise lists; datetime text format), `03` §5 (`url()`
   is refused under `readonly`; `SETTINGS` clauses are refused; `readonly = 1` profiles cannot receive limits),
   `04` §4 (`SHOW GRANTS FINAL`), `04` §5 (0.10.0 confirmed).

### Follow-up verification by the reviewer (2026-09-19)
- **PostgreSQL 14, 16 and 18**: the full `datasource-postgres` suite (41 tests) was run against each image; all pass.
  (The only failure was a test asserting the version string starts with `17.`; the assertion is now version-agnostic.)
- **ClickHouse table functions under `readonly = 1`** (26.8, direct HTTP): `url`, `remote`, `s3` → `READONLY` error even
  for an admin; for a SELECT-only user → missing `READ ON URL / REMOTE / S3` grant; `file('/etc/passwd')` → refused,
  outside `user_files`. Contract `03` §5 updated.
- **End-to-end through the HTTP API** against live PostgreSQL 17 and ClickHouse 26.8 containers: connection creation,
  refusal of write-capable users with the read-only SQL, schema browser, identical time-bucketed results on both
  databases with list / int / built-in variables, empty list, truncation at 1000 rows, statement gate, value-injection
  attempts bound as plain values, UTC session, audit lines with SQL hash.
- Still not tested: ClickHouse TLS hostname mismatch.
