# 05 — MCP server and tools

**Status:** draft for owner review (2026-09-19). *Proposed* = not yet confirmed by the owner. Decided inputs:
ADR 0007 (+update), 0008, 0012, 0017; owner answers (whole document + panel tools; JSON; MCP is editor+).
Background: `docs/spikes/0.2b-mcp-kotlin-sdk.md`.

## 1. Transport and authentication

- Endpoint `POST /mcp`, MCP Streamable HTTP in **stateless** mode with JSON responses (*Proposed*, recommended by the
  spike): no session id, GET/DELETE → 405, no server→client notifications, sampling or elicitation. Works behind any
  reverse proxy.
- `Authorization: Bearer <token>` on every request: an API token (contract `01` ApiToken) or an OAuth access token
  (ADR 0020, contract `06` §1a). Missing/invalid/revoked token, disabled user or viewer role → `401`/`403` before any
  MCP processing; with OAuth on, the `401` carries `WWW-Authenticate: Bearer resource_metadata="…", scope="mcp"`.
- Implementation (spike-proven): hand-written Ktor route inside `authenticate {}` that builds one SDK `Server` per
  request with the authenticated user captured by the tool closures. To be replaced by the SDK's `Route.*` variant when
  it ships. SDK pinned (contract `00`).
- Host / Origin validation: `/mcp` authenticates by bearer token only (a session cookie is never accepted — tested),
  which a web page cannot make a browser send. With `IKKEN_PUBLIC_URL` **set**: `Host` must be its host or loopback.
  **Unset** (local / LAN installs): any `Host`; an `Origin` header, when present, must match the request's host or
  be loopback. Refusals are `403`. Bodies over 1 MiB → `413`.
- Tools call the same `core` services as `/api`, with the same `Authorizer` (contract `01` §3).
- Nothing in the tools depends on how the user was authenticated (API token or OAuth, M12).

Clients: those that can send a static bearer header (Claude Code, Cursor, …) use API tokens; hosted connectors
(claude.ai, Claude Desktop, ChatGPT) use OAuth on a public `https` install — built, not yet verified with them (M12).

## 2. Conventions

- Inputs/outputs are JSON. Dashboard documents use the canonical JSON model of contract `02`.
- Every tool declares `inputSchema` and `outputSchema`; results are returned as `structuredContent` and duplicated as
  JSON text content for clients that ignore structured output (*Proposed*).
- The SDK validates nothing: each tool decodes and validates its arguments itself and returns a validation error
  instead of throwing.
- Errors: `isError = true` with `{ kind, message, details? }`. Kinds: `validation` (with `errors: [{ path, code, params, message }]`
  from `02` §6), `conflict` (with `current_version`), `not_found`, `forbidden`, and the query error kinds of `03` §9.
  Exception messages are never forwarded.
- Every mutating dashboard tool takes `base_version` (except create) and an optional `message`, produces a full new
  version with `source = mcp`, and returns `{ dashboard_id, version, url }`. `url` is the dashboard's address in the
  web app so the LLM can hand it to the user.
- Audit log lines for `run_query` and all mutations (contract `01` §4).

## 3. Tools

### Authoring help
| Tool | Purpose |
|---|---|
| `get_authoring_guide` | Returns the dashboard JSON Schema plus a concise guide: variables and built-ins, per-dialect list syntax (`IN {{v}}` vs `= ANY({{v}})`), time-bucketing examples with `{{interval_seconds}}` and `{{timezone}}`, grid rules, palette color names. The server `instructions` tell the client to call it before authoring. |

| `get_domain_knowledge` | — → `{ instance_knowledge, connections: [{ slug, name, knowledge }] }`: what the administrators wrote about the data (ADR 0021); only connections that have a text. Named in the server `instructions` and in the guide's workflow. |

### Data discovery (read-only, guarded — `03` §5)
Every `connection_id` argument takes a connection **slug** or **id**; `connection_not_found` means neither matched.
| Tool | Input | Output |
|---|---|---|
| `list_connections` | — | `[{ slug, id, name, type }]` — never settings or secrets. The `slug` is what to write in `connection_id` arguments and in `query.connection`; the `id` is accepted as well (ADR 0024). |
| `list_schemas` | `connection_id` | schemas / databases |
| `list_tables` | `connection_id`, `schema` | tables with comments, approx. rows when available |
| `describe_table` | `connection_id`, `schema`, `table` | columns, types, comments, key hints |
| `run_query` | `connection_id`, `sql`, `variables?` (typed values for `{{…}}`), `time_range?`, `max_rows?` (1–10 000, default 100) | `columns`, `rows` (≤ `max_rows` and ≤ the connection's `mcp` row limit, `03` §5), `truncated`, `duration_ms` |

### Dashboards
| Tool | Input | Notes |
|---|---|---|
| `list_folders` / `create_folder` | — / `name` | |
| `list_dashboards` | `folder_id?`, `search?`, `include_deleted?` | id, title, folder, current version, `created_at`, `updated_at`, `updated_by` |
| `get_dashboard` | `dashboard_id`, `version?` | document + metadata |
| `get_dashboard_outline` | `dashboard_id` | title, filter names, filter groups (id, label, filter names), tabs → panels (id, title, view type, layout); no queries |
| `get_panel` | `dashboard_id`, `panel_id` | one panel + its tab id + `current_version` |
| `validate_dashboard` | `document` | dry-run of save validation; no write |
| `create_dashboard` | `document`, `folder_id?`, `message?` | |
| `save_dashboard` | `dashboard_id`, `base_version`, `document`, `message?` | whole-document replace |
| `add_panel` | `dashboard_id`, `base_version`, `tab_id`, `panel` | fails if the layout overlaps; *Proposed*: `layout` may be omitted → placed at the bottom of the tab |
| `add_tab` | `dashboard_id`, `base_version`, `tab` | appends a whole tab with its panels; large dashboards are built tab by tab |
| `update_panel` | `dashboard_id`, `base_version`, `panel_id`, `panel` | replaces that panel entirely |
| `remove_panel` | `dashboard_id`, `base_version`, `panel_id` | |
| `set_filters` | `dashboard_id`, `base_version`, `filters`, `filter_groups?` | replaces the filter list, and the groups when `filter_groups` is given (left out, the groups are kept) |
| `move_dashboard` | `dashboard_id`, `folder_id?` | no new version |
| `delete_dashboard` / `restore_dashboard` | `dashboard_id` | soft delete; purge is not available via MCP |
| `list_versions` | `dashboard_id` | version, author, source, message, created at |
| `restore_version` | `dashboard_id`, `base_version`, `version` | creates a new version (copy) |

### Verification
| Tool | Input | Output |
|---|---|---|
| `render_dashboard` | `dashboard_id` **or** `document`, `tab_id?`, `panel_ids?`, `time_range?`, `filter_values?`, `sample_rows?` (0–20, default 3) | per panel: `status` (`ok` \| `error` \| `unset_variable`), error, result columns, `row_count`, first `sample_rows` rows, `truncated`, `duration_ms`, and result-shape problems (`x`/`y`/`series`/table columns missing, non-numeric `y` — `02` §6.3) |

Rendering a not-yet-saved `document` lets the LLM verify before saving. Screenshots are not in the MVP.

### Alerts (contract `09` §7, M19)
Every role reads policies and issues and closes issues, and editors write. Destinations are not managed over MCP.
Policies, conditions and issues come in their `/api` forms (`06` §3).
| Tool | Input | Output |
|---|---|---|
| `list_alert_policies` | — | `policies`, and `destinations` as `{ id, name, kind }` (empty for a role that may not choose them) |
| `get_alert_policy` | `policy_id` | the policy alone (`09` Q16) |
| `create_alert_policy` / `update_alert_policy` | the policy / `policy_id`, `policy` | the policy; an update replaces it, and a new grouping or disabling closes its open issues |
| `list_alert_conditions` | — | `conditions`, by name, each with its `policy` |
| `create_alert_condition` / `update_alert_condition` | the condition (`policy`, `name`, `enabled?`, `definition`) / `condition_id`, `condition` | the condition; saving runs the query once (`09` §6); an update may change `policy` (`09` Q16) |
| `preview_alert_condition` | `definition`, `time_range?` (default the last 24 h) | `from`, `to`, `threshold`, per signal `{ signal, buckets, min, max, last }`, and the `breaches` spans; counts against the per-token cap, as it runs a query |
| `list_issues` | `state?`, `condition_id?` | `issues`, newest first |
| `close_issue` | `issue_id` | the issue |

The authoring guide has an "Alerts" section: the one-row-per-bucket-and-signal shape, bucketing in UTC with
`{{interval_seconds}}`, the modes, the maxima of `09` §1 and the preview's range, and "preview first". The chat does
not get these tools.

### Arguments written as strings (M13)
A free-form JSON argument (`document`, `panel`, `tab`, `filters`) that arrives as a string holding a JSON object or
array is read as what it holds: a real model behind OpenRouter wrote them so and gave up on the `wrong_type` error.

### The chat uses the same tools (ADR 0021)
The chat agent of contract `06` §4a runs in-process with these tool definitions and error JSON. It gets the read
tools, plus draft tools that change the document carried by the request instead of saving (`set_document`,
`add_panel`, `update_panel`, `remove_panel`, `add_tab`, `set_filters`, `validate_draft`, `render_draft`), plus
`set_query` in Explore. In the chat, reads of the current dashboard answer from the draft. No chat tool saves, deletes,
moves or restores.

## 3b. Showing queries in the user's Explore tabs (ADR 0029)

The token's user's open Explore tabs, as the server knows them through contract `06` §4c.

| Tool | Input | Output |
|---|---|---|
| `list_explore_tabs` | — | `{ tabs: [{ tab_id, connection?, saved_query?, sql_head?, last_active_at, opened_at, last_query? }] }`, most recently active first; `connection` is the slug, `saved_query` the name, `sql_head` the first 200 characters of the editor; `last_query` is `{ outcome, sent_at, row_count?, truncated?, error?, missing_variables }` of the last query sent there |
| `show_in_explore` | `tab_id?`, `connection_id`, `sql`, `variables?`, `view?`, `time_range?` | `{ outcome, tab_id?, row_count?, truncated?, error?, missing_variables, explore_url?, tabs }` |

`show_in_explore` puts the query in the tab's editor as one undoable change and runs it there, as the chat's
`set_query` does; the tool executes nothing itself. Checked before sending, with the chat's checks: the connection
(`connection_not_found`), the SQL's template, `time_range`, and no `text` view. Without `tab_id` and with exactly one
tab open, that tab is used. `error` is `{ kind, message? }`. Not audited by the tool: the run is the tab's Explore
run, audited as one.

**What the tool waits for.** Two things, one after the other (contract `06` §4c):
1. **Delivery** — the tab answers `received` once the query is in its editor, at most **5 s**. Nothing in time is
   `not_delivered`: the tab is gone, asleep or stuck.
2. **The run** — the tab answers `finished` when its Explore run ends. The run is bounded by the connection's
   `explore` timeout (`03` §5: 60 s built in, up to 600 s), so the tool waits for that timeout plus 5 s, and **at most
   `T_max` = 50 s** since the call began (owner, 2026-11-04: the official MCP TypeScript SDK gives up on a request
   after 60 s by default, and a stateless `/mcp` sends no progress that would extend it). Past it the outcome is
   `running`: the query goes on in the tab, the person sees it there, and `list_explore_tabs` reports how it ended.

`outcome`:
- `shown` (with `row_count`, `truncated`); `query_error` (the query error of `03` §9, or a refusal of the run);
- `needs_variables` (with `missing_variables`): the SQL has placeholders with no value, so Explore asks the person
  for them instead of running — answered at once, since nothing runs until the person fills them in;
- `cancelled`: the person stopped the run, or opened another query; `superseded`: the person, or a later
  `show_in_explore`, ran something else in that tab before it ended;
- `refused` (with `error`): the tab did not take it — a connection it does not list, e.g. one created after it loaded;
- `not_delivered`, `running`: above; `tab_closed`: the tab was closed or reloaded during the run;
- `no_tab`: no Explore tab open — `explore_url` is the address for the user to open;
- `tab_required`: no `tab_id` and more than one tab open — `tabs` lists them, and **the model asks the user which
  one** (owner, 2026-11-04); the tool description and the server `instructions` say so;
- `tab_not_found`: the `tab_id` is not, or no longer, open — `tabs` lists those that are.

A query sent while its tab is reconnecting is not queued: it is `not_delivered`. Not offered to the in-app chat, which
has `set_query`; `time_range` is in `ChatEvent.Query` and in `set_query`'s arguments, so the chat can set it too.
Decided by Claude where the owner left it to it (2026-11-04): no queueing, `sql_head` reported, `time_range` in the
chat as well, one Ikken process only (ADR 0029); and, found while building, the outcomes `refused` and `tab_closed`.

## 4. Tool schemas

*Proposed:* JSON Schemas for tool inputs and for the dashboard document are generated from the kotlinx.serialization
descriptors of the `shared` model by a small in-house generator, so they cannot drift from the code; descriptions come
from an annotation. Feasibility to be checked at the start of M8; fallback is hand-written schemas.

## 4.1 As built (M8)

Schemas are generated from the serialization descriptors (none hand-written; descriptions from `@Description`).
Document-sized values (`document`, `panel`, `filters`, `view`) are generic JSON in tool schemas, pointing to
`document_schema` of `get_authoring_guide`, to keep `tools/list` small (38.6 KB). Errors are returned as JSON text
only (no `structuredContent`), so clients that validate structured output against the output schema are not broken.
`run_query`: `max_rows` default 100, max 1000; time range default last 7 days. At most 4 concurrent `run_query` /
`render_dashboard` executions per token (`too_many_concurrent_queries`, retryable). A viewer's token answers 401.

## 5. Open questions

1. Confirm the *Proposed* items (stateless mode, allowed hosts source, structured + text duplication, omitted layout
   placement, sample size, schema generation).
Decided (ADR 0018): saved Explore queries are **readable** through MCP (`list_saved_queries`, `get_saved_query`), not
writable; `run_query` and `render_dashboard` share a small fixed cap of concurrent executions per token (value fixed
in the MCP milestone).
