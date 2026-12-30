# M8 — MCP server

**Reads:** `contracts/05-mcp-tools.md` (all), ADR 0007 (+ update), 0008, 0018 §8, `docs/spikes/0.2b-mcp-kotlin-sdk.md`
and the throwaway proof `spikes/mcp-ktor/src/main/kotlin/Main.kt` (read-only), `contracts/02-dashboard-schema.md`,
`contracts/03-query-semantics.md` (§2–§6, §9), `contracts/01-domain-model.md` §3 + §4, `contracts/06-http-api.md` §5,
the Findings of M4 (document model, validation, panel execution), M6 (`chartData` result-shape problems) and M7
(saved queries, add panel), and the existing `core` services, `server` wiring and `mcp` module (placeholder).

## Goal
An LLM client with an editor's or admin's API token can discover the data, author dashboards, verify its own work and
fix its mistakes, entirely through MCP — the product's primary authoring path.

## Scope
- **Transport** (`05` §1): `POST /mcp`, Streamable HTTP, **stateless**, JSON responses; official Kotlin SDK pinned in
  `libs.versions.toml` (0.15.0 was proven in the spike — check for a newer release and whether it ships `Route.*`
  variants; decide by evidence and record). Bearer token on every request through the existing token resolution
  (editor+, enabled, not revoked / expired); `401` / `403` before any MCP processing; one SDK `Server` per request with
  the authenticated user captured in the tool closures; GET / DELETE → 405. Host / Origin validation
  (DNS-rebinding protection): allowed = host of `IKKEN_PUBLIC_URL` + loopback names; verify what the SDK offers for
  hand-written routes. `/mcp` is closed while first-run setup is required.
- **Tools** exactly as `05` §3, all calling the existing `core` services with the same `Authorizer` — no business
  logic in the `mcp` module: `get_authoring_guide`; `list_connections`, `list_schemas`, `list_tables`,
  `describe_table`, `run_query`; `list_folders`, `create_folder`, `list_dashboards`, `get_dashboard`,
  `validate_dashboard`, `create_dashboard`, `save_dashboard`, `add_panel`, `update_panel`, `remove_panel`,
  `set_filters`, `move_dashboard`, `delete_dashboard`, `restore_dashboard`, `list_versions`, `restore_version`;
  `render_dashboard`; `list_saved_queries`, `get_saved_query` (read-only — ADR 0018). Panel tools that do not exist in
  `core` yet (`update_panel`, `remove_panel`, `set_filters`) are implemented in `core` next to `addPanel`, with the
  same atomic versioning; every mutation records `source = mcp` and the optional `message`, and returns
  `{ dashboard_id, version, url }` (`url` from `IKKEN_PUBLIC_URL`, else relative).
- **`render_dashboard`**: for a stored dashboard or an unsaved `document`; per panel `status`, error, result columns,
  `row_count`, first 20 rows, `truncated`, `duration_ms`, and the result-shape problems of `chartData` / table columns
  (one shared function — `02` §6.3). Unsaved documents are validated first; panels run through the normal guarded
  query path with the cache.
- **Conventions** (`05` §2): every tool has `inputSchema` and `outputSchema`; results as `structuredContent` plus the
  same JSON as text; arguments decoded and validated by the tool (the SDK validates nothing); errors `isError = true`
  with `{ kind, message, details }` — validation errors carry `errors[{ path, code, params, message }]`, conflicts
  carry `current_version`; exception messages never forwarded; audit lines for `run_query` (SQL hash only) and every
  mutation.
- **Schemas**: generate JSON Schema for the dashboard document and the tool inputs from the kotlinx.serialization
  descriptors (`05` §4) so they cannot drift; check feasibility first (sealed `view` types with a `type`
  discriminator, optional fields, enums with serial names, maps, `JsonElement` values) and fall back to hand-written
  schemas only where generation is not faithful — record which. Descriptions through an annotation or a side table.
  A test asserts that every example document of the test suite validates against the generated schema and that a
  document with an unknown field does not.
- **`get_authoring_guide`**: the document JSON Schema + a concise, accurate guide written for an LLM: workflow
  (discover → query → validate → create → render → fix), variables and built-ins with exact semantics (`from`
  inclusive / `to` exclusive convention, `interval_seconds` ladder, `timezone`), list filters per dialect
  (`IN {{v}}` on ClickHouse, `= ANY({{v}})` on PostgreSQL; empty list = no rows), time-bucketing examples for both
  dialects, grid rules (12 columns, no overlaps, typical sizes), views and their options (`smooth`, `stacked`,
  `grouping: false` for years…), palette names, read-only and limit rules, how to read validation errors, optimistic
  locking with `base_version`. It is product text: keep it in one resource file, unit-tested for the facts it quotes
  where feasible (e.g. the ladder and presets are rendered from the code constants, not copied). The server
  `instructions` tell clients to call it first.
- **Per-token concurrency cap** (ADR 0018): at most 4 concurrent `run_query` / `render_dashboard` executions per token;
  excess calls fail fast with a clear, retryable error kind.
- **Web**: the "token created" dialog and the API tokens page explain how to connect an MCP client: the endpoint URL
  and a copyable command for Claude Code (`claude mcp add --transport http ikken <url>/mcp --header "Authorization:
  Bearer <token>"` — verify the exact current syntax) plus the generic JSON config; both languages.

## Tests
- `mcp` module: protocol-level tests through the real route with the SDK's **client** over Streamable HTTP
  (initialize, tools/list with schemas, every tool's happy path and main error paths, 401 / 403 / 405, viewer token
  refused, setup-required, Host validation, concurrency cap, no exception text in errors).
- One Testcontainers scenario that plays an LLM session end to end on real PostgreSQL and ClickHouse: read the guide,
  discover schema, run queries, validate a wrong document (assert the error paths), create a dashboard with filters
  and line / bar / table / text panels, render it, fix a result-shape problem with `update_panel`, hit a stale
  `base_version` and recover, add a filter with `set_filters`, list versions and restore one, delete and restore the
  dashboard — then a **viewer** opens it through the HTTP API and the browser (one e2e test) and sees charts.
- Do not register the server with any real MCP client on this machine (that would modify the owner's configuration).

## Out of scope
OAuth (Phase 2), MCP resources / prompts, server-initiated messages, screenshots of dashboards.

## Findings
Recorded on 2026-09-19. **[T]** = asserted by a test of this milestone (`mcp` `McpProtocolTest` / `JsonSchemaTest` /
`AuthoringGuideTest`, `server` `McpSessionOnRealDatabasesTest` on PostgreSQL 17 + ClickHouse 26.8, `e2e`
`McpAuthoringTest` on the real jar), **[S]** = read in the SDK sources jar `kotlin-sdk-{server,client,core}-jvm-0.15.0-sources.jar`
from Maven Central. context7 was not used: the sources answered every question.

### SDK: `io.modelcontextprotocol:kotlin-sdk-server` 0.15.0 (pinned as `mcpSdk`; the client artifact is test-only)
- 0.15.0 is still the latest release (Maven Central `maven-metadata.xml`, read 2026-09-19), so there was nothing to choose.
- [S `KtorServer.kt`] `Route.mcp` exists for the old SSE transport only; Streamable HTTP is still `Application.mcpStreamableHttp`
  / `mcpStatelessStreamableHttp`, which install their own routes → the hand-written route stays. Ours mirrors the SDK's private
  `mcpStatelessStreamableHttpEndpoint`: `StreamableHttpServerTransport(Configuration(enableJsonResponse = true))` +
  `setSessionIdGenerator(null)`, `server.createSession(transport)`, `transport.handleRequest(null, call)`, `session.close()`.
- [S `Server.kt`] handlers are `suspend ClientConnection.(CallToolRequest) -> CallToolResult`: no request data → one `Server` per
  authenticated request, the caller captured in the closures. The 25 tool definitions (with their schemas) are built once;
  only the registration is per request. `handleCallTool` answers any other exception with `e.message` → `ToolRunner` catches
  everything (except cancellation), logs it and answers a fixed text [T: exception text with a JDBC URL never reaches the client].
- [S `HostValidation.kt`] **the SDK offers a public route-scoped plugin `DnsRebindingProtection`** (the transport's own
  `allowedHosts` options are deprecated in its favour). Installed on `/mcp` with hosts = `localhost`, `127.0.0.1`, `[::1]` + host of
  `IKKEN_PUBLIC_URL`; port-agnostic, case-insensitive; `Origin` compared by host name, absent `Origin` passes; refusal = `403`
  with a JSON-RPC error body, **before** authentication [T]. Consequence: without `IKKEN_PUBLIC_URL` the endpoint answers
  only to loopback host names (also behind a proxy that forwards the public `Host`).
- [S `StreamableHttpServerTransport`] the JSON answer is written with `call.respond(payload)`, i.e. through ContentNegotiation,
  and needs `json(McpJson)`. [T] **Ktor 3.5.1 refuses the same route-scoped plugin on the application and on a route**
  ("Installing RouteScopedPlugin to application and route is not supported"), so `server` now installs
  `ContentNegotiation { json() }` on `route("/api")` instead of the application, and `/mcp` installs its own. Nothing else in
  `server` used the application-wide one (errors and the SPA do not go through it) [T: all server tests].
- [S] the client must send `Accept: application/json, text/event-stream` (406 otherwise) and `Content-Type: application/json`;
  the SDK's client does, and treats the `405` of `GET` as "no stream" [S `StreamableHttpClientTransport`, T]. Request bodies
  are capped at 4 MiB by the transport. `ToolSchema` has only `properties`, `required`, `$defs`: **`additionalProperties:
  false` cannot be declared on the top level of a tool's input** (nested objects have it); unknown arguments are refused by
  our own check [T]. `structuredContent` must be a JSON object → list results are wrapped (`{ "connections": [...] }`).
- The Ktor test host sends no `Host` header (the protection then answers 403), so the tests add one; real clients always do
  [T e2e with the CIO engine against the jar].

### Route and authentication (all in `mcp`, wired by one call in `server/Main.kt`)
`Route.mcpRoute(McpServices, serverVersion, publicUrl, publicHost)`: Host / Origin check → setup gate (`503 setup_required`)
→ `Authorization: Bearer` → `AuthService.resolveMcpToken` (new in `core`: the existing token resolution + `Authorizer`
`USE_MCP`; returns user **and token id**) → `401` with `WWW-Authenticate: Bearer` / `403`; `GET` / `DELETE` → `405` + `Allow:
POST` (explicit handlers, otherwise the SPA fallback would answer). Error bodies have the shape of `06` §5 [T].
- A viewer's token: viewers cannot create tokens, and a token whose owner became a viewer already fails the existing
  resolution, so the answer is `401`, not `403` [T]. `403` from `USE_MCP` is unreachable today (same role floor); kept for
  per-action changes.

### Tools — one generic declaration (`McpTool(name, description, input serializer, output serializer, audit?, limited, run)`)
- Arguments: the JSON is compared with the input descriptor by `shared` `shapeErrors` (the document's shape checker, made
  public) — unknown / missing / mistyped arguments come back as `validation` with `path` = argument name [T] — then decoded.
  Results are `structuredContent` + the same JSON as text [T]. **Errors are JSON text only, without `structuredContent`**:
  the current TypeScript client (read on GitHub `main`, 2026-09-19) validates `structuredContent` against `outputSchema` only when
  `isError` is false, but older clients are not known to; text-only breaks nobody. Deviation from a literal reading of `05` §2.
- One mapper `CoreError.toToolError()` with texts that say what to do next (conflict: "call get_dashboard … base_version = N").
  New kinds in `ErrorKind`: `too_many_concurrent_queries`, `result_shape`.
- Audit: `run_query` is the existing `adhoc_query` line of `QueryService` (hash only) [T]; every mutating tool writes
  `mcp_mutation` (`user_id`, `tool`, `dashboard_id`, `version`, `error` kind) through the `AuditLog` port, failures included [T].
  It is written by the tool runner, not by `core`: the web's saves stay unaudited as before (`01` §4 lists only some events).
- `core` additions: `DashboardService.updatePanel` / `removePanel` / `setFilters` next to `addPanel` (one private `edit`: same
  validation + atomic `appendVersion`), `addPanel` takes `message` + `source`; `PanelQueryService.render` (stored current
  version or unsaved document, validated first; panel guards + cache; editors only) — it now also needs the
  `DocumentValidator`; `resultShapeErrors(view, result)` in `shared` = `chartData` errors + missing table columns;
  constants made public for the guide (`INTERVAL_LADDER_SECONDS`, `TARGET_POINTS`, `CACHE_TTL`, `PANEL_ROW_LIMIT`,
  `AD_HOC_ROW_LIMIT`, `PANEL_KEYWORDS`, `AD_HOC_KEYWORDS`, `NEW_PANEL_ROWS`).
- Choices where `05` is silent or was changed — **open points**:
  1. `run_query` has `max_rows` (default 100, max = the ad-hoc limit 1 000) and defaults `time_range` to the last 7 days (as
     Explore); `truncated` is also true when `max_rows` cut the result. Reason: 1 000 rows by default would flood the context.
  2. `update_panel`: `id` and `layout` may be left out and default to the replaced panel's (mirrors `add_panel`); everything
     else is replaced. `add_panel` returns the generated `panel_id`. Mutations return `warnings` when there are any.
  3. `render_dashboard`: a panel whose query ran but whose view does not fit is `status: error` with `error.kind =
     result_shape` + `problems[]` (paths `view.y[0]`…), keeping the three statuses of `05`; text panels are not listed; the
     time range defaults to `time.default`; stored dashboards render their current version only.
  4. `validate_dashboard` is save validation only (`05`); result-shape checks need execution and live in `render_dashboard`
     (`02` §6.3 names "validate/render").
  5. `list_dashboards` returns `created_at`, not "updated at/by": `DashboardStore.list` has no version data and one
     `versions` call per dashboard was not added. `list_versions` has `author_id` only (as the HTTP API).
  6. `restore_version` keeps `source = restore` (the model says `restored_from` is set exactly then) and takes no `message`;
     `move_dashboard` without `folder_id` moves to the root (as `05` says — easy to do by mistake).
  7. `{{timezone}}` and month ranges use the token owner's preference, else `UTC`; there is no per-call time zone.
  8. Tool annotations: `readOnlyHint` for reads, `destructiveHint = false` for every mutation (versioned, soft delete).

### Schemas: generated, none hand-written
`JsonSchema.of(descriptor)` (≈100 lines): classes → `$defs` + `$ref`, `additionalProperties: false`, optional = not
`required`, enums with serial names, maps → `additionalProperties`, sealed `View` → `oneOf` of objects with `type: {const}`,
`JsonElement` → `{}`, `JsonObject` → `object`, `Instant` → `string` + `format: date-time` + a pattern (validators may ignore
`format`). Descriptions: new `@Description` (`@SerialInfo`, in `shared`) on the document model and on every tool argument;
lists quoted inside annotation texts (presets, palette, built-ins) are compared with the constants by a test.
- Faithfulness [T `JsonSchemaTest`, validator `io.github.optimumcode:json-schema-validator` 0.5.5, MIT, test-only]: the
  contract `02` example, a minimal document and the guide's example validate; 20 mutations (unknown field at four depths,
  `smooth` on `bar`, wrong kinds, bad enum / `type`, missing required, bad instant…) are refused by the schema **and** by the
  shape check; every tool result of the protocol tests validates against its generated `outputSchema`.
- Not faithful, on purpose: **explicit `null`** for an optional field is accepted by the server but is not in the schema
  (keeps it half the size; the guide says "leave out") [T]; exotic instants (`+HHMM`, lower-case `t`) pass the server only;
  `TimeRange` has a content-based serializer without elements, so tools take a generated `{last | from + to}` class instead.
  `@Description` texts ship in the web bundle too (a few KB; not measured).

### Authoring guide
One resource `authoring-guide.md` + `example-dashboard.json`; every quoted fact is a `@@FACT@@` filled from code: built-ins,
ladder, target points, variable types, presets, refresh values, option names of `line` / `bar` / `table` (from the
descriptors), legend positions, align, format kinds, palette, grid, new-panel rows, statement keywords, row limits and
timeouts of the three guards, cache TTL, the cap. [T] no fact is left unfilled and the set of facts equals the set used;
the interval examples follow the ladder; the example document passes the schema, the shape check and a render. The SQL
idioms were **run on the real databases** [T]: `date_bin(make_interval(secs => {{interval_seconds}}), ts, timestamptz
'2001-01-01')` (a Monday, so 7-day buckets start on Mondays) and `date_trunc('day', ts, {{timezone}})` on PostgreSQL 17;
`toStartOfInterval(ts, INTERVAL {{interval_seconds}} SECOND)` and `toStartOfDay(ts, {{timezone}})` on ClickHouse 26.8 (a
server-side parameter is accepted as the constant time zone argument); `IN {{v}}` on PostgreSQL is a `database_error`.

### Concurrency cap
`ConcurrencyCap(4)` in `mcp`, keyed by token id, shared by `run_query` and `render_dashboard`; the fifth call fails at once
with `too_many_concurrent_queries` ("nothing was run … repeat this call"), other tools and other tokens are unaffected, a
slot is freed however the call ends [T]. Per process; one `render_dashboard` counts as one however many panels it runs.

### Web
API tokens page: panel "Connect an MCP client"; "token created" dialog (now wide): the same three blocks with the real
token — endpoint, `claude mcp add --transport http ikken <origin>/mcp --header "Authorization: Bearer <token>"` (syntax
checked against `claude mcp add --help` of Claude Code 2.1.274 on this machine — nothing was registered), and a generic
`mcpServers` JSON. `CopyableCode` got an optional label; en / it texts. The URL is the page's origin (correct behind a
proxy, and the dev server proxies `/mcp`). **Not verified**: the JSON field names against each client (`type: "http"` is
Claude Code's `.mcp.json`; the text says names can differ). Looked at only through the e2e assertions, no screenshots.

### Open points for the owner
1. The eight choices under "Tools", the text-only errors, and nulls not being in the schema.
2. Allowed hosts without `IKKEN_PUBLIC_URL` = loopback only: document it for deployments, or fall back to the `Host` of the
   listening address?
3. Contracts to update by the owner (not edited): `05` (§2 errors, §3 deviations, new kinds, `max_rows`, `panel_id`), `00` §3
   (json-schema-validator test dependency, `ktor-client-cio` for e2e), `06` (nothing changed), `STATUS.md`.
4. A real MCP client (Claude Code, Cursor) was **not** run against the server, as instructed; the SDK's own client is the
   only client exercised. Behaviour of clients that refuse `405` on `GET`, or that need `$schema` in tool schemas: unknown.

### Reviewer follow-up (2026-09-19)
- Manual check on the fat jar with curl: no token / bad token → 401, foreign `Host` → 403, GET → 405, `initialize`
  (protocol 2025-11-25) with the instructions, `tools/list` = 25 tools all with output schemas, `validate_dashboard`
  answering a coded error with its path.
- `tools/list` was 57 KB, which every client loads into its context; `get_dashboard` (12 KB) and `get_saved_query`
  (6 KB) carried the whole document / view schema in their **output** schemas. Their `document` / `view` outputs are
  now generic JSON with a pointer to `document_schema` of `get_authoring_guide`, like the inputs already were:
  `tools/list` is 38.6 KB.
- `McpAuthoringTest` used `getByText("Connect an MCP client")`, which also matches the empty-state sentence of the
  tokens page; it now selects the heading.
- Twice (M3 follow-ups, M8) `ConnectionsAdminTest` "a user that can write is refused…" failed once in a loaded full
  build and passed on rerun; not reproduced in the reviewer's clean builds. Unexplained — candidate causes: the 10 s
  guard of `test()` / the 10 s pool wait under load showing a different error than the expected text. To investigate
  when it recurs (the e2e assertion message does not show the page content yet).
