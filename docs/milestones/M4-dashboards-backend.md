# M4 — Dashboards backend

**Reads:** `contracts/02-dashboard-schema.md` (all), `contracts/01-domain-model.md` (Folder, Dashboard,
DashboardVersion, §3, §4), `contracts/06-http-api.md` (folders + dashboards rows, §4, §5), `contracts/03-query-semantics.md`
(§2–§4, §7–§9), ADR 0010, 0014, 0017, 0018, and the Findings of M1–M3 (conventions established in code).

## Goal
Dashboards exist on the server: the typed document model with full validation, folders, immutable versions with
restore, soft delete, YAML as an equivalent view, and **execution of panel queries by reference** for every role. No
viewer UI yet (M5); everything is exercised through the HTTP API and tests.

## Scope
- `shared`: the dashboard document model of `02` (kotlinx.serialization, unknown fields rejected, `schema: 1`):
  time default, refresh, filters (static / query options, `multi`, typed defaults), tabs, panels with layout, query,
  views `line` / `bar` / `table` / `text` with their options and value formats. Pure structural validation that can
  run on both sides lives here.
- `core`:
  - Validation of `02` §6 levels 1 and 2 (ids, uniqueness, reserved names, grid bounds and overlaps per tab, enum
    values, every `{{name}}` is a built-in or a declared filter — for option queries only filters declared earlier,
    SQL passes the statement gate for the connection's dialect, missing connection = warning not error). Errors carry
    a path (`tabs[0].panels[2].view.y`) and use the `FieldErrors` factory (code + params + message).
  - `FolderService`, `DashboardService`: create, save with `base_version` (stale ⇒ conflict with `current_version`),
    get (current or a version), list / search by title / filter by folder, move, soft delete / restore, purge (admin),
    versions list, restore version (new version, `source = restore`, `restored_from`), `source` recorded for every
    save, optional `message`, retention cap `IKKEN_VERSION_RETENTION` (default 200, current version never pruned).
    All through `Authorizer` (`01` §3); audit lines for delete / restore / purge.
  - YAML: canonical JSON ⇄ YAML of the same document (no comments preserved — ADR 0017); YAML parse errors are
    validation errors with line / column. Choose the YAML library by evidence (must be permissively licensed and
    usable from the JVM `core` or `server` without breaking contract `00` §2) and record why.
  - Panel execution by reference (`06` §4): load SQL from the stored version, accept only variable values (validated
    against the declared filter types, defaults applied, unset single-value filter ⇒ `unset_variable`), resolve
    built-ins, run through the existing query service **with the cache** and `Guards.PANEL`; `filter-options` the
    same way with `Guards.FILTER_OPTIONS`; a `refresh` flag bypasses the cache (ADR 0018 §6). Database error messages
    are hidden from viewers (`03` §9). Text panels have nothing to execute.
  - Connection delete now reports the current dashboard versions that reference it (the `TODO(M4)` in the route).
- `store-sql`: `folders`, `dashboards`, `dashboard_versions` + Flyway migration; sync test stays green.
- `server`: the folders and dashboards routes of `06` §3 incl. `validate` (JSON or YAML), `yaml` view, saving YAML
  through `PUT` with `Content-Type: application/yaml`, `query`, `filter-options`.

## Out of scope
Viewer UI, charts, Explore, saved queries, "add to dashboard" endpoint (Explore milestone), MCP.

## Verification
`./gradlew build`: unit tests for every validation rule (each with its path and code), version / conflict / restore /
retention / soft-delete rules, YAML round trip of a full example document and YAML error positions, authorization
matrix; store tests; server end-to-end test with a fake datasource; and one Testcontainers-backed test that saves the
example dashboard of `02` adapted to real PostgreSQL and ClickHouse tables and executes its panels and a query-driven
filter as a **viewer**, with list filters, an unset filter, the cache hit on the second call and the `refresh` bypass.

## Findings
Recorded on 2026-09-19 at the end of the implementation. **[T]** = asserted by a test of this milestone, **[S]** = read in
the library sources (snakeyaml-engine 3.1.1 sources jar from Maven Central).

### YAML library: `org.snakeyaml:snakeyaml-engine` 3.1.1, in `core`
- Licence Apache-2.0 (its POM); latest release 3.1.1 of 2026-08 (Maven Central metadata, read on 2026-09-19); no
  runtime dependencies (POM: test scope only); Java 11 bytecode. `core` stays free of Ktor / JDBC / drivers (`00` §2).
- **YAML 1.2 with the JSON schema is the default** [S `LoadSettingsBuilder`]: only `true|false`, `null` / empty and JSON
  numbers are not strings. `refresh: off`, `yes`, `7d`, `1_000` and `2026-09-01T00:00:00Z` stay strings [T]. This is
  the deciding fact: SnakeYAML 2.x (YAML 1.1) reads the contract's own `refresh: off` as the boolean `false` and
  timestamps as dates.
- Safe loading: there is no constructor for Java types; `!!java.net.URL`, `!!javax.script.ScriptEngineManager` and
  `!!binary` are refused [T]. `${VAR}` is not substituted without an `EnvConfig` [S][T]. Duplicate keys are refused by
  default [S][T]. Collection aliases are refused (`maxAliasesForCollections = 0`), which excludes recursive and
  exploding documents [T]; several documents in one text are refused [T]; input is capped at 3 MB of code points [S].
- Positions: `MarkedYamlEngineException.problemMark` (0-based) → `invalid_yaml` with 1-based `line` / `column`
  params [T]. Errors without a mark (alias limit, non-string key) carry no position.
- Writing: multi-line strings come out as literal blocks (`sql: |`), scalar-only collections inline
  (`layout: {x: 4, y: 0, w: 8, h: 8}`), strings that look like other scalars are quoted, no anchors [T]. `splitLines`
  is off so long SQL lines are not folded. `Load` is documented as not thread-safe [S]: one instance per call.
- Rejected: **kaml** (kotlinx.serialization YAML) cannot decode the `JsonElement` fields of the model (`default`,
  static option `value`) — the kotlinx `JsonElement` serializers work only with the JSON format — and would give YAML
  its own decoding path; **SnakeYAML 2.x** for YAML 1.1 (above); **Jackson YAML** wraps SnakeYAML and adds Jackson.
  Here YAML → JSON tree → the same checks as JSON input, so both inputs produce identical errors.

### Document model as built (`shared`, `DashboardDocument.kt`) — faithful to `02`; choices where `02` is silent
1. `schema`, `title`, `time.default` and `tabs` are **required**; `time` has no invented default. `time.default` is a
   class with `last` | `from` + `to` (exactly one form); `last` must be one of the 12 presets of `02` §1.
2. Defaults: `refresh: off`, `multi: false`, `stacked: false`, `legend: {show: true, position: bottom}`,
   `page_size: 25`, `filters: []`, `panels: []`. Canonical JSON (`DocumentJson`) leaves defaults and nulls out, so
   the YAML view stays short; the API answers the typed document with defaults filled in.
3. `line` and `bar` are two classes with the same options (kotlinx.serialization cannot share constructor
   properties); `labels` (`02` §5.1 text) is a map next to `colors`.
4. Not in `02`, chosen conservatively: `align` = `left | center | right`; `format.decimals` 0–20; `currency` must match
   `[A-Z]{3}`, is required for `kind: currency` and refused otherwise; hex colors are `#RRGGBB` only; static option
   `label` is optional; a non-text panel requires `title`; `input: input` refuses `options` as well as `multi`;
   `columns: []`, `y: []` and `options.static: []` are errors; mapping keys of `colors` / `labels` are free text and
   appear verbatim in paths (`view.colors.Paid search`).
5. Not validated (not in `02`): that a `default` is one of the static options; `y_axis.min < max`; duplicate table
   columns; document size limits (`02` §7.2 is open).

### Validation
- **Two rounds at most.** A wrong *shape* (unknown / missing fields, wrong JSON kinds, unknown enum values, unknown
  view `type`) is found by walking the JSON tree along the serial descriptors and reported completely, but alone:
  the other rules need the typed document. Then all structural (`shared`) + typed-value + SQL errors (`core`) come
  together. The walker relies on the structure of sealed descriptors (`type` + `value` whose elements are the
  subclasses) [T]; it is stricter than the kotlinx decoder (`"5"` is not an integer).
- `FieldErrors` moved from `core` to `shared` (public) because the structural rules live in `shared`; 26 new codes,
  each with its English message [T] and its `en` / `it` catalog text in `web`.
- Typed checks of `default` / static `value` are in `core`, not `shared`: `date` parsing uses `java.time`.
- A connection that cannot be opened (unknown type, undecryptable secret) is a second warning,
  `connection_unavailable`; like a missing connection its SQL is not checked (no dialect is known).
- Dialect awareness [T]: `SELECT '\'; DROP TABLE t; --'` is refused on a PostgreSQL-syntax connection and accepted on
  a ClickHouse-syntax one.

### Versions, conflicts, retention
- `appendVersion` is one transaction: `UPDATE dashboards SET current_version = n … WHERE current_version = n - 1 AND
  deleted_at IS NULL`; zero rows = refused; then the insert and the pruning (`version <= n - retention`). [T] with
  **two store instances on one SQLite file** (two writer threads, really concurrent transactions): of 20 saves on the
  same base exactly one wins; 10 retrying writers produce 10 contiguous versions. Not verified on PostgreSQL (no
  PostgreSQL store yet); the service also pre-checks `base_version` to answer before validating.
- The current version is always the newest, so pruning oldest-first can never remove it; `IKKEN_VERSION_RETENTION`
  must be a number ≥ 1 (startup fails otherwise). Restoring a pruned version is `404`.
- Restore of a version copies the document without re-validating it (it was valid when saved); no message.

### API as built — contract `06` to be updated by the owner (not edited here)
1. YAML travels as the whole body with `Content-Type: application/yaml`: `POST /api/dashboards/validate` and
   `PUT /api/dashboards/{id}?base_version=N&message=…` (`source = yaml_editor`; JSON `PUT` is `source = api`).
   There is no YAML `POST /api/dashboards` (not in `06`). `GET …/yaml` answers `application/yaml; charset=UTF-8`.
2. `validate` always answers `200 { valid, errors, warnings }`. `POST` / `PUT` / version restore answer
   `{ dashboard, version, document, warnings }`; `GET /{id}` and `GET …/versions/{n}` the same with empty warnings.
3. `query`: `{ version, panel_ids, time_range, filter_values, timezone, refresh? }` →
   `{ current_version, from, to, interval_seconds, panels: [{ panel_id, result? | error?: {kind, message} }] }`.
   `filter-options`: `{ version, filter, time_range, filter_values, timezone, refresh? }` →
   `{ current_version, result? | error? }` — **`timezone` was added** to the shape of `06` §4 (option queries may use
   `{{timezone}}` and month presets need it). The raw `QueryResult` is returned; picking `value` / `label` is a
   result-shape check (`02` §6.3) left to the viewer.
4. `filter_values`: a missing name takes the filter's default, JSON `null` unsets it. Whole-request `400`: unknown
   filter names, values of the wrong type, unknown panel ids, text panels, bad time range / timezone. Per-panel
   errors are the query errors of `03` §9 only. Panels of one request run in parallel.
5. Hidden from those who cannot edit dashboards (decided by `Authorizer`, in `core`): the messages of
   `database_error`, `connection_failed` and `read_only_violation` (all three carry driver / database text).
6. Conflicts are `409 conflict`: a stale save carries `details.current_version`; `DELETE /api/connections/{id}`
   without `?confirm=true` carries `details.dashboards` (current versions that use it, **deleted dashboards
   included** because they can be restored) and deletes nothing; without references it deletes at once.
   **The web Connections screen does not pass `confirm` yet**: deleting a used connection shows its generic error.
7. `GET /api/dashboards?folder=<id>&search=&deleted=true`: no way to ask for "root only" (the client filters
   `folder_id == null`); search is a case-insensitive substring match done in `core` (SQLite `LIKE` / `lower()` are
   ASCII-only). `GET …/versions?before=&limit=` (default 50, max 200), newest first.
8. `VersionDto` has `author_id` only; the history UI (M9) will need the author's name.
9. Every error's `details` now also serializes `current_version: null` and `dashboards: null` (Ktor `DefaultJson`
   encodes defaults; the wire-shape test was updated).

### Other choices — open points for the owner
1. A deleted dashboard is frozen: save, version restore, move and a second delete answer `409`; undeleting a live
   dashboard is a no-op. Viewers get `404` for deleted dashboards (also on `query`), editors still see and run them.
2. Viewers may run any stored `version` by number through `query` (needed to keep working on a loaded version) but
   cannot read versions or history.
3. Folders: deleting is refused while *any* dashboard, soft-deleted included, is inside. No audit lines for folders
   or for version restore (`01` §4 lists delete / restore / purge only): `dashboard_deleted|restored|purged`.
4. Authorization resources added: `Resource.Dashboard(id, folderId)`, `Resource.Folder(id)`; lists and `validate`
   are checked against `Resource.System`. Move needs `MANAGE_FOLDERS`.
5. `QueryService.run` now takes a resolved range (one `from` / `to` per request) and a `CacheUse`
   (`BYPASS | READ | REFRESH`); a refresh joins an identical execution already in flight.
6. Validation errors of YAML input carry no line / column (only syntax errors do); mapping paths to YAML positions
   is possible with the composer API if the editor needs it.

### Verification done
`./gradlew build` green — see the final report for the counts. The Testcontainers test
(`server` `DashboardsOnRealDatabasesTest`, `postgres:17` + `clickhouse/clickhouse-server:26.8`, read-only users) saves
the example of `02` from YAML (plus one panel on a missing table) and, as a viewer: list filter on both databases,
empty list = no rows, unset `country` = `unset_variable`, dependent query-driven filter, cache hit on the second call,
`refresh` bypass, hidden database message. `INTERVAL {{interval_seconds}} SECOND` of the contract example works on
ClickHouse 26.8 as a server-side parameter [T].

### Not done
`STATUS.md` and contracts `01` / `02` / `06` were not edited (outside the allowed edits). No UI. Not verified:
fat-jar run with curl; YAML files larger than the 3 MB limit; ClickHouse / PostgreSQL versions other than the above.
