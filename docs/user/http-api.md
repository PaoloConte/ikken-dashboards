# HTTP API with an API token

The web app talks to the server through a JSON API under `/api`. Scripts can use the same API with an API token: list
and back up dashboards, save a dashboard kept in a Git repository, run a dashboard's panels, run a query.

This API is the one the web app is built on. It is **not versioned**: a release may change it. Every answer carries
the header `X-Ikken-Version` with the release of the server, so a script can check which release it talks to.

## Authentication

1. Create a token: your name at the bottom of the sidebar → **API tokens** → **New token**
   ([Users and roles](users-and-roles.md#api-tokens)). Only editors and administrators have tokens.
2. Send it on every request:

```bash
curl -H "Authorization: Bearer ikk_…" http://localhost:8080/api/me
```

- The token acts as its owner, with the owner's role. A token whose owner is disabled or has become a viewer is
  refused, like a revoked or expired one: `401` with `kind` `unauthorized`.
- Requests with a token need neither the `X-Ikken-Request` header nor a matching `Origin`: those checks protect the
  browser session only.
- A few routes refuse tokens and answer `403`: sending a message to the chat (`POST /api/chat/…`), approving or
  denying an OAuth client, and Explore's live connection (`GET /api/explore/live`).
- Opening a dashboard with a token does not count as a view: it does not appear under "Recently viewed".
- OAuth access tokens (hosted MCP clients) work on `/mcp` only, never on `/api`.

## Conventions

- Bodies are JSON (`Content-Type: application/json`), at most 1 MiB. Field names are `snake_case`.
- A request body with a field the endpoint does not know, or that cannot be decoded, answers `400` "Malformed
  request".
- Instants are ISO-8601 UTC strings (`2026-11-03T09:00:00Z`).
- A **time range** is `{ "last": "7d" }` — a count and a unit: `m` minutes, `h` hours, `d` days, `w` weeks, `M`
  calendar months — or `{ "from": "<instant>", "to": "<instant>" }`.
- A **timezone** is an IANA name (`Europe/Rome`, `UTC`); it decides where days and months begin.
- Wherever a connection is named, its id or its slug may be used.
- Lists are returned whole, except the versions of a dashboard.
- While the first-run setup is not done, every route answers `503 setup_required`.

## Errors

Every error has the same body:

```json
{ "error": { "kind": "validation", "message": "Invalid request", "details": { "errors": [
  { "path": "tabs[0].panels[1].layout", "code": "overlap", "params": { "panel": "revenue" }, "message": "…" } ] } } }
```

`kind` is stable; `message` is English text for people. `details` is `null` except where it is listed below, and
then only the listed fields carry values. Answers in general include fields without a value as `null`.

| Status | `kind` | When |
|---|---|---|
| `400` | `validation` | Invalid input. `details.errors` lists each problem with its `path` in the request or the document, a stable `code` and its `params`. |
| `401` | `unauthorized` | No token, unknown, revoked or expired token, or its owner is disabled or a viewer. |
| `403` | `forbidden` | The token's owner may not do this (e.g. an editor on an admin route), or the route refuses tokens. |
| `404` | `not_found` | Unknown path or id, or something the owner may not see. |
| `409` | `conflict` | A name already in use, a non-empty folder, a deleted dashboard, or a save based on an old version (`details.current_version`). |
| `413` | `payload_too_large` | The body is over 1 MiB. |
| `422` | `invalid_template`, `unset_variable`, `statement_not_allowed`, `connection_not_found`, `connection_failed`, `connection_busy`, `timeout`, `cancelled`, `read_only_violation`, `database_error` | A query could not run. `unset_variable` has `details.variable`. `connection_busy`: the connection's places for queries were all taken until this query's own time limit ran out; nothing was sent to the database, repeat later. |
| `500` | `internal` | An unexpected failure; the server log has the cause. |
| `503` | `setup_required` | The first-run setup is not done. |

## Endpoints

Role: **E** editor and administrator, **A** administrator only. Endpoints not listed here (log sources and the logs
page, alerts, AI and email settings, invitations, connected OAuth apps, your password and preferences, creating and
testing connections, the YAML editor's preview) also accept tokens, but for the routes named above that refuse them,
and are not described on this page.

### Server and account

| Method and path | Role | Answer |
|---|---|---|
| `GET /api/info` | anyone | `{ name, version, version_retention, panel_sharing }`; without a token only `{ name }`, and `sso_display_name` when [single sign-on](users-and-roles.md#single-sign-on) is configured |
| `GET /api/me` | E | `{ user, preferences }`; a **user** is `{ id, email, display_name, role, disabled, created_at, updated_at, has_password, sso_linked }` — `has_password` false for someone who signs in through the identity provider only, `sso_linked` true once linked to an account there |
| `GET /api/me/tokens` | E | your tokens: `[{ id, name, prefix, created_at, last_used_at, expires_at }]` — never the token itself |
| `POST /api/me/tokens` | E | body `{ name, expires_at? }` → `201 { token, info }`; `token` is the clear token, returned only here |
| `DELETE /api/me/tokens/{id}` | E | revokes it → `204` |

### Folders

| Method and path | Role | Answer |
|---|---|---|
| `GET /api/folders` | E | `[{ id, name, created_at }]` |
| `POST /api/folders` | E | body `{ name }` → `201` the folder; `409` when the name is taken |
| `PATCH /api/folders/{id}` | E | body `{ name }` → the folder |
| `DELETE /api/folders/{id}` | E | `204`; `409` while it contains dashboards |

### Dashboards

A dashboard is a JSON document, the same one the YAML editor shows as YAML: see the
[Dashboard YAML reference](dashboard-yaml.md). The server returns it in canonical form, with fields at their default
value left out.

In the answers below, a **dashboard** is `{ id, folder_id, title, current_version, created_by, created_at,
deleted_at, deleted_by }` (`folder_id` null = the root) and **details** are `{ dashboard, version, document,
warnings }`, where `version` is `{ version, author_id, author_name, created_at, source, message, restored_from }`
and `warnings` are findings that did not prevent a save, such as a connection that does not exist.

| Method and path | Role | Answer |
|---|---|---|
| `GET /api/dashboards?folder=&search=&deleted=` | E | `[dashboard]`, without documents but with `tabs` (`id`, `title`) of the current one. `folder` a folder id, `search` matches the title, `deleted=true` lists the deleted ones |
| `GET /api/dashboards/recent` | E | `[dashboard]` (with `tabs`, as above): the token owner's 8 most recently viewed, latest first (views in the web app only) |
| `GET /api/dashboards/favorites` | E | `[dashboard]`: the token owner's favorites, by title |
| `PUT /api/dashboards/{id}/favorite` · `DELETE /api/dashboards/{id}/favorite` | E | stars the dashboard for the token owner, or takes the star away → `204`, also when nothing changes; `PUT` on a deleted one → `409` |
| `GET /api/dashboards/{id}` | E | details of the current version |
| `POST /api/dashboards` | E | body `{ document, folder_id?, message? }` → `201` details |
| `PUT /api/dashboards/{id}` | E | body `{ base_version, document, message? }` → details of the new version |
| `POST /api/dashboards/validate` | E | body `{ document }` → `{ valid, errors, warnings, document? }`, nothing is saved |
| `PATCH /api/dashboards/{id}` | E | body `{ folder_id }` (null = root) → dashboard; moves it, no new version |
| `DELETE /api/dashboards/{id}` | E | `204`; the dashboard can be restored |
| `POST /api/dashboards/{id}/restore` | E | → dashboard |
| `DELETE /api/dashboards/{id}/purge` | A | `204`; permanent |
| `GET /api/dashboards/{id}/versions?before=&limit=` | E | `[version]`, newest first, 50 by default and at most 200; `before` = a version number, for the next page |
| `GET /api/dashboards/{id}/versions/{n}` | E | details of version `n` |
| `POST /api/dashboards/{id}/versions/{n}/restore` | E | body `{ base_version }` → details of the new version, a copy of `n` |
| `PUT /api/dashboards/{id}/versions/{n}/message` | E | body `{ message }` → version; null or blank removes the message |
| `POST /api/dashboards/{id}/panels` | E | body `{ base_version, tab_id, panel }` → `201` details of the new version, with `panel` added to the tab `tab_id`; see "Adding one panel" below |
| `GET /api/dashboards/{id}/yaml?version=` | E | the document as YAML text (`application/yaml`); without `version` the current one |
| `POST /api/dashboards/{id}/query` | E | runs panels, see [Running a dashboard's panels](#running-a-dashboards-panels) |
| `POST /api/dashboards/{id}/filter-options` | E | the options of a query-driven filter |
| `POST /api/dashboards/{id}/panels/{panelId}/shares` | E | a link to a picture of the panel, see [Sharing a panel](#sharing-a-panel) |

**Saving and conflicts.** `base_version` is the version your document was based on. When someone saved in the
meantime, the save answers `409 conflict` with `details.current_version`; get the dashboard again and repeat. Versions
saved through this API have `source` `api`.

**YAML instead of JSON.** `POST /api/dashboards`, `PUT /api/dashboards/{id}` and `POST /api/dashboards/validate` also
take the YAML text as the whole body with `Content-Type: application/yaml`. Then `folder_id`, `base_version` and
`message` are query parameters, and the version's `source` is `yaml_editor`. A validation of YAML input also returns
`positions`: for each error and warning `path`, its `{ line, column }` in the text.

**Adding one panel.** `panel` is a panel of the [document](dashboard-yaml.md), as JSON. Without `layout` it goes to
the bottom of the tab, the full width and 8 rows high; without `id` one is made from its title. The new version is
validated like any save: a `{{name}}` in its SQL that is neither a built-in nor a filter of the dashboard is a `400`
`unknown_variable`, and an old `base_version` is a `409` with `details.current_version`. The version's `source` is
`explore`.

### Running a dashboard's panels

`POST /api/dashboards/{id}/query` runs the SQL stored in a version of the dashboard; you only supply filter values.

```json
{ "version": 12, "panel_ids": ["revenue"], "time_range": { "last": "7d" },
  "filter_values": { "plan": ["pro"] }, "timezone": "Europe/Rome" }
```

- `filter_values`: filter name → value. A filter left out takes its default; JSON `null` unsets it.
- `refresh: true` skips the result cache. `max_points` (default 300) is how many time buckets the result should have,
  which sets `{{interval_seconds}}`.
- An unknown filter or panel, a text panel, a wrongly typed value, a bad time range or timezone answer `400` for the
  whole request.

The answer is `{ current_version, from, to, interval_seconds, panels }`. Each entry of `panels` has `panel_id` and
either `result` or `error` (a query error, as in [Errors](#errors)), and `inlined`: `{ sql, connection_type }`, the
query with its values written in, to read. A panel with its own time range also has its own `from`, `to` and
`interval_seconds`. `uses_time_range` is true when the query names both `{{from}}` and `{{to}}`, and `variables`
lists the placeholders the query names, in order of first use. `current_version` differs from `version` when the dashboard was saved since.

A **result** is `{ columns: [{ name, type }], rows, truncated, duration_ms, cached }`. `type` is `string`, `int`,
`float`, `bool`, `date`, `datetime` or `other`; `rows` are arrays of cells in column order, `date` as `YYYY-MM-DD`,
`datetime` as a UTC instant, SQL NULL as `null`. `truncated` is true when the row limit cut the result.

`filter-options` takes `{ version, filter, time_range, filter_values, timezone, refresh? }` and answers
`{ current_version, result }` or `{ current_version, error }`; the result has a `value` and optionally a `label`
column.

### Sharing a panel

`POST /api/dashboards/{id}/panels/{panelId}/shares` takes `{ version, image, time_range, filter_values?, timezone }`
and answers `201 { url, expires_at }`: the link Slack unfurls ([Working with dashboards](dashboards.md)). `image` is
the panel's picture, a PNG in base64, which the server keeps and shows as it is; it does not draw the panel itself.
At most 720 KiB once decoded and 4096 px a side. `version` must hold the panel. The link lasts
`IKKEN_SHARE_TTL_DAYS`, cannot be revoked, and is returned only here. Without an `https` `IKKEN_PUBLIC_URL` the
request is `409 conflict`, and `GET /api/info` has `panel_sharing: false`.

### Connections and schemas

| Method and path | Role | Answer |
|---|---|---|
| `GET /api/connections` | E | `[{ id, name, slug, type }]`; administrators also get the settings (never the password) |
| `GET /api/connections/{id}/schemas` | E | `[{ name }]` |
| `GET /api/connections/{id}/schemas/{schema}/tables` | E | `[{ name, kind, comment, approx_rows }]` |
| `GET /api/connections/{id}/schemas/{schema}/tables/{table}` | E | `{ columns: [{ name, native_type, type, nullable, comment, key_hints }], comment }` |

Creating, changing and deleting connections (`POST`, `PUT`, `DELETE`, administrators) is done in the web app
([Connections](connections.md)).

### Running a query

`POST /api/explore/query` (E) runs SQL of your own, like Explore, with the same safety guards: read-only, timeouts
and row limits ([Connections](connections.md)).

```json
{ "connection_id": "postgres-shop", "sql": "SELECT count(*) AS n FROM orders WHERE created_at >= {{from}}",
  "time_range": { "last": "24h" }, "timezone": "UTC" }
```

- `variables`: `[{ name, type, list?, value }]` for your own `{{name}}` placeholders; `type` is `string`, `int`,
  `float`, `bool`, `date`, `datetime` or `column`. The built-ins (`from`, `to`, `interval_seconds`…) come from
  `time_range` and `timezone`.
- `run_id`: a name of your choice; `POST /api/explore/cancel { "run_id": "…" }` stops that query (`204`), which then
  answers `422 cancelled`.
- `max_points` (default 300): how many time buckets the result should have, which sets `{{interval_seconds}}`, as
  for a dashboard's panels.
- The answer is `{ result, from, to, uses_time_range }`: `result` as described above, `from` and `to` the instants the
  time range resolved to (the values of `{{from}}` and `{{to}}`), and `uses_time_range` true when the SQL names both
  `{{from}}` and `{{to}}`. A failed query answers `422` with its error.

`POST /api/explore/variables` (E) with `{ connection_id, sql }` answers `{ variables }`: the placeholder names of the
SQL, in order of first use. Nothing is executed.

### Saved queries

Your own saved queries from Explore; nobody else's, administrators included.

| Method and path | Role | Answer |
|---|---|---|
| `GET /api/saved-queries` | E | `[saved query]` |
| `GET /api/saved-queries/{id}` | E | saved query |
| `POST /api/saved-queries` | E | → `201` saved query; `409` when you already have one of that name |
| `PUT /api/saved-queries/{id}` | E | replaces it → saved query |
| `DELETE /api/saved-queries/{id}` | E | `204` |

A saved query is `{ id, name, connection_id, sql, variables, time_range, shown, table, chart, created_at,
updated_at }`. The body of `POST` and `PUT` is the same without `id` and the instants; `name`, `connection_id` and
`sql` are required, `time_range` defaults to the last 24 hours and `shown` (`table` or `chart`) to `table`.

### Users (administrators)

| Method and path | Answer |
|---|---|
| `GET /api/users` · `GET /api/users/{id}` | user(s), as in `GET /api/me` |
| `POST /api/users` | body `{ email, display_name, password, role }` → `201` user; `password` may be left out when [single sign-on](users-and-roles.md#single-sign-on) is configured, and the user then signs in through the identity provider only |
| `PUT /api/users/{id}` | body `{ display_name, role, disabled }` → user; `409` for the last enabled administrator |
| `POST /api/users/{id}/password` | body `{ password }` → `204` |
| `GET /api/users/{id}/tokens` · `DELETE /api/users/{id}/tokens/{tokenId}` | that user's tokens; revoke one (`204`) |
| `POST /api/users/{id}/logout-everywhere` | ends all their sessions and disconnects their OAuth apps → `204` |

`role` is `admin`, `editor` or `viewer`.

## Examples

Set the address and the token once:

```bash
export IKKEN=http://localhost:8080 TOKEN=ikk_…
```

Back up every dashboard as YAML, one file per dashboard (needs `jq`):

```bash
curl -s -H "Authorization: Bearer $TOKEN" "$IKKEN/api/dashboards" | jq -r '.[].id' | while read -r id; do
  curl -s -H "Authorization: Bearer $TOKEN" "$IKKEN/api/dashboards/$id/yaml" > "$id.yaml"
done
```

Save a dashboard kept in a file, on top of the current version:

```bash
version=$(curl -s -H "Authorization: Bearer $TOKEN" "$IKKEN/api/dashboards/$ID" | jq .dashboard.current_version)
curl -s -X PUT -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/yaml' \
  --data-binary @orders.yaml "$IKKEN/api/dashboards/$ID?base_version=$version&message=From+Git"
```

Check a file without saving it (for a CI job):

```bash
curl -s -X POST -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/yaml' \
  --data-binary @orders.yaml "$IKKEN/api/dashboards/validate" | jq '{valid, errors}'
```

Run one panel over the last 7 days:

```bash
curl -s -X POST -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' "$IKKEN/api/dashboards/$ID/query" \
  -d '{"version": '"$version"', "panel_ids": ["revenue"], "time_range": {"last": "7d"}, "timezone": "UTC"}'
```
