# 04 — Datasource SPI

**Status:** draft for owner review (2026-09-19). *Proposed* = not yet confirmed by the owner. Decided inputs:
ADR 0004, 0013, 0016; owner answers (TLS only in the MVP; hard-fail on write-capable DB users). Background:
`docs/spikes/0.2c-readonly-enforcement.md`; all formerly unverified items were tested in M2.

## 1. Port (in `core`)

Logical shape — exact Kotlin signatures belong to M2. All functions are `suspend` and return kotlin-itsok `Result`
with the error kinds of contract `03` §9.

```kotlin
interface DataSourceFactory {                 // one per datasource type, registered in `server`
    val type: String                          // "clickhouse" | "postgres" | "render" | "bigquery"
    fun settingsSchema(): ConnectionSettingsSchema          // fields for the admin form + validation (§2)
    fun open(settings: ConnectionSettings, secret: Secret): DataSource
}

interface DataSource : AutoCloseable {        // owns its pool / client; one instance per connection
    val syntax: SqlSyntax                     // lexical rules of the dialect, used by the core lexer (`03` §2)
    suspend fun test(): Result<ConnectionReport, QueryError>            // connectivity + version + write check (§4)
    suspend fun execute(query: BoundQuery, guards: Guards): Result<QueryResult, QueryError>
    fun inline(query: BoundQuery, keep: Set<String> = emptySet()): String  // placeholders → literals (`03` §9); `keep` writes those names back as `{{name}}`, for a statement handed to something that resolves them itself (`08` §3b)
    suspend fun listSchemas(): Result<List<SchemaInfo>, QueryError>     // ClickHouse databases / Postgres schemas
    suspend fun listTables(schema: String): Result<List<TableInfo>, QueryError>
    suspend fun describeTable(schema: String, table: String): Result<TableDetails, QueryError>
}
```

- `BoundQuery` = SQL template with placeholders located by `core` + typed bindings (`03` §3). The datasource renders
  placeholders into its native parameter syntax and binds values; it never concatenates values into SQL.
- `Guards` = read-only (always on), timeout, row limit. The datasource must apply all three for every `execute`, and
  the introspection calls use the same guarded path.
- `core` keeps a registry connection id → open `DataSource`, recreated when the connection changes and closed when it
  is deleted.
- Adding a datasource type = a new module implementing these two interfaces + registration in `server`. No plugin
  loading at runtime in the MVP (*Proposed*).

## 1a. Writing SQL for a dialect (M17)

`core` generates the log statements of `08`, so it needs a little of each dialect. That lives behind the SPI, not as
a `when` on the connection type in `core`: otherwise adding a datasource type would stop being "a new module plus
registration in `server`" (§1), and classifying a native type name would be done by the module that cannot parse it.

```kotlin
interface DataSource : AutoCloseable {
    val writer: SqlWriter      // §1a
    // …
}
```

`SqlWriter` shapes **identifiers and operators only**: every value still travels as a bound placeholder (ADR 0009,
`03` §2a). It answers with `quoteIdentifier`, `qualifiedTable`, `attributeKind` / `attributeValue` /
`attributeHasKey` / `attributeNumberComparison`, `like` / `likeIgnoringCase` / `containsIgnoringCase`, `asText`,
`falseWhenNull` and `timeBucket`, and `attributeKeys` / `addressableKey` for the keys the logs query box offers
(`08` §3d).

`attributeKind` says how a column holds values addressable by key, read from `ColumnInfo.native_type`: **flat** keys
of a declared value type (ClickHouse `Map(K, V)`, PostgreSQL `hstore`) or a **nested** path (ClickHouse `JSON`,
PostgreSQL `json` / `jsonb`). ClickHouse reads it with the driver's own parser, which is the concrete reason this
belongs to the module.

| | ClickHouse | PostgreSQL |
|---|---|---|
| quote | `` `col` `` | `"col"` |
| attribute value | `attrs[{{q}}]` · `toString(attrs.{{q1}}.{{q2}})` | `attrs ->> {{q}}` · `attrs #>> ARRAY[{{q1}}, {{q2}}]` |
| attribute has key | `has(attrs, {{q}})` · `attrs.{{q1}}.{{q2}} IS NOT NULL` | `exist(attrs, {{q}})` · `attrs ? {{q}}` for one key of a `jsonb`, else the path `IS NOT NULL` |
| attribute as a number | `toFloat64OrNull(toString(…)) op {{q}}` | `… op to_jsonb({{q}}::numeric)`, a total comparison |
| ignoring case | `x ILIKE {{q}}` · `positionCaseInsensitive(x, {{q}}) > 0` | `x ILIKE {{q}}` · `strpos(lower(x), lower({{q}})) > 0` |
| as text / false when null | `toString(x)` / `ifNull(p, 0)` | `(x)::text` / `coalesce(p, false)` |
| attribute keys | `toString(arrayJoin(mapKeys(attrs)))` · `arrayJoin(JSONAllPaths(attrs))` | `skeys(attrs)` · `jsonb_object_keys(CASE WHEN jsonb_typeof(attrs) = 'object' THEN attrs END)`, `json_…` alike; first level only |
| time bucket | `toStartOfInterval(x, INTERVAL {{s}} SECOND, 'UTC')` | `date_bin(make_interval(secs => {{s}}), x, TIMESTAMPTZ '2001-01-01')` |

The jsonb `?` operator is written as such because pgjdbc reads a `?` in code as a parameter and the datasource
doubles it into a literal (§3 of `03`), which keeps the operator a GIN index supports (each module's `SqlWriterTest` asks its own server: every form above is run, and the plan of the `?` form names the GIN index). Substring containment avoids
`LIKE` so that a person's own `%` and `_` need no escaping.

`attributeKeyType` says how a key is bound: text by default, and a **name** (`column` type, quoted by the datasource)
for a ClickHouse `JSON` column, whose path `attrs.referenceId` reads that one subcolumn. Every form that takes the key
as a value reads the whole column: on 26.8 over 3 million rows, `JSONExtractString(toString(attrs), …)` took 2.7 s
and 1.56 GiB, `getSubcolumn(attrs, {k:String})` 1.56 GiB as well, and the path 30 ms and 68 MiB (2026-09-23). The
value is `toString` of the path, so a key holding a number in one row and text in the next reads the same in both.

The identifier rules themselves are shared with `web`, which shows a name to paste: one implementation
(`shared/SqlIdentifiers.kt`), verified against both servers in M7.

## 2. Connection settings

Common fields (non-secret, stored as JSON — contract `01`): `host`, `port`, `database`, `username`,
`tls: { enabled, verify: system | custom_ca | none, ca_certificate? }`. Secret: `password`.
Not in the MVP: SSH tunnels, client certificates (owner decision).

| Type | Specifics |
|---|---|
| `clickhouse` | HTTP(S) interface via Java client-v2; default ports 8123 / 8443; `database` = default database |
| `postgres` | pgjdbc; default port 5432; one connection = one database (Postgres cannot query across databases) |

`verify: none` is allowed but flagged as insecure in the admin UI (*Proposed*).

## 3. Introspection (used by the Explore schema browser and MCP)

| | ClickHouse | PostgreSQL |
|---|---|---|
| Schemas | `system.databases`, excluding `system`, `INFORMATION_SCHEMA`, `information_schema` | `information_schema.schemata`, excluding `pg_*` and `information_schema` |
| Tables | `system.tables` (name, engine, comment, approx. rows) | `information_schema.tables` + `pg_catalog` for materialized views and comments |
| Columns | `system.columns` (name, type, comment, position, key flags) | `pg_catalog` (`format_type`, `col_description`), position |

`TableDetails` = columns (name, native type, normalized type of `03` §9, nullable, comment, key hints) + table comment.
The key hints are `primary_key`, `sorting_key`, `partition_key` and `sampling_key` on ClickHouse and `primary_key` on
PostgreSQL. They are what identifies a row of a log table (`08` §1.1), so nothing has to be configured for it.
`SqlWriter.facetCandidate(column)` says whether the logs page offers a column's values to tick without a source
listing it (`08` §3c): on ClickHouse a `LowCardinality(String)` or `LowCardinality(Nullable(String))` column, read with
the driver's own type parser; PostgreSQL has no such declaration and names none.
Results reflect what the DB user is allowed to see: verified on both (ClickHouse filters `system.*` by grants).
PostgreSQL introspection reads `pg_catalog` only, because `information_schema.tables` has no materialized views.

## 4. Write-capability check (warning — ADR 0019, `03` §5.1)

Run by `test()`; a connection with `writeCapable = true` is saved with a warning (the read-only-user SQL is stored
with the connection and shown to admins, like the degraded-guards SQL of §4.1). The rule is deliberately **narrow** so that
only genuinely over-privileged users are rejected (owner asked for a recommendation, 2026-09-19):

- PostgreSQL: write-capable = the role is superuser, **or** has `INSERT` / `UPDATE` / `DELETE` / `TRUNCATE` on any
  table outside the system schemas. `TEMP` and schema-level `CREATE` (often inherited from `PUBLIC`) are **ignored**:
  they are harmless here because every query runs in a `READ ONLY` transaction that is always rolled back (`03` §5).
- ClickHouse: write-capable = the user's effective `readonly` setting is 0 **and** its grants contain a write or DDL
  privilege.
- The warning contains the exact SQL to create a suitable read-only user for that database type.

Verified in M2 against real servers. PostgreSQL also detects column-level grants, table ownership, membership in a
writing role and `pg_write_all_data`; `pg_read_all_data` and PUBLIC's `TEMP` / schema `CREATE` pass. ClickHouse uses
`SHOW GRANTS FINAL` (resolves roles): the stock `default` user is write-capable; SELECT-only users and `readonly`
1 / 2 profiles pass.

### 4.1 Degraded guards (ClickHouse)

`test()` also reports `degraded_guards` with `guard_limits_sql` when the user's profile forbids changing one of the
limit settings the datasource sends (plain `readonly = 1` without `CHANGEABLE_IN_READONLY` constraints). The
connection is still saved (ADR: owner decision in `03` §5); the SQL (`ALTER USER … MODIFY SETTINGS … CHANGEABLE_IN_READONLY`,
listing only the blocked settings) is stored with the connection at each save and shown to admins until the
connection is saved again with full guards. Verified on ClickHouse 26.8.

## 5. Drivers and versions

- ClickHouse: official Java **client-v2** (not JDBC — ADR 0013). Version: 0.10.0 (used and
  tested in M2; not compared with 0.9.8). The client's own retries are off (by default it repeats a query the
  server refused for a timeout). Ikken sends a request once more, at once, only when it got **no answer for a
  reason of the connection** (an `IOException` before the response, not a socket timeout, no server error): the
  usual cause is a pooled keep-alive connection the server or a proxy had closed. Every query is read-only, so a
  second send of one the server did receive is harmless. A connection failure's message is the client's text,
  then the deepest cause's (ADR 0028).
- PostgreSQL: pgjdbc 42.7.13 + HikariCP pool (*Proposed*), autocommit off, forward-only cursors with fetch size so
  large results are not buffered.
- Concurrency per connection: `settings.max_concurrent_queries`, default 5 (what the pool had), 1..100 (*Proposed*: the ceiling is a guard against a
  typo, not a measured limit), set by the admin in the
  connection form for every type. `core` wraps each opened `DataSource` in a gate with that many places and the driver's
  pool has as many connections (Postgres' Hikari pool, ClickHouse's `setMaxConnections`), so a query that has a place
  never waits in the driver. Extra requests wait in the gate's queue: a request marked `INTERACTIVE` (the options of a
  filter, the catalog browser, `test`) goes before the others, which keep their order of arrival. A request waits at most
  its own time limit (`Guards.timeout`; 10 s for catalog calls and `test`) and is then answered `QueryError.Busy(limit,
  waiting)` (`connection_busy`, 422): the database was reachable but busy, which is not `connection_failed`. A waiter
  that is cancelled leaves the queue. After 4 places in a row to `INTERACTIVE` requests, the oldest other waiter has the
  next one, so a stream of clicks cannot keep a panel or an alert waiting until it is answered busy. The result cache's single flight (contract 03 §8) sits in front of the gate, so
  identical concurrent queries take one place. ClickHouse's own `max_concurrent_queries_for_user` refusals are still
  retried inside a place (the bullet above on unanswered requests).

## 5a. `render` — Render's metrics API as virtual tables (ADR 0033)

Type `render`, module `datasource-render`. Its only setting is the API key (the secret): `ConnectionSettingsSchema.usesEndpoint`
is false, so host, port, database, username and TLS are neither shown nor checked (§2's common fields do not apply).
`test()` calls `GET /v1/services?limit=1`, a different rate-limit bucket from the metrics; it reports no write check
(ADR 0033, open question 1).

One schema, `render`; one table per metric endpoint. Every table has `time` (`datetime`), `value` (`float`), `unit`
(`string`), `resource` (`string`) and its labels by name. Observed 2026-11-14 with a real key:

| Table | Endpoint | Label columns | `unit` seen |
|---|---|---|---|
| `cpu` | `/metrics/cpu` | `instance` | `cpu` (fraction of a core) |
| `memory` | `/metrics/memory` | `instance` | `bytes` |
| `disk_usage` | `/metrics/disk-usage` | `instance` | `bytes` |
| `disk_capacity` | `/metrics/disk-capacity` | `instance` | `bytes` |
| `http_requests` | `/metrics/http-requests` | `host`, `status_code` | `unitless` |
| `http_latency` | `/metrics/http-latency` | `host`, `status_code`, `quantile` | `seconds` |
| `bandwidth` | `/metrics/bandwidth` | none | `mb` (a point an hour) |

**Reading the statement** (lexer only, `03` §2): the top-level `AND`ed terms of the `WHERE` must hold
`resource = <literal | {{var}}>` or `resource IN (…)`; those values are the `resource` parameters of one call.
A statement with a `UNION` / `INTERSECT` / `EXCEPT`, a subquery or a `WITH` is refused (its own `WHERE` is not read); an
empty list asks for nothing and gives no row. Otherwise `StatementNotAllowed`: *"filter `resource`, e.g. `WHERE resource = 'srv-…'`"*, and no request is made;
`http_latency` also needs `quantile` (one call each; Render requires it and its series do not name it). `from` /
`to` are `startTime` / `endTime` (ISO 8601 UTC); `interval_seconds`, at least 30, is `resolutionSeconds`. The whole
statement then runs in an in-memory SQLite database loaded with the series, so the API's filters only limit what is
fetched. Timestamps are `yyyy-MM-dd HH:mm:ss.SSS` UTC text; an absent point is an absent row. The database has a
function `bucket(time, seconds)` (epoch-aligned, UTC, answering that text), which `SqlWriter.timeBucket` writes; a
result column is a `datetime` when declared so or when every value in it is such a text (ADR 0033 §10).

**Limits** (ADR 0033 §7): the metrics bucket is 30 calls a minute for the whole account; a per-connection limiter,
25 calls a minute at most, a cache of identical calls (30 s, *Proposed*) with one call in flight per key, and on `429` a wait for
`ratelimit-reset` (seconds) or a jittered backoff. A range past the ~30 days of retention is cut by Render without
an error; a call Render refuses (`invalid query syntax`) is reported with its message.

## 5b. `bigquery` — BigQuery over its REST API (ADR 0038)

Type `bigquery`, module `datasource-bigquery`. Its only setting is a service account's JSON key (the secret);
`usesEndpoint` is false. `test()` is a dry run of `SELECT 1` and makes no write check (ADR 0038, open question 1).

- **Catalog**: schemas are the datasets of the key's project (`datasets.list`), tables `tables.list` (kind = the type in
  lower case, no row count), columns `tables.get`: `partition_key` the partitioning column, `sorting_key` the clustering
  ones. Types: `INT64` int; `FLOAT64`, `NUMERIC`, `BIGNUMERIC` float; `BOOL`, `STRING`, `DATE` their own; `TIMESTAMP` and
  `DATETIME` (read as UTC) datetime; the rest, arrays included, other.
- **Values**: named parameters `@p_<name>` (`STRING`, `INT64`, `FLOAT64`, `BOOL`, `DATE`, `TIMESTAMP`; a list is
  `ARRAY<T>`, used as `x IN UNNEST({{v}})`). NULL and the empty list are `CAST(NULL AS T)` and `ARRAY<T>[]` in the text.
- **Guards**: a dry run first, and only a statement BigQuery calls `SELECT` runs; the client's timeout cancels the job,
  `jobTimeoutMs` 5 s later; N+1 rows read in pages. No `maximumBytesBilled` (owner).
- **Writer**: backticks; `LOWER(x) LIKE LOWER(p)`, `STRPOS(LOWER(x), LOWER(t)) > 0`; text through `TO_JSON_STRING` without
  its quotes; `COALESCE(p, FALSE)`; bucket `TIMESTAMP_SECONDS(CAST(FLOOR(UNIX_SECONDS(x) / s) AS INT64) * s)`. No attributes.

## 6. Open questions

1. Confirm the *Proposed* items, among them the ceiling of 100 on `max_concurrent_queries` (§5).
2. Minimum supported server versions: not decided (ADR 0018). Tested: PostgreSQL 14, 16, 17, 18; ClickHouse 26.8.
3. The `render` type (§7, ADR 0033): what an API key can do (the write check), the cap on a call's points, per-key
   or per-user limit, the `429` body, and the labels of the endpoints not yet in §7's table.

4. The `bigquery` type (§5b, ADR 0038): the write check.

Decided: no per-connection schema allow-list; visibility is whatever the DB user's grants allow.
