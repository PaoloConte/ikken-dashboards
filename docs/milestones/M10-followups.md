# M10 — Follow-ups after the MVP review (2026-09-20)

Eleven owner-approved changes on top of 0.1.0. Per item: what changed, the facts that were verified (and how), and
deviations. `[T]` = verified by a test of this build, `[S]` = read in the source of the exact version used,
`[D]` = read in the published specification / documentation. Contracts and ADRs were **not** edited (owner's rule for
this session): the places where contract `05` / `06` now differ from the code are listed under *Contract drift*.

## 1. Permanent delete in the Trash

- Home → Trash: admins get "Delete permanently" next to "Restore" (`TrashView(canPurge = role ≥ ADMIN)`); a
  `ConfirmAction` names the dashboard and says that the whole version history goes too; it calls the existing
  `DELETE /api/dashboards/{id}/purge` (`Api.purgeDashboard`). Editors do not get the button (the API refuses them
  anyway: `PURGE_DASHBOARDS`). Strings in both catalogs. The two row buttons sit in the existing `Row` layout.
- `[T]` `HomeTest` "an admin deletes a dashboard in the trash permanently…" (cancel keeps the row; confirm removes it,
  `GET …/versions` → 404, the other trashed dashboard stays) and the editor test asserts that the button is absent.

## 2. `GET /api/info`

- Anonymous callers get `{"name":"Ikken"}` (`ProductInfo`); `version` and `version_retention` (`ServerInfo`, unchanged)
  only with a valid session or API token. A wrong token is an anonymous caller here, not a `401` (the endpoint stays
  anonymous). `ApiGuard.userOrNull` shares `resolveUser` with `authenticate`. Still `503` before setup.
- Consumers checked: web About and the version-history retention text call it from inside the app (session) — both
  still decode `ServerInfo`; the e2e harness and the Docker healthcheck probe `/api/setup`; `install.md` mentions
  `/api/info` only as unsuitable before setup (still true). `security.md` says who gets the version.
- `[T]` `ServerTest`: exact anonymous body after logout, full body with session, with a token, name only with a
  wrong token. Two DTOs instead of nullable fields because Ktor's `DefaultJson` writes explicit nulls `[T: the
  `details:null` bodies asserted in `ServerTest`]`.

## 3. `X-Forwarded-For` entries with ports

- `TrustedProxies.withoutPort`: `a.b.c.d:port` and `[v6]` / `[v6]:port` are reduced to the address by two anchored
  regular expressions (digits and dots / hex digits, colons and dots only), everything else goes unchanged to
  `InetAddress.ofLiteral`, which never resolves names (finding of M3-followups, not re-read now; host-name entries are refused `[T]`). Bare IPv6
  already worked. Malformed entries (`host:80`, `[host]:80`, `1.2.3.4:`, `1.2.3.4:port`, unbalanced brackets) keep
  giving the peer. M3-followups open point 1 is closed.
- `[T]` `TrustedProxiesTest.entriesMayCarryAPort` + extended `aMalformedHeaderGivesThePeer`.

## 4. Input size limits

- `shared/Limits.kt`: `MAX_REQUEST_BODY_BYTES` 1 MiB, `MAX_NAME_LENGTH` 200, `MAX_SQL_LENGTH` 100 000,
  `MAX_RUN_ID_LENGTH` 64. New rule `FieldErrors.tooLong(path, max)` → code `too_long`, params `max`, `en` / `it` texts.
- Names: `nameErrors` (blank, then length of the **trimmed** name) is now used by folders, saved queries, connections
  and tokens; it already served user display names, which therefore get the same 200 limit (deviation: not asked,
  accepted to keep one rule). Dashboard change `message` ≤ 200 (create / save / panel edits / filters; `restore` has
  no message). SQL of saved queries, `POST /api/explore/query` (= MCP `run_query`) and `/explore/variables`
  ≤ 100 000; `run_id` ≤ 64 on the run (a cancel with an unknown id changes nothing, so it is not checked there).
  Dashboard documents are bounded by the body limit only.
- Body limit, verified facts:
  - Ktor 3.5.1 has the route-scoped plugin `RequestBodyLimit` (`ktor-server-body-limit`, new dependency): it throws
    `PayloadTooLargeException` in `onCall` when `Content-Length` is over the limit, and otherwise wraps the receive
    channel and throws once more than the limit was read `[S: plugin source 3.5.1]`.
  - `PayloadTooLargeException` is an `IOException`, not a `BadRequestException` `[S: javap]`; with a chunked body
    ContentNegotiation wraps it in a `BadRequestException`, which our handler turned into `400 Malformed request`
    `[T: first run of `InputLimitsTest`]` → the `BadRequestException` handler now looks for it in the cause chain.
  - `/api`: `413` with the standard body, new kind `payload_too_large` (needed: `validation` is `400`; web texts in
    both catalogs) `[T: `InputLimitsTest`, with and without Content-Length]`.
  - `/mcp` — **deviation**: the SDK transport reads the body itself and turns every failure of the read, the Ktor
    plugin's included, into `400` JSON-RPC "Parse error" `[S: `StreamableHttpServerTransport.handlePostRequest`
    0.15.0; T: observed]`. So the plugin is installed on `/api` only and `/mcp` uses the transport's own
    `maxRequestBodySize` = the same 1 MiB (SDK default 4 MiB `[S]`): `413` with a **JSON-RPC error body**
    ("message size exceeds maximum of 1048576 bytes"), not the `/api` error body, after authentication
    `[T: `McpProtocolTest.aRequestBodyOverTheLimitIsRefused`, both body forms]`.
- `[T]` `InputLimitsTest` (every named field, inclusive limit, trimmed name), `FieldErrorsTest`, `UserDocsTest`
  (the limits quoted in `security.md`).

## 5. Deep link after session expiry

- `Main.kt`: `Api.onSessionEnded` records `path + query` when the account was logged in (of the several 401s of one
  page only the first finds it so); `onLoggedOut` (logout, password change) clears it. The restore and its safety
  rule are the existing ones (`isReachable(path, role)`, else `/`).
- The page recorded is the one showing when the 401 arrives.
- `[T]` `HomeTest` "a session that ends inside the app…": cookies cleared, "Refresh" on `/d/{id}?last=60m` → login →
  same URL; an admin page followed by a viewer's login → `/`; explicit logout → `/`. `AppShellAndAccountTest`:
  password change → `/`. Not covered: a session ended while the YAML editor holds unsaved text (the existing leave
  guard asks first; unchanged).

## 6. Interactive legend

- Legend entries are `<button type="button" aria-pressed>` (pressed = drawn) inside the same `<ul>/<li>`; a hidden
  entry is dimmed (`opacity-40`). Still our HTML (M6 decision). `Chart` keeps `hidden: Set<String>` in the
  composition (per panel, survives new data, gone on reload, not in the URL) and builds the option from the series
  that are drawn — so y-axis extent, stacks and the tooltip need no special case, and colours stay with their series
  because `chartData` assigned them before. The accessible description lists the drawn series.
- `[T]` `ChartsTest` "legend - …" through `element.chart`: line (series list, lower y extent, tooltip rows, colours,
  description), Space and Enter on the focused entry, stacked bars (tooltip, extent), stacked areas with all series
  hidden and one back, no query string, reset by reload. Native `<button>` activation by Space / Enter is browser
  behaviour `[T]`.

## 7. Folder choice for a new dashboard

- The save dialog of `/new` has the folder select (`FolderField`, extracted from the move dialog, now shared);
  default "No folder". Preselection was cheap: folder `···` menu → "New dashboard" → `/new?folder=<id>`
  (`newDashboardPath` / `proposedFolderId`), ignored when the folder no longer exists. `Api.saveYaml` sends the
  existing `folder_id` parameter on create only.
- `[T]` `YamlEditorTest`: default "No folder", choose "Sales" → `folder_id` of the created dashboard; no folder field
  on later saves; "a dashboard started from a folder proposes that folder".

## 8. Explore keeps everything

- **Shape (decision).** A saved query holds `time_range` (relative or absolute, the `TimeRange` wire form),
  `shown` (`table` | `chart`), `table` (table settings) and `chart` (a `line` / `bar` view of contract 02, or absent
  until a chart was made; required when `shown` is `chart`). "What is shown" and the settings are independent, no
  field is conditional on another one's content, and nothing is duplicated. `view` — what is on screen as a panel
  view — is **derived** (`SavedQueryContent.view`): it is what MCP `get_saved_query` returns (unchanged output) and
  what "Add to dashboard" sends. Rejected: keeping `view` and adding a `chart` that is only allowed while `view` is a
  table (compatible, but one field's meaning depends on another).
- HTTP: `SavedQueryDto` / `SaveSavedQueryRequest` lose `view` and gain the four fields; in the request all four are
  optional (`last 7d`, `table`, default table, no chart). `time_range` is validated like a run
  (`invalid_duration`, `not_before`). `SavedQueryDto.toRequest(name)` replaces the hand-copied rename request.
- Store: migration `V7__saved_queries_time_range_views.sql` adds `time_range` (default `{"last":"7d"}`), `shown`,
  `table_view`, `chart_view`, moves the old `view` JSON under its kind with SQLite `json_extract`, drops `view`.
  Both views are stored as a `View` with its `type`. Exposed columns match `[T: `SqlStoreTest` schema check]`.
- Web: `ExploreState.content` always sends the chart settings once a chart was looked at; `open` restores range, view
  and both settings; the range is part of "unsaved changes".
- `[T]` `SqlSavedQueryStoreTest` (round trip; rows written at V6 migrate: table → `table`, bar → `chart` + shown,
  range `7d`), `SavedQueryServiceTest`, `SavedQueriesTest` (wire form, defaults, errors), `McpProtocolTest`
  (`view` for a query saved on the table and on the chart), `ExploreTest` "a saved query keeps…" (bar settings made,
  table showing, `Last 3 days` → saved JSON, reload restores, add-to-dashboard adds a table, chart one click away,
  absolute range restored).

## 9. Regional date and number formats

- One place: `Formats.locale` = the first entry of `navigator.languages` that is a regional variant of the UI
  language (`en-GB` for `en`), else the plain tag; every `Intl` call of the app goes through it (the time-range label
  moved from `TimeRangePicker` into `Formats.timeRange`). `ZonedTime` keeps its fixed `en-US`: it parses, it does
  not display.
- `[T]` `DashboardPageTest` "dates follow the region…": `en-GB` → `2 Jan 2026`, `2 Mar 2026, 09:30:00`; `en-US` and an
  `it-IT` browser with English chosen → `Jan 2, 2026`, `9:30:00 AM`. Playwright's `locale` sets `navigator.languages`
  `[T: the test passes only through it]`.
- The e2e default browser locale changed from `en-GB` to `en-US`, because the existing assertions are written in
  US formats.

## 10. MCP `list_dashboards`

- Output entries gain `updated_at` (when the current version was saved) and `updated_by` (display name of its author).
  `DashboardStore.list` returns `DashboardEntry` from **one** query — dashboards ⨝ current version ⨝ users, without
  the document column; `listCurrentVersions` shares the join. The HTTP list is unchanged. Tool description, generated
  output schema and `mcp.md` updated.
- `[T]` `SqlDashboardStoreTest` (second author, newer version), `McpProtocolTest` (values + schema validation of the
  output).

## 11. MCP `Host` / `Origin` without `IKKEN_PUBLIC_URL`

- Verified: `/mcp` authenticates from the `Authorization` header only `[S: `McpRoute.authenticate`; T: a valid session
  cookie without token → `401`]`. The MCP specification: "Servers MUST validate the `Origin` header…"
  `[D: transports, 2025-06-18]`, and 2025-11-25 adds "If the `Origin` header is present and invalid, servers MUST
  respond with HTTP 403" `[D]`. The SDK's `DnsRebindingProtection` takes fixed lists of hosts and origins only
  `[S: `HostValidation.kt` 0.15.0]`: it cannot say "the request's own host", so it was dropped for a small check of
  our own (`refusedAddress`).
- `IKKEN_PUBLIC_URL` unset: any well-formed `Host`; an `Origin`, when present, must have the host of `Host` or a
  loopback name. Set: as before (`Host` and `Origin` ∈ public host + loopback). Host names are compared without
  scheme and port in both modes, as the SDK did. One strict pattern parses `Host` and the part of `Origin` after
  `://` (userinfo, paths, `null` → refused). Refusals are `403` with the standard error body, kind `forbidden`,
  message `Invalid Host: …` / `Invalid Origin: …` (before: the SDK's JSON-RPC error body), still before
  authentication. Only `POST` is checked; `GET` / `DELETE` answer `405` whatever the host.
- `[T]` `McpProtocolTest`: both modes, IPv6 hosts, case, loopback origins, `evil@host`, suffix attacks, missing `Host`.
- Docs: `mcp.md`, `configuration.md`, `security.md`, `troubleshooting.md`. `install.md` was not touched (another
  session owns it); what it says about `403 Invalid Host` is in its reverse-proxy section, where the variable is set,
  and stays true.

## Contract drift (contracts not edited in this session)

- `06-http-api`: `/api/info` anonymous body; saved-query DTO (`time_range`, `shown`, `table`, `chart` instead of
  `view`); `413 payload_too_large`; `too_long`; MCP refusals.
- `05-mcp-tools`: `list_dashboards` fields; Host / Origin rule; `413`.
- `01-domain-model`: saved-query columns (V7).

## Open points for the owner

1. Display names are limited to 200 characters too (item 4).
2. `/mcp` answers an oversized body with the SDK's JSON-RPC error, not the `/api` error body (item 4).
3. `get_saved_query` does not return `time_range` (not asked; one line if wanted).
4. In strict mode a same-host `Origin` that is not the public host is refused even when `Host` is loopback — as before.
