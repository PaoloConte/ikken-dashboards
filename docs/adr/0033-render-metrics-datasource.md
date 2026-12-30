# 0033 — Render's metrics API as a datasource of virtual tables

**Status:** accepted for the first cut (2026-11-14; built and tried against a real account the same day). The owner decided: an SQL layer rather than a dedicated input UI; metrics only (no
logs); the resource filter is written in the query's `WHERE`, **required**, and a query without it is refused before
any call. Everything else below is Claude's within those, and is marked *Proposed* where it is not verified.

## Context
The owner wants charts and alerts on Render services, databases and Key Value instances from Render's REST API
(`https://api.render.com/v1/metrics/*`). Everything in Ikken that reads data goes through `DataSource` (contract 04):
panels, Explore, saved queries, the MCP tools and alert conditions, which are free SQL with `{{from}}`, `{{to}}` and
`{{interval_seconds}}`.

What the API does, **observed with a real key on 2026-11-14** (the OpenAPI spec, `render-public-api-1.json`, says less):
- 16 `GET /v1/metrics/*` endpoints. All take `startTime`, `endTime`, `resource` (repeatable, ORed; a comma list works
  too) and most `resolutionSeconds` (≥ 30, else `400`). Not `bandwidth*`, which answers one point an hour.
- **No `resource` → `400 "must specify at least one required filter"`.**
- `startTime` is ISO 8601 only (an epoch is `400`, whatever the spec's text says). Data older than about 30 days is
  not there, and a range reaching further back is **cut silently**. 30 days at 30 s is `400 "invalid query syntax"`
  (a cap on the points, not confirmed); 7 days at 60 s answers 1 400 – 3 000 points a series.
- **`http-latency` requires `quantile`** (the spec says optional: `400 "required parameter [quantile] not present"`).
  With several quantiles the series come back in blocks **with no label saying which is which**, so there is one call
  for each quantile and the datasource writes the `quantile` column. A range with no traffic answers `[]`, not an error.
- A series is `labels` (a list of `{field, value}`, **in no fixed order**), `values` (`timestamp`, `value`) and `unit`.
  Observed: `cpu` / `memory` carry `instance`, `service`, `resource`; `http-requests` and `http-latency` carry
  `resource`, `host`, `statusCode` with no `aggregateBy`; `bandwidth` carries `service`, `resource`. Units: `cpu`
  (a fraction of a core), `bytes`, `unitless`, `seconds`, `mb`. Series are **sparse**: one may have 22 points where
  another has 61 (the absent minutes had no requests).
- **Rate limit: 30 requests a minute for `/metrics/*`**, a bucket of its own (`ratelimit-limit: 30`); the rate-limit
  page documents 400 a minute for "all other GET", which is what `/v1/services` shows. The headers are lowercase
  and `ratelimit-reset` is **seconds until the window reopens** (31, 42), not the epoch the page says. No `429` was
  provoked, so its body is unseen.

Rejected:
- **A dedicated panel type and input form.** A second query model that panels, Explore, alerts and the MCP tools would
  each have to learn; alerts would need their own evaluator path. A form can be built on the SQL layer later.
- **Parsing the SQL** to push `WHERE` down — for the reasons of ADRs 0030 and 0031. Only the lexer is used.
- **Fetching every resource when the query names none** — the API refuses it, and the owner wants it refused first.

## Decision
1. **A datasource type `render` (new module `datasource-render`)** implementing `DataSourceFactory` / `DataSource`
   (contract 04 §1), no change to `core` beyond the registration in `server`. Its settings are the API key
   (secret) and nothing else; no host, port or TLS fields. The base URL is injected by the factory for tests, not a
   setting.
2. **One virtual table per metric endpoint**, in one schema `render` (contract 04 §7). First cut: `cpu`, `memory`,
   `disk_usage`, `disk_capacity` (labels `instance`, `resource`, unit `bytes`, observed 2026-11-15 on a service with a
   disk), `http_requests`, `http_latency`, `bandwidth` — the ones whose labels were observed. The other endpoints (`*_limit`,
   `*_target`, disk, instance count, connections, replication lag, task runs, `bandwidth_sources`) follow once their
   labels are seen; none is guessed.
3. **A query runs in two steps.** The datasource reads the call's parameters from the statement and the bound values,
   fetches the series, loads them into an in-memory SQLite table of that metric, and runs the **whole** statement
   there. The `WHERE` is never trusted to the API: whatever the API does not filter, SQLite does.
4. **`resource` is required and read with the lexer.** The statement must hold, among the top-level `AND`ed terms of
   its `WHERE` (outside strings, comments, quoted names and parentheses), `resource = <literal | {{var}}>` or
   `resource IN (<literals | {{vars}}>)`; the values (from the bindings for a `{{var}}`) become the `resource`
   parameters of **one** call; an empty list (an empty multi-select) asks for nothing and its tables stay empty.
   The statement must be **one SELECT**: a `UNION` / `INTERSECT` / `EXCEPT`, a subquery or a `WITH` has a `WHERE`
   that is not read, so it is refused. Anything else — no such term, an `OR`, an expression — is refused with
   `StatementNotAllowed` and a message that gives the form (`WHERE resource = 'srv-…'`), **before any request**.
   Alert previews and the MCP tools get the same message.
5. **Time and resolution.** `startTime` / `endTime` are the bound `from` / `to`, written ISO 8601 UTC.
   `resolutionSeconds` is the bound `interval_seconds` raised to 30 when it is less (and a range the API answers
   with `invalid query syntax` comes back as that message, not retried). A query that does not use `{{from}}` and
   `{{to}}` gets the API's own default, the last hour — said in the docs. A range past the retention is answered
   with what exists, not an error.
6. **The table's columns** are `time` (`datetime`), `value` (`float`), `unit` (`string`), `resource` (`string`) and the
   labels of that metric, **by name** (the order of a series' labels is not fixed): `instance` for `cpu` / `memory`,
   `host` and `status_code` for the HTTP tables, plus `quantile` (`float`) on `http_latency`, which the statement must
   filter like `resource` (`AND quantile = 0.99`, or `IN (0.5, 0.99)`: one call each). No `aggregateBy`, never: the call is always the full form and
   `GROUP BY` does the rest in memory. A missing point is a missing row, never a zero; what an alert does with an
   absent bucket is the evaluator's gap filling (contract 09 §3), **not re-read for this ADR**.
7. **Rate limit (obligatory, not an option).** A limiter per connection of 25 calls a minute (a constant in the first
   cut, not a setting; below the 30 of the metrics bucket), the queue bounded by the query's timeout (the query
   then fails with a message that says it waited for Render's limit). On `429` it waits for `ratelimit-reset`
   seconds when the header is there, else an exponential backoff with jitter, as the rate-limit page asks. A **cache of
   calls** (same endpoint, resources, range and resolution, TTL *Proposed* 30 s) and one in-flight call per key, so ten
   panels asking for the same series cost one request. The limit is the account's: other tools using the same key
   spend the same 30.
8. **Introspection** answers from the fixed list of point 2 (`listSchemas` → `render`, `listTables`, `describeTable`
   with the types above), so the Explore schema browser and the MCP tools work. No listing of resources in the first
   cut; an author takes the `srv-` / `dpg-` / `red-` id from Render.
9. **Guards.** The timeout covers the API calls and the SQLite run; the row limit is applied to the SQLite result; read-only is
   the in-memory database opened read-only after loading, and nothing the author writes reaches Render (only `GET`s
   are sent).
10. **Dialect.** A `SqlWriter` and `SqlSyntax` for SQLite (quoting, `inline`); the log-specific members answer that
    the source has no attribute columns. Timestamps are stored as `yyyy-MM-dd HH:mm:ss.SSS` UTC text so `{{from}}` /
    `{{to}}` compare as text. **`bucket(time, seconds)`** is a function the datasource adds to every in-memory
    database (buckets from the epoch, in UTC, answering that same text); it is what `SqlWriter.timeBucket` writes and
    what authors use for a chart's time axis and an alert's bucket. A result column is a `datetime` when SQLite
    declares it so (`time`) or when **every** value in it is such a text, which is how `bucket(…)` charts on a time
    axis; an empty result has no values to read a type from, so an expression there is `string`.
11. **The form.** `ConnectionSettingsSchema.usesEndpoint` (default true) is false for this type: the connection form
    shows the API key only, `settings` are sent empty and the server does not check host, port, database, user or
    TLS for it. `ConnectionTypeDto.uses_endpoint` carries it to the page.

## Consequences
- Charts, Explore, saved queries, the MCP tools and alert conditions work on Render with no new code in them; only the
  datasource, its dialect and its settings form are new.
- **Thirty calls a minute is the budget of the whole account.** A dashboard of more than about 25 distinct series
  refreshing every minute, plus alerts, will queue and some queries will time out. The cache narrows it; it cannot
  remove it. Server-side rollup of an alert's window is not possible: the API does the resolution, SQL the rest.
- A new dependency (an SQLite driver in `datasource-render`) can break the fat jar and nothing else: the module is
  checked by starting the fat jar, not by its tests (`META-INF/services`, CLAUDE.md).
- The SQLite dialect is a third one for `SqlWriter`; the lexer's `SqlSyntax` must be checked against it.

## Built and tried
`datasource-render` (module tests 27, with a fake Render in front of the real client), `core` 414, `mcp` 52, `server`
95, `e2e` `ConnectionsAdminTest`. Tried against a real account on 2026-11-14, with the fat jar: the connection saved
(`test()` against Render), Explore queries over CPU, HTTP requests by status, latency p99 and memory, `bucket` charted
on a time axis over the panel's range, a statement without `resource` refused before any call, an alert condition
previewed (36 buckets, one signal per `resource`), and the form by eye. **Not tried:** a `429` from the real Render, a
dashboard of many panels against the limit, an alert evaluated by the scheduler for a day, Key Value and PostgreSQL
resources, and the Italian texts.

## Open questions
1. **What the API key can do.** Render's keys are, as far as known, the user's whole account. If so the connection is
   always "write-capable" in the sense of ADR 0019 and the warning of contract 04 §4 has no read-only user to
   recommend. *Not verified* — it needs Render's documentation or the owner's answer. Until then `test()` reports
   no write check for this type.
2. The cap that makes `30 days at 30 s` a `400`, and a metric's maximum range: found by experiment, not stated.
3. Whether the limit is per key or per user, and the body of a `429`: not seen.
4. The labels and units of the endpoints left out of point 2.
5. The cache TTL and the limiter's 25 a minute (point 7): *Proposed*, to be tried on a real dashboard.
6. A result with no rows has no type for an expression (`string`): a chart over an empty result does not care, but
   the column type is then not what a row would have shown.
