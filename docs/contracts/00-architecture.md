# 00 — Architecture

**Status:** draft for owner review (2026-09-19). Sections marked *Proposed* are design proposals not yet confirmed by
the owner; everything else follows an ADR.

## 1. Shape

One JVM process (Ktor) serves: the web app (static Compose HTML bundle), the HTTP API under `/api`, and the MCP
endpoint under `/mcp`. One internal SQL store. N configured data sources. Distributed as a Docker image (Java 25
inside; the fat jar is a build artifact — ADR 0001, 0018).

```
browser ──/ (static)──┐
browser ──/api────────┤  server (Ktor) ──> core ──> Store port ──────> store-sql (Exposed: SQLite | Postgres)
MCP client ──/mcp─────┘        │              └───> DataSource port ─> datasource-clickhouse | datasource-postgres | datasource-bigquery
                               └─ mcp (tools call the same core services as /api)
```

## 2. Gradle modules and dependency rules

| Module | Kind | Contains | May depend on |
|---|---|---|---|
| `shared` | KMP (jvm, js) | API DTOs, dashboard document model (ADR 0014), variable types, validation that must run on both sides; kotlinx.serialization | — |
| `core` | JVM | domain services, authorization, query engine (`{{var}}` parsing, time range, limits), ports `Store` + `DataSource`, error types | `shared` |
| `store-sql` | JVM | `Store` implementation: Exposed tables, repositories, Flyway migrations per vendor (ADR 0015) | `core` |
| `datasource-clickhouse` | JVM | `DataSource` implementation over ClickHouse Java client-v2 (ADR 0013) | `core` |
| `datasource-postgres` | JVM | `DataSource` implementation over pgjdbc | `core` |
| `datasource-bigquery` | JVM | `DataSource` implementation over BigQuery's REST API (ADR 0038) | `core` |
| `mcp` | JVM | MCP tools and route (ADR 0007, 0008) over the official Kotlin SDK | `core`, `shared` |
| `server` | JVM | Ktor app, HTTP API, sessions/tokens, static assets, configuration, composition root, packaging | all JVM modules; embeds `web` output |
| `web` | Kotlin/JS | Compose HTML + Tailwind app, component layer, ECharts wrapper | `shared` |

Rules:
- `core` has no dependency on Ktor, JDBC, Exposed, drivers or the MCP SDK. All I/O goes through its ports.
- `server` is the only module that knows concrete implementations; wiring is manual constructor injection
  (*Proposed*: no DI framework).
- `/api` handlers and MCP tools call the **same** `core` services; neither contains business logic. Every call passes
  the authenticated user to `core`, which performs authorization (ADR 0006).
- Nothing outside the chart layer of `web` references ECharts (ADR 0014). Compose HTML is used behind our own component
  layer (spike 0.2a).
- Expected failures are `kotlin-itsok` `Result<T, E>` (ADR 0003). Third-party exceptions are converted at the edge of
  the module that calls the library. HTTP and MCP map `core` errors to responses and never leak exception messages
  (spike 0.2b).

## 3. Pinned toolchain (verified in spikes / research on 2026-09-19)

| Item | Version | Note |
|---|---|---|
| Kotlin + Compose Multiplatform (HTML) | 2.4.10 + 1.12.0 | pinned **as a pair** |
| Gradle | 9.4.1 (wrapper) | |
| Ktor | 3.5.1 | version the MCP SDK is built with |
| MCP Kotlin SDK | 0.15.0 | 0.x, breaking changes expected — upgrade deliberately |
| Exposed | 1.5.0 | verified under Kotlin 2.4.10 in M1; `timestamp()` is not used on SQLite (writes local-time text) — epoch-millis `BIGINT` instead |
| Flyway | 13.7.0 | `flyway-core` + `flyway-database-postgresql` (the internal store on PostgreSQL, ADR 0026) |
| sqlite-jdbc / pgjdbc | 3.53.4.0 / 42.7.13 | |
| ClickHouse Java client-v2 | 0.10.0 | retries disabled, response compression off (see `03` §5) |
| HikariCP / Testcontainers | 7.1.0 / 2.0.5 | |
| Tailwind CSS | 4.3.3 | via PostCSS in the Kotlin/JS webpack build |
| ECharts | 6.1.0 | |

## 4. Runtime model (*Proposed*)

- Blocking JDBC / Exposed calls run on a dedicated IO dispatcher; ClickHouse client-v2 futures are awaited as
  coroutines. `core` APIs are `suspend`.
- Query execution for panels, Explore and MCP goes through one `core` query service that applies read-only mode, row
  limit and timeout (contract `03`).
- Logging: SLF4J + Logback.
- SQLite: only one server process per database file (Flyway cannot migrate SQLite concurrently). PostgreSQL: one
  process per database too (ADR 0026); store work is serialized on one thread on both.

## 5. Configuration (*Proposed names*)

Read once at startup by `server`, from environment variables and from a `.env` file in the working directory
(environment variables win; owner decision 2026-09-19, loaded with `io.paoloconte:kotenv`). A malformed `.env` fails
the startup.

| Variable | Meaning |
|---|---|
| `IKKEN_MASTER_KEY` | required; base64 of 32 random bytes; encryption key for connection secrets (ADR 0016). There is no `_FILE` variant: `.env` replaces it |
| `IKKEN_DATA_DIR` | directory of the SQLite file (default store) |
| `IKKEN_DATABASE_URL` | `postgresql://host:port/database[?params]`: the store is PostgreSQL instead (ADR 0026) |
| `IKKEN_DATABASE_USER` / `IKKEN_DATABASE_PASSWORD` | credentials of that database; never inside the URL |
| `IKKEN_PORT` | HTTP port |
| `IKKEN_PUBLIC_URL` | external base URL; source of allowed Host/Origin values for `/mcp` and cookies |
| `IKKEN_TRUSTED_PROXIES` | addresses / CIDRs of reverse proxies whose `X-Forwarded-For` is honoured (ADR 0018) |
| `IKKEN_VERSION_RETENTION` | versions kept per dashboard, default 200 (ADR 0018) |
| `IKKEN_CACHE_TTL_SECONDS` | result cache TTL and step of relative time ranges, default 10, at least 1 (contract 03 §4, §8) |

Everything else (users, connections, dashboards) lives in the store, not in configuration. The user-facing reference
is `docs/user/configuration.md`, which a test keeps equal to what `Config` reads.

Command: `import-sqlite [file]` (the jar's first argument; the image passes its arguments on) copies a SQLite store
into the empty PostgreSQL store of `IKKEN_DATABASE_URL` and exits (ADR 0026).

## 6. Web build and serving

- Production: `web` is built with `jsBrowserDistribution`; its output is packaged as static resources in the `server`
  jar. Ktor serves it at `/` with SPA fallback to `index.html` for non-`/api`, non-`/mcp` paths.
- **The bundle is named after its content** (`:server:fingerprintWeb`, owner 2026-09-21): packaging renames it to
  `ikken-web.<16 hex>.js` and points `index.html` at that name. The page answers `no-cache` and the bundle
  `max-age=31536000, public`, so a release is picked up at once and the bundle is never asked about again — a new
  release is a new name. Nothing in front of the server has to be configured or purged; a CDN that had been giving
  the old bundle four hours of its own was what made this necessary. The other scripts beside it keep their names
  between releases and so keep answering `no-cache`. A bundle name this instance does not have answers `503` with
  `no-store`: during a deploy the next instance may have it. Development is unaffected: webpack serves `/ikken-web.js`.
- Development (*Proposed*): webpack dev server for `web`, proxying `/api` to a locally running `server`.
- Tailwind class names must be literal strings in Kotlin sources; dynamic values (grid placement, series colors) use
  inline styles. The Tailwind `@source` path is generated by Gradle, not hard-coded.

## 7. Testing

- `core`: unit tests, no I/O (ports faked).
- `store-sql`: every test class runs against SQLite (in-process) and PostgreSQL (Testcontainers), the Flyway ↔ Exposed
  sync test included (ADR 0015, 0026).
- `datasource-*`: integration tests with Testcontainers.
- `mcp`: protocol-level tests against the running route; end-to-end check with a real MCP client per milestone.
- `web` + `server` together: module `e2e` runs Playwright (Java) browser tests against the real fat jar, driving the
  locally installed Chrome (`channel = chrome`, no browser download). Every user-facing flow gets an e2e test in its
  milestone. CI will need Chrome or a Playwright browser install.

## 8. Open questions

1. ~~Tailwind inside webpack vs CLI watcher~~ — decided in M0: inside webpack. Editing a class in a Kotlin source
   rebuilds and live-reloads the page with the new CSS; no separate watcher needed.
2. JSON/`external interface` interop vs generated typed externals for ECharts — *Proposed*: JSON interop.
3. ~~CI provider~~ — GitHub Actions (ADR 0018); UI tests: Playwright for Java, module `e2e`.
4. ~~Project name~~ — "Ikken" is final (ADR 0018). License: **MIT**; only permissively-licensed dependencies.
5. Confirm the *Proposed* items in §2, §4, §5, §6.
