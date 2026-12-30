# 06 — HTTP API

**Status:** draft for owner review (2026-09-19). *Proposed* = not yet confirmed by the owner. Decided inputs:
ADR 0005, 0006, 0007, 0012, 0016, 0017; contracts `01`–`03`.

The API under `/api` exists for the `web` app; it is not a public, versioned API in the MVP (*Proposed*). DTOs are
kotlinx.serialization classes in `shared`, used by both `server` and `web`. Handlers contain no business logic: they
authenticate, decode, call `core`, and map kotlin-itsok results to responses.

## 1. Authentication and sessions

- `POST /api/auth/login` (email, password) → sets the session cookie. `POST /api/auth/logout`. `GET /api/me` → user,
  role, preferences; `401` when not logged in.
- Session cookie: random id, `HttpOnly`, `SameSite=Lax`, `Secure` when `IKKEN_PUBLIC_URL` is https. Server-side
  sessions (contract `01`), sliding expiry *Proposed* 14 days idle / 90 days absolute.
- CSRF (*Proposed*): state-changing requests must be JSON (`Content-Type: application/json`) and carry a custom header
  (`X-Ikken-Request: 1`); the server also checks `Origin` against `IKKEN_PUBLIC_URL` when present.
- `/api` also accepts `Authorization: Bearer <api token>` (editor+), so scripts can use it (owner, 2026-11-03;
  described for users in `docs/user/http-api.md`). CSRF checks do not apply to bearer requests.
- Every `/api` answer, a refusal as well, carries `X-Ikken-Version: <release>` (owner, 2026-09-23): a page built
  from another release learns from its next request that the server was updated (`07` §2). Pages and `/mcp` do not.
- Client address = TCP peer, or `X-Forwarded-For` when the peer is in `IKKEN_TRUSTED_PROXIES` (ADR 0018).
- Login throttling (*Proposed*): per email + IP, exponential back-off after 5 failures. Same generic error for unknown
  email and wrong password.
- Passwords: minimum length *Proposed* 10, no composition rules; argon2id.

### 1a. OAuth for `/mcp` (ADR 0020, `milestones/M12-mcp-oauth.md`)

Only when `IKKEN_PUBLIC_URL` is `https` (else `404`); issuer = its origin, resource = issuer + `/mcp`. At the root:
`GET /.well-known/oauth-protected-resource[/mcp]`, `GET /.well-known/oauth-authorization-server[/mcp]`, `GET /authorize`
(→ web page `/oauth/consent?request=<id>`), `POST /token` (form-urlencoded; `authorization_code` with PKCE S256 and
`refresh_token`; public clients, registered by Client ID Metadata Document only). Access token 1 h, refresh token
rotated, 30 days idle, reuse revokes the grant. Access tokens are accepted by `/mcp` only, never by `/api`. `/api`
(session; approve / deny refuse bearer tokens): `GET /api/oauth/requests/{id}`, `POST …/approve`, `POST …/deny`
(→ `{ redirect_url }`), `GET/DELETE /api/me/oauth-grants[/{id}]` (E), `GET/DELETE /api/users/{id}/oauth-grants[/{grantId}]`
(A). "Log out everywhere" revokes the user's grants.

### 1b. Sign-in through an identity provider (ADR 0035)

Only with `IKKEN_OIDC_ISSUER` set (else `404`). `GET /api/auth/oidc/start?return_to=<path>&popup=1` redirects to the
provider and sets the `ikken_oidc_state` cookie (`HttpOnly`, `SameSite=Lax`, path `/api/auth/oidc`, 10 minutes).
`return_to` is kept only when it is a path of the application outside `/api/`. `GET /api/auth/oidc/callback` is the
redirect URI to register at the provider, `{IKKEN_PUBLIC_URL}/api/auth/oidc/callback`: it sets the session cookie and
redirects to `return_to` or `/`. A refusal redirects to `/login?sso_error=<code>`, the code being `expired`, `denied`,
`failed`, `not_allowed`, `email_not_verified` or `not_registered`. With `popup=1` the callback answers a page that
sends `{ type: "ikken-sso", status: "ok" | <code> }` to its opener and closes. `POST /api/users` may leave `password`
out on such an install; `UserDto` carries `has_password` and `sso_linked`; `POST /api/me/password` answers `403` to a
user without a password. A verified email with a pending, unexpired invitation (§4b) is accepted at the callback, except
with `popup=1`: the user is created without a password, with the invitation's name, role and language (ADR 0036).
`start?invitation=<token>` sends `prompt=select_account` and keeps the token in the `ikken_oidc_invitation` cookie (same
attributes as the state cookie): only the invited email, on an account not linked yet, opens a session, and a refusal
redirects to `/invite/<token>?sso_error=<code>`, with the further codes `invitation_other_account` and
`invitation_unusable`.

`GET /api/info` is anonymous: `{ name, sso_display_name? }` for anyone, plus `version` and `version_retention` with a
session or token (`503` before setup). `POST /api/explore/cancel { run_id }` cancels the caller's own running ad-hoc query (always
`204`); the run answers `422 cancelled`.

## 2. First-run setup (ADR 0005)

`GET /api/setup` → `{ required: true|false }`. `POST /api/setup` (email, display name, password) creates the first
admin and logs them in; it fails with `409` as soon as any user exists (checked in the same transaction as the
insert). While setup is required, every other `/api` route answers `503 setup_required` and `/mcp` is closed.

## 3. Resources

`V` viewer, `E` editor, `A` admin (contract `01` §3). All lists are small enough to be returned whole in the MVP
(*Proposed*: no pagination except versions).

| Method + path | Role | Notes |
|---|---|---|
| `GET /api/folders` · `POST` · `PATCH /{id}` · `DELETE /{id}` | V read, E write | delete rejected when not empty |
| `GET /api/dashboards?folder=&search=&deleted=` | V (`deleted` E) | metadata only, with `tabs: [{id, title}]` of the current document (`search` matches the title alone) |
| `GET /api/dashboards/recent` · `GET /api/dashboards/favorites` | V | the caller's own (`01` §2): the latest 8 viewed, latest first; the starred ones, by title; metadata only (with `tabs`), no deleted ones |
| `PUT /api/dashboards/{id}/favorite` · `DELETE …/favorite` | V | stars the dashboard for the caller or takes the star away; `204` either way, also when nothing changes; `PUT` on a deleted one → `409 conflict` |
| `POST /api/dashboards` | E | `{ document, folder_id?, message? }` |
| `GET /api/dashboards/{id}` | V | metadata + current document, in the canonical form of contract `02` (defaults and nulls left out — the stored words, the same MCP returns) |
| `PUT /api/dashboards/{id}` | E | `{ base_version, document, message? }` → `409 conflict` with `current_version` |
| `POST /api/dashboards/validate` | E | dry-run; `document` as JSON **or** YAML text (for the YAML editor); also returns `positions` (`path → { line, column }` for every error and warning of YAML input) and the parsed `document` when there are no errors |
| `PATCH /api/dashboards/{id}` | E | move (`folder_id`) — no new version |
| `DELETE /api/dashboards/{id}` · `POST …/{id}/restore` | E | soft delete / undelete |
| `DELETE /api/dashboards/{id}/purge` | A | permanent |
| `GET /api/dashboards/{id}/versions` · `GET …/versions/{n}` · `POST …/versions/{n}/restore` | E | restore takes `base_version` |
| `PUT /api/dashboards/{id}/versions/{n}/message` | E | `{ message }` → the version; blank or null clears it (`01` §2). No `base_version`: any version, the current one or an older one, may be described |
| `GET /api/dashboards/{id}/yaml?version=` | E | YAML view of a version for the editor; saving goes through `PUT` with the YAML text (`Content-Type: application/yaml`) |
| `POST /api/dashboards/preview/query` · `…/preview/filter-options` | E | the stored endpoints with `document` in place of `version`, for the YAML editor's live preview; the document passes save validation first, then the normal guarded query path; viewers get `403` |
| `POST /api/dashboards/{id}/query` | V | §4 |
| `POST /api/dashboards/{id}/filter-options` | V | §4 |
| `GET /api/connections` | E (A full) | E: id, name, slug, type. A: + settings, never the secret |
| `POST /api/connections` · `PUT /{id}` · `DELETE /{id}` · `POST /api/connections/test` | A | save runs `test()` incl. the write-capability check (`03` §5.1); `DELETE` returns the referencing dashboards/saved queries/log sources/alert conditions (`alert_conditions`, contract 09 Q15) unless `?confirm=true`, and so does `GET …/usage`. `test` takes either a `password` or a `connection_id` whose stored secret is used (so an edit can be tested without retyping it). A stored secret is used only for the server it was entered for: a `test` with a `connection_id` or a `PUT` without a `password` whose `type`, `host`, `port`, `username` or `tls` differ from the stored connection's answers `validation` with `required` on `password`, and connects to nothing (security audit, 2026-11-20). `slug` is optional: left out it is made from the type and the name when creating, and kept when updating; a slug that is taken answers `validation` with `taken` on `slug` (ADR 0024). The report carries `write_capable` + `read_only_user_sql` and `degraded_guards` + `guard_limits_sql`; admins also get the stored `guard_limits_sql` of each connection (null = full guards). `limits` (admins only, optional, replaced on update) is `{ <kind>: { timeout_seconds?, row_limit? } }` (`03` §5); a value past its ceiling is a field error `out_of_range` on `limits.<kind>.timeout_seconds` / `.row_limit` |
| `GET /api/connections/{id}/usage` | A | the dashboards whose current version names the connection, how many saved queries each owner has, the log sources and the alert conditions (`alert_conditions`) that name it: shown before a slug is changed, and the same list `DELETE` returns |
| `GET /api/connections/types` | A | registered datasource types with their default ports (drives the admin form) |
| `GET /api/connections/{id}/schemas` · `…/schemas/{s}/tables` · `…/tables/{t}` | E | Explore schema browser; `{id}` is a connection id or slug, as everywhere a connection is named |
| `POST /api/explore/query` | E | `{ connection_id, sql, variables?, time_range, timezone, run_id?, max_points? }` → `{ result: QueryResult, from, to, uses_time_range }`: the range resolved as for a panel and whether the query names it (§4). `max_points` sizes `{{interval_seconds}}` as a panel's width sizes its own (`03` §4): the page sends what the chart it will draw can show, and nothing while the table is showing |
| `POST /api/explore/log-source` | E | `{ connection_id, sql, columns }` → `{ source_id }`, the log source whose rows those result columns are, or null (`08` §3e): what lets a row of the Explore table be read whole through `POST /api/logs/row`. A hint, so a connection that is gone or unreachable, a table that cannot be described and SQL the lexer refuses all answer null rather than an error; a source the caller may not search is passed over, and two that both qualify answer null. `sql` is the statement that **ran**, bounded by `MAX_SQL_LENGTH` |
| `POST /api/explore/variables` | E | `{ connection_id, sql }` → placeholder names in order of first use (built-ins included), parsed with the connection's dialect; nothing is executed. The browser has no SQL lexer of its own |
| `GET/POST/PUT/DELETE /api/saved-queries[/{id}]` | E | own saved queries only (`404` for anyone else's, admins included); body `{ name, connection_id, sql, variables?, time_range, shown: table|chart, table, chart }` — chart settings are kept while the table is shown; `view` (what is on screen) is derived for MCP and "add to dashboard"; `409` when the owner already uses the name |
| `POST /api/dashboards/{id}/panels` | E | Explore "add to dashboard": `{ base_version, tab_id, panel }`, `source = explore`; `201` with the dashboard details. Without `layout` the panel goes to the bottom of the tab (`x 0, w 12, h 8`); without `id` one is derived from the title and made unique. A variable with no dashboard filter is `unknown_variable` naming it; stale base → `409` with `current_version` |
| `GET/POST/PUT/DELETE /api/sources[/{id}]` | V read, A write | log sources (`08` §1); `{id}` is an id or a slug. A viewer is told what a source *is* — its table, its instant, its default select, its message / severity / service columns — but not when it was made; `connection` is given to whoever may list connections, being what the logs page hands to Explore (`08` §3b), and withheld from a viewer, who may not explore. Body `{ name, connection, data_type, schema, table, timestamp_column, default_select, body_column?, severity_column?, service_column?, facet_columns?, is_default?, slug? }`; `is_default` true takes the flag from whichever source held it (`08` §1); `409` when the name is taken, and a taken slug is a field error |
| `GET /api/sources/{id}/columns` | **V** | `TableDetails` of that one table — the only introspection a viewer reaches, scoped to a table an administrator exposed (ADR 0025). What the column picker and the row detail are built from |
| `GET /api/sources/{id}/facets` | **V** | the column names the logs page offers values of (`08` §3c): the source's `facet_columns`, or, when it has none, the ones its datasource names — on ClickHouse the `LowCardinality` text columns — the body column left out |
| `POST /api/logs/attribute-keys` | **V** | `{ source, time_range, timezone, run_id?, refresh? }` → `{ columns: [{ column, keys: [{ steps, type, count }] }] }`: the keys of every column holding attributes, from a sample of the range, for the query box to offer (`08` §3d) |
| `POST /api/logs/facet-values` | **V** | `{ source, time_range, timezone, column, run_id?, refresh? }` → `{ column, values: [{ value, count }], distinct }`: the 100 most frequent values of that column over the range alone, `distinct` how many there are in all (`08` §3c) |
| `POST /api/logs/search` | **V** | one page of the list (`08` §3): `{ source, time_range, timezone, query?, where_sql?, facets?, columns?, order?, limit?, cursor?, run_id?, refresh? }` → `{ result, shown, cursor?, from, to, inlined?, warnings }`. One **window** of the range per request (`08` §3): `cursor.window` names it, a short or empty answer with a cursor goes on, and every request after the first sends the absolute `from`/`to` the first answered. `limit` is 1–200, default 200. `shown` names the result columns to display, in order: an expression of a default select comes back under its alias, and the key columns the row detail needs are selected but not shown. `columns` is left out to get the source's own default select, which is the only one that may hold an expression. An absent `cursor` in the answer means the range is read to its end. `where_sql` is raw SQL and every role may send it (ADR 0025). `facets` is `{ column: [value, …] }`, a JSON null among the values being the rows where the column is NULL (`08` §3c) |
| `POST /api/logs/histogram` | **V** | the same filters, `facets` included, counted per bucket: `{ …, max_points?, window? }` → `{ result, from, to, interval_seconds, series, inlined?, next_window? }`. With `window`, only that window is counted, in the buckets of the whole range. Empty buckets are left out; the page fills them from the range and the interval |
| `POST /api/logs/row-keys` | **V** | `{ source, columns }` → `{ source_id, table, missing_key_columns }`: the key columns of that source's table which a result of those columns lacks (`08` §3e). Empty = a row of the result may be read whole with `POST /api/logs/row`. For a caller that names its source, an `events` panel; `404` for an unknown source |
| `POST /api/logs/row` | **V** | `{ source, keys, run_id? }` → every column of that row. `keys` are the table's key columns and the values the list showed; only the names introspection confirms are key columns are used |
| `POST /api/logs/cancel` | **V** | `{ run_id }`: ends a search of the caller's own that is still on its way |
| `GET /api/alerts/destinations` | E (A full) | E: id, name, kind and options' id and name only, to choose from in a policy. A: every field but the token |
| `POST/PUT/DELETE /api/alerts/destinations[/{id}]` · `GET …/{id}` · `POST …/{id}/test` | A | alert destinations (`09` §1, §6). A Slack bot token is never returned, only `slack.bot_token_set`. `DELETE` of one that policies send to, and `PUT` without options that policies chose, answer `409` with `details.alert_policies` unless `?confirm=true`. `test` posts a fixed message: `204`, or `502 mail_error` / `slack_error` with the destination's own words |
| `GET /api/alerts/policies[/{id}]` · `GET /api/alerts/conditions` · `GET /api/alerts/conditions/{id}` | V | alert policies and conditions (`09` §1), conditions by name; a condition's fields are under `definition`, its failing state under `failure` |
| `POST/PUT/DELETE /api/alerts/policies[/{id}]` · `POST/PUT/DELETE /api/alerts/conditions[/{id}]` | E | the closing rules of `09` §4 (Q7, Q12, Q13, Q16) apply; a condition's `policy` may change; deleting a policy that conditions refer to is `409` with `alert_conditions`; saving a condition runs its query once (`09` §6) |
| `PUT /api/alerts/conditions/{id}/enabled` | E | `{ enabled }` → the condition: on or off alone, its query not run (so a failing one can be turned off); off withdraws it from its issues (`09` §4) |
| `POST /api/alerts/conditions/preview` · `GET …/conditions/starter?connection=` | E | `{ definition, range, timezone }` → `{ from, to, threshold, signals, breaches }` (`09` §3); the starter query of the connection's database → `{ sql, time_column, value_column }` (`09` §8) |
| `GET /api/alerts/issues?state=open|closed&condition=` · `GET …/{id}` · `POST …/{id}/close` | V | newest first; one issue comes with its timeline, `{ issue, events }`. Any role closes an issue; closing a closed one answers it unchanged |
| `GET /api/alerts/issues/{id}/rows-queries` | E | `{ conditions: [{ condition, queries: [{ signal, sql }], refusal?, column? }] }`: each condition's query rewritten as one of its rows (contract 09 §8, ADR 0031); `signal: {}` is every signal's |
| `GET/POST/PUT/DELETE /api/users[/{id}]` · `POST /api/users/{id}/password` | A | last-admin rules of contract `01` |
| `POST /api/me/password` · `PUT /api/me/preferences` | V | preferences: `timezone`, `theme`, `language` (`en` \| `it`). A null field means "not chosen" and the client falls back to its own default |
| `GET/POST/DELETE /api/me/tokens[/{id}]` | E | clear token returned once by `POST` |
| `GET /api/users/{id}/tokens` · `DELETE /api/users/{id}/tokens/{tokenId}` · `POST /api/users/{id}/logout-everywhere` | A | admin lists (name, prefix, last used) and revokes any user's tokens; ends all their sessions |

## 4. Running panel queries (viewers never send SQL)

`POST /api/dashboards/{id}/query`

```json
{ "version": 12, "panel_ids": ["mrr", "signups_by_channel"],
  "time_range": { "last": "7d" }, "filter_values": { "plan": ["pro"] }, "timezone": "Europe/Rome" }
```

- The server loads the SQL from the stored document version; the client supplies only variable values, which are
  validated against the declared filter types and bound (contract `03`).
- Response: one entry per panel: `QueryResult` or an error (`03` §9; database messages hidden from viewers), plus the
  resolved absolute `from`/`to` and `interval_seconds` so the UI can label axes consistently. Each entry also has
  `inlined` = `{ sql, connection_type }`, the inlined SQL of `03` §9 and the connection type that names its dialect,
  for every role; absent when the query never had its values. A panel with its own time range (`02` §4) also has
  `from`, `to` and `interval_seconds` in its entry: the ones it ran with, in place of the response's. `uses_time_range`
  (owner, 2026-10-14) is true when the query names both `{{from}}` and `{{to}}` (as lexed, `03` §2): its result is of
  that range, and a time axis spans it (`07` §3). `variables` (owner, 2026-11-17) lists the placeholders the query
  names, in order of first use, built-ins included, as lexed (`03` §2); empty when the query never got as far as being
  read. The filters a panel follows are those of the document among them (`07` §3).
- Loading strategy (owner delegated the choice): the browser sends **one request per panel** (`panel_ids` with a single
  id) with bounded parallelism, so fast panels render without waiting for slow ones. The endpoint still accepts several
  ids; identical queries are de-duplicated by the single-flight cache (`03` §8).
- `filter-options` works the same way for query-driven filters: `{ version, filter, time_range, filter_values }`.
- Verified shapes (M4): request `{ version, panel_ids[], time_range, filter_values{}, timezone, refresh? }`; response
  `{ current_version, from, to, interval_seconds, panels[{ panel_id, result?, error?{kind,message} }] }`. In
  `filter_values` a missing name takes the filter's default and JSON `null` unsets it. The whole request is refused
  (`400`) for an unknown filter, a wrongly typed value, an unknown or text panel, a bad time range or timezone;
  per-panel errors are query errors only. `filter-options` also takes `timezone` and returns `{ current_version,
  result?, error? }`. `refresh: true` bypasses and refreshes the cache (ADR 0018).
- `version` lets a viewer keep working on the version they loaded; when it is no longer current the response carries
  `current_version` so the UI can offer a reload.

## 4a. AI settings and chat (ADR 0021, `milestones/M13-chat.md`)

- `GET/PUT /api/admin/ai` (A): `{ provider, base_url?, has_api_key, model, fallback_model?, enabled, knowledge, updated_at? }`
  (`fallback_model`: where a chat turn goes when `model` is rate limited; same provider and key); `PUT`
  takes `api_key?` (absent = keep). `POST /api/admin/ai/models` → `{ models }` (`502 ai_provider_error` with the
  provider's message when it cannot list) and `POST /api/admin/ai/test` → `{ ok, message? }` take the same body as
  `PUT` and work on it, saved or not; without `api_key` the stored key is used, for the same provider and base URL only. `GET /api/chat/status`
  (every role) → `{ enabled }`. Connections take and return `knowledge` (admins only).
- `POST /api/chat/dashboard` (every role) and `POST /api/chat/explore` (E); session only, bearer tokens refused; body
  ≤ 1 MiB. Body: `{ conversation: [{ role, text, context?, actions? }], context: { dashboard_id, draft? } }` (Explore:
  `{ conversation }`, the editor state travels in each user message's `context`: `connection_id`, `sql`,
  `variables`, `view` (the table or chart on screen), `last_error` — never rows). The server keeps no conversation; the browser re-sends messages unchanged,
  so that the providers' prefix caches hold: the system prompt (role text, authoring guide, knowledge) is stable, each
  user message is read with its own context, each assistant message with the `actions` its turn ended with, the draft
  only with the newest message.
- Answer: `text/event-stream` — `text {delta}`, `tool_started {id,name}`, `tool_finished {id,name,ok}`,
  `draft {document}`, `query {connection_id,sql,variables?,view?}` (`view`: the table or line / bar chart the page then shows), `usage {input_tokens,output_tokens}`,
  `retrying {chars}`, `error {kind,message,retry_after_seconds?}`, always ending with `done {actions?}`;
  `: keep-alive` comments, the first of them as the stream opens — before the provider is asked, because the engine
  closes a response that has written nothing within its write timeout (10s), which is less than a slow first token.
  What was emitted before an error stays valid. A draft is saved by the page with `PUT /api/dashboards/{id}`;
  `POST /api/dashboards/yaml` (E) validates an unsaved document like a save and returns its YAML ("Open in the YAML
  editor" from a draft).
- Error kinds (`ChatErrorKind`): before the stream, as JSON errors, `not_configured` (409),
  `conversation_too_large` (413); in `error` events `superseded` (one running chat per user, the newest
  wins: a new turn ends the user's older one, which may belong to a page they left), `context_window_exceeded`, `tool_rounds_exceeded`,
  `max_output_tokens`, `refusal`, `content_filter`, `rate_limited`, `no_credits`, `authentication`,
  `provider_unavailable`, `provider_error`, `internal`. The provider's own words go to admins only.
- A turn whose model answers `rate_limited` moves to the fallback model of the AI settings, when one is set, and
  stays with it for the rest of the turn: the same question, asked of the other model at once rather than after the
  wait. The `chat_message` audit line names the model that answered, which is not always the one the settings name.
  Without a fallback the turn ends with the error, as before.
- An answer the provider cuts short past its first byte is asked again, up to twice per turn, before it becomes an
  error: `retrying {chars}` says the last `chars` characters of `text` belong to no answer and the page drops them.
  The tools of a round run only once its stream ended, so a round that is asked again ran none and changed nothing.
  Both attempts are the provider's to bill, so `usage` counts both. What fails before the first byte is retried by
  the provider client instead and is never a `retrying` event.
- Limits: 25 tool rounds per message, 8 192 output tokens per model call, tool results cut at 15 000 characters with
  a note, `run_query` defaults to 50 rows in the chat (the MCP tool default of `05` §4.1 stays 100), one running chat
  per user, 4 concurrent query tools per user, the query guards of `03`.
- Viewers: `list_dashboards`, `get_dashboard`, `get_dashboard_outline`, `get_panel`, `render_dashboard` on what they
  may see; database error texts stay hidden from them as in §4.

## 4b. Email and invitations (ADR 0023, `milestones/M15-invitations.md`)

- `GET/PUT /api/admin/email` (A): `{ provider, host, port, security, username?, has_password, from_address,
  from_name?, enabled, updated_at? }`; `PUT` takes `password?` (absent = keep). `POST /api/admin/email/test
  { settings, recipient? }` → `{ ok, message? }`: sends with the form's values, saved or not; the stored password only
  for the same host and username.
- `GET /api/invitations` (A) → pending and expired; `POST /api/invitations { email, display_name, role, language }` →
  `201 { invitation, link, email_sent, email_error? }` (an email that has a pending invitation renews it; `409` when
  a user has it); `POST /api/invitations/{id}/renew` → the same answer with a new token and 48 h; `DELETE …/{id}`.
  `link` = `IKKEN_PUBLIC_URL`, else the origin of the admin's request, + `/invite/<token>`; the clear token is
  returned only there.
- Anonymous, throttled per client address like login (only unknown tokens count): `GET /api/invitations/accept/{token}`
  → `{ email, display_name, language }`; `POST … { password }` → the `/api/me` answer and the session cookie, as login.
  `404` unknown / used / renewed, `410 expired`, `400` password rules (the invitation stays), `409` email taken,
  `429`, `503` before setup.

## 4c. Live Explore tabs (ADR 0029)

`GET /api/explore/live` upgrades to a WebSocket; editor+, **session cookie only** (an API token is `403`), and the
upgrade is refused (`403`) when `Origin` is not this app's (cross-site WebSocket hijacking): with `IKKEN_PUBLIC_URL`
it must be that URL's origin, as for CSRF (§2); without, its host and port must be the request's `Host`; a request
without `Origin` is refused. A `GET` that passes these checks but is no upgrade is `426`. Every Explore page opens
one on load, with no action of the person's, and closes it when it leaves. Frames are JSON objects with a `type`
(`ikken.shared.TabFrame`, `ServerFrame`); a frame of an unknown `type` is ignored.

- tab → server `hello { tab_id? }`, the first frame (anything else closes the socket); server → tab `welcome
  { tab_id }`. A tab keeps its id for reloads in `sessionStorage`; an id that is not one the server hands out (a
  UUID), or one already held by another open socket of the same user (a duplicated tab copies `sessionStorage`), is
  replaced by a new one.
- tab → server `state { connection?, saved_query?, sql_head? }` — the connection's slug, the saved query's name, the
  first 200 characters of the editor (the server cuts each to 200) — 500 ms after a change and with every new
  socket; `active` when the tab gains focus or a key is pressed in it, at most every 5 s — what `list_explore_tabs`
  (`05` §3b) reports.
- server → tab `query { event_id, connection_id, sql, variables, view?, time_range? }`: put in the editor and run, as
  `ChatEvent.Query`. The tab answers twice: `received { event_id }` once the query is in its editor (or
  `refused { event_id, error: { kind, message? } }`, a connection it does not list), then `finished { event_id,
  status: ok | query_error | needs_variables | cancelled | superseded, row_count?, truncated?, error?,
  missing_variables }` when the run ends — at once for `needs_variables`, since Explore does not run with a
  placeholder left empty. A `finished` without `received` counts as both. What the MCP tool waits for: `05` §3b.
- The server pings every 20 s and closes a socket without an answer for 40 s; a frame over 64 KiB closes it. A lost
  socket reconnects after 1 s, doubling to at most 30 s, with the same `tab_id`.

The registry is in memory, per user (one Ikken process).

## 4d. Panel snapshots shared by link (ADR 0034)

`POST /api/dashboards/{id}/panels/{panelId}/shares` — **V**, whoever may view the dashboard (`VIEW_DASHBOARDS` on it).
Body `ikken.shared.CreatePanelShareRequest`: `{ version, image, time_range, filter_values?, timezone }`.
- `image` is the panel's PNG, base64 (standard alphabet, padded). It must start with the PNG signature and its `IHDR`;
  each side 1–4096 px, at most 720 KiB once decoded (`MAX_SHARE_IMAGE_BYTES`) — else `400` on `image`:
  `invalid_image`, `image_too_large { max }` (bytes), or `out_of_range { min, max }` on `image.width` / `image.height`.
- `version` must be a stored version holding `{panelId}`: an unknown version or panel is `404`. Only the current
  version is open to a viewer; an older one needs the editor role (as `GET …/versions/{n}`).
- `time_range` and `timezone` are checked as for a panel query (§4); `filter_values` (filter name → wire value) may
  name only the version's filters (`unknown_variable { name }` on `filter_values.<name>`), each with a value of the
  filter's type (`wrong_variable_type`, as for a panel query). With the panel's tab they are kept to open the dashboard as it was shared; they are not
  re-run.
- A deleted dashboard is `409 conflict`. Without an https `IKKEN_PUBLIC_URL` the request is `409 conflict` ("Sharing
  needs IKKEN_PUBLIC_URL to be an https address"); `GET /api/info` carries `panel_sharing: true|false` for the page.
- `201` → `{ url, expires_at }`, `url` = `{IKKEN_PUBLIC_URL}/s/{token}`. The token (256 random bits, base64url) is
  returned once; only its SHA-256 is stored. `expires_at` = now + `IKKEN_SHARE_TTL_DAYS` (default 365, at least 1).
  Each request makes a new share; there is no list and no `DELETE` (no revocation, ADR 0034 §6).

Both anonymous routes are outside `/api`, before the single-page application, and need no session (only the setup
gate). An unknown, malformed or expired token is `404` with an empty body, the same for all three.
- `GET /s/{token}` → `text/html`, `Cache-Control: no-cache`, `noindex`: **the picture alone** — `twitter:card`
  `summary_large_image`, `twitter:image`, `og:type` `website`, `og:url`, `og:image` `{IKKEN_PUBLIC_URL}/s/{token}.png`
  with `og:image:type`, `og:image:width` and `og:image:height` read from the PNG; **no** title, description, site
  name or `<title>`. With any of them Slack drew the picture as a small thumbnail beside the text, whatever the tags'
  order, the card type, the picture's proportions or `og:type`; with the picture alone it draws it large (owner,
  2026-11-17, four ways of the page compared side by side in a real workspace). A script sends a person on to
  `{IKKEN_PUBLIC_URL}/d/{id}` with the shared tab, range and filters in the query string of contract 07 §2 (always
  written, defaults included); a link in the body, named after the panel (the dashboard for a panel without a title),
  does the same without JavaScript. Bots do not run it.
- `GET /s/{token}.png` → `image/png`, the bytes as uploaded, never a redirect; `Cache-Control: public,
  max-age=3600`, `X-Content-Type-Options: nosniff`.

Expired rows are deleted every hour by a job inside the server process; a dashboard's purge deletes its shares.

## 5. Errors

JSON body `{ "error": { "kind", "message", "details"? } }` with the matching status: `400 validation` (with
`details.errors[{ path, code, params, message }]` — `code` + `params` are stable and translated by `web`, which falls
back to the English `message` for an unknown code; `message` is what API and MCP clients read), `401`, `403 forbidden`, `404 not_found`, `409 conflict`, `422` query errors,
`413 payload_too_large` (bodies over 1 MiB), `429 throttled` (with `Retry-After`), `503 setup_required`. Field
limits (`too_long {max}`): names and change messages 200 characters, SQL 100 000, `run_id` 64, a log query 4 000 and
a log condition 10 000 — a condition is a boolean expression, not a statement. Codes the logs page adds:
`unknown_table`, `unknown_column`, `wrong_column_type`, `invalid_expression` (a source that does not match its
database), `invalid_query` (`params.problem`, `offset`, `length` — one shape whether the query's shape or its meaning
is wrong, so the page underlines both the same way), `reserved_variable` and `too_many_equal_instants`. Exception messages and stack traces are never returned.

## 6. Open questions

1. Confirm the *Proposed* items (session lifetimes, CSRF approach, throttling, password length).
