# Authoring dashboards with an LLM through MCP

Ikken contains an [MCP](https://modelcontextprotocol.io) server. An AI assistant that speaks MCP — Claude Code,
Cursor and similar developer tools — connects to it with one of your API tokens and can then look at your database
schemas, try queries, create dashboards, check that every panel really returns data, and fix what does not. You
describe the dashboard you want; the assistant does the rest and hands you a link.

This is the main way dashboards are made in Ikken. The assistant works with **your** permissions and can never write
to your databases ([Safety model](#safety-model)).

## Before you start

1. An administrator has added at least one [connection](connections.md).
2. Your role is editor or administrator ([Users and roles](users-and-roles.md)). Viewers cannot use MCP.
3. Your MCP client can reach the Ikken server over HTTP(S) and lets you configure a **static `Authorization`
   header**. See [Which clients work](#which-clients-work).
4. Without `IKKEN_PUBLIC_URL` the endpoint answers under whatever address reaches it (`http://nas.lan:8080/mcp`, an
   IP address, a Docker host name). Once `IKKEN_PUBLIC_URL` is set ([Configuration](configuration.md)), `/mcp` only
   answers to its host name and to `localhost` / `127.0.0.1` / `[::1]`; other host names get `403 Invalid Host`.

## 1. Create a token

In Ikken: your name at the bottom of the sidebar → **API tokens** → **New token**. Give it a name that says where it
is used ("Claude Code on my laptop") and, if you like, an expiry date. The dialog "Token created" shows the token —
it starts with `ikk_` — **once**; it also shows the connection instructions below with the token already filled in, so
copy from there.

Use one token per client, so that you can revoke one without touching the others.

## 2. Connect the client

The endpoint is `<address of your Ikken>/mcp`, for example `http://localhost:8080/mcp`. The transport is MCP
**Streamable HTTP**; every request carries `Authorization: Bearer <token>`.

### Claude Code

Run the command that the token dialog shows ("Claude Code: run this command"):

```bash
claude mcp add --scope user --transport http ikken http://localhost:8080/mcp --header "Authorization: Bearer ikk_…"
```

`--scope user` makes the server available in every project on your machine; without it Claude Code registers the
server only for the directory you ran the command in (`local`, its default). Do not use `--scope project`: that writes
the token into a `.mcp.json` file meant to be committed.

Then start `claude` and ask, for example, *"Which Ikken connections can you see?"*. `claude mcp list` shows whether
the server is connected; `claude mcp remove ikken` removes it. (The syntax of `claude mcp add` was checked against
Claude Code 2.1.)

### Other clients: generic JSON configuration

Most clients read a JSON file with a list of servers. The token dialog shows this block ("Other clients: JSON
configuration"):

```json
{
  "mcpServers": {
    "ikken": {
      "type": "http",
      "url": "http://localhost:8080/mcp",
      "headers": { "Authorization": "Bearer ikk_…" }
    }
  }
}
```

This is the form of Claude Code's `.mcp.json`. **Field names differ between clients** — some want `"transport"`
instead of `"type"`, or no type at all: check your client's documentation for "remote", "HTTP" or "Streamable HTTP"
MCP servers with custom headers. For Cursor the file is `.cursor/mcp.json` in the project (or `~/.cursor/mcp.json`)
with `url` and `headers`.

What the client must support, whatever its configuration looks like:

- MCP over Streamable HTTP with `POST` requests (the server is stateless: it opens no event stream, has no sessions,
  and answers `405` to `GET` and `DELETE` on `/mcp`);
- a fixed `Authorization` header;
- tools. Ikken offers no MCP resources and no prompts.

### Which clients work

| Client | Status |
|---|---|
| Claude Code, Cursor, and other developer tools that accept a URL plus static headers | Supported by design: they can send the bearer token. |
| claude.ai connectors, Claude Desktop "custom connectors", Claude mobile, ChatGPT connectors | Through OAuth (below), on an Ikken with a public `https` address. |
| Clients that only start local (stdio) MCP servers | Not directly. A local stdio-to-HTTP bridge that can add headers would be needed; none was tested. |

### OAuth, for hosted clients

Hosted clients connect from their vendor's servers, not from your computer: they cannot reach an Ikken on a private
network, and they sign in with OAuth instead of a token. Ikken is its own OAuth server, with nothing to configure:

- OAuth is on when `IKKEN_PUBLIC_URL` is an `https` address, and off otherwise (the endpoints answer `404`).
- Give the client the address `https://<your host>/mcp`. It opens Ikken in your browser: log in, check who is asking
  and where the answer goes, and choose **Allow**. Viewers cannot allow: MCP needs the editor role.
- The app then acts as you, with your current role. It is listed under **API tokens → Connected apps**, where you
  revoke it; administrators see and revoke the apps of a user next to their tokens, and "log out everywhere" revokes
  them too. An app that is not used for 30 days has to ask again.
- Clients identify themselves with a Client ID Metadata Document (an `https` address that Ikken fetches; private
  addresses are refused). Dynamic client registration is not offered.
- A reverse proxy must pass `/.well-known/*`, `/authorize`, `/token` and `/oauth/consent` to Ikken at the root of the
  host, and must not remove the `WWW-Authenticate` response header of `/mcp`.

## 3. A session, step by step

You say what you want in plain words. A well-behaved assistant then goes through the steps below; Ikken's tool
descriptions and its authoring guide tell it to. Knowing the steps helps you to follow along and to nudge it
("render it and fix the errors") when it skips one.

> **You:** Build an Ikken dashboard of our orders: revenue per channel over time, and a table of the 20 biggest
> orders. People should be able to filter by channel.

1. **Read the rules** — `get_authoring_guide`. Returns Ikken's authoring guide (variables, filters, time bucketing,
   grid, limits, error handling) and the JSON Schema of a dashboard document. The format is specific to Ikken, so the
   assistant must not guess it.
2. **Discover** — `list_connections` → `list_schemas` → `list_tables` → `describe_table`. The assistant finds the
   connection "Shop" (type `postgres`), the table `public.orders` and its columns `created_at`, `channel`, `amount`.
3. **Query** — `run_query` with each panel's SQL, written with the variables the panel will use:

   ```sql
   SELECT date_bin(make_interval(secs => {{interval_seconds}}), created_at, timestamptz '2001-01-01') AS t,
          channel, sum(amount) AS revenue
   FROM orders
   WHERE created_at >= {{from}} AND created_at < {{to}} AND channel = ANY({{channel}})
   GROUP BY t, channel ORDER BY t
   ```

   `{{from}}`, `{{to}}` and `{{interval_seconds}}` come from `time_range` (default: the last 7 days); `{{channel}}`
   is passed in `variables`:
   `[{"name": "channel", "type": "string", "list": true, "value": ["web", "shop"]}]`. The answer has the columns with
   their types and the first rows, so the assistant sees whether the query means what it should.
4. **Validate** (optional) — `validate_dashboard` with the whole document: checks structure, ids, grid overlaps,
   filters and the SQL placeholders, without saving and without running queries. Errors name the JSON path to fix,
   e.g. `tabs[0].panels[1].layout`.
5. **Create** — `create_dashboard` with the document (and optionally `folder_id` and a `message` for the history).
   Returns the dashboard id, version 1 and the `url` to open (a complete address when `IKKEN_PUBLIC_URL` is set,
   otherwise the path `/d/<id>`).
6. **Render** — `render_dashboard` with the `dashboard_id`: runs the panels exactly as the web page would and reports,
   per panel, `status`, the error if any, the result columns, the row count, the first 3 rows (`sample_rows`: 0 to 20) and whether the view
   fits the result (e.g. `column_not_numeric` for a `y` column that is text).
7. **Fix** — for every panel with status `error`, the assistant corrects the SQL or the view with `update_panel`
   (passing the `base_version` it got from the last change) and renders again. A panel that is `ok` with
   `row_count` 0 shows "No data": worth a look at the query and the time range.
8. **Hand over** — the assistant gives you the `url`. Later changes ("add a panel with the average order value")
   start with `get_dashboard`, then `add_panel` / `update_panel` / `remove_panel` / `set_filters`, or
   `save_dashboard` for larger rewrites — and `render_dashboard` again.

Every change of a document is a new version with source "MCP" in the dashboard's **Version history**, where you can
see the diff and restore an earlier version ([Working with dashboards](dashboards.md#version-history)). `restore_version`
saves its version with source "Restore"; `move_dashboard`, `delete_dashboard` and `restore_dashboard` create no
version.

Tips for prompts that work: name the connection or the tables if you know them; say which time grain and which
filters you want; ask for the result to be rendered and fixed; ask for a `message` on each change. If the assistant
wrote SQL with values pasted into it instead of `{{variables}}`, tell it to use filters.

## Tools

Discovery and queries:

| Tool | What it does |
|---|---|
| `get_authoring_guide` | The authoring guide and the JSON Schema of the dashboard document. Called first, once per conversation. |
| `get_domain_knowledge` | What the admins wrote for LLMs: the instance's domain knowledge and the notes of each connection that has some. |
| `list_connections` | Connections with slug, id, name and type (`clickhouse`, `postgres`, `render` or `bigquery`), which says how its queries are written. The slug is what a document writes. |
| `list_schemas` | Schemas (PostgreSQL), databases (ClickHouse) or datasets (BigQuery) the database user can see; the one schema `render` of a Render connection. |
| `list_tables` | Tables and views of a schema with kind, comment and approximate row count. |
| `describe_table` | Columns with native type, normalized type, nullability, comment and key hints. |
| `run_query` | Runs one read-only statement with variables and a time range; returns columns and the first rows. |

Folders and dashboards:

| Tool | What it does |
|---|---|
| `list_folders` | Folders (one level). |
| `create_folder` | Creates a folder. |
| `list_dashboards` | Dashboards by folder or title text, each with `created_at`, `updated_at` and `updated_by` (when, and by whom, the current version was saved); optionally those in the trash. |
| `get_dashboard` | The document of the current or of an older version, with `current_version`. |
| `get_dashboard_outline` | Title, filter names, tabs and their panels (id, title, view type, layout), without queries: to find one's way in a large dashboard. |
| `get_panel` | One panel of the current version, with the tab it is in. |
| `validate_dashboard` | Dry run of the save validation; runs no queries. |
| `create_dashboard` | Saves a new dashboard from a whole document; returns id, version and url. |
| `save_dashboard` | Replaces the whole document as a new version. |
| `add_panel` | Appends a panel to a tab; without `layout` it is placed below the others. |
| `add_tab` | Appends a tab with its panels: a large dashboard is created tab by tab. |
| `update_panel` | Replaces one panel. |
| `remove_panel` | Removes one panel. |
| `set_filters` | Replaces the filter list. |
| `move_dashboard` | Moves a dashboard to a folder or to the root. |
| `delete_dashboard` | Moves a dashboard to the trash. |
| `restore_dashboard` | Brings a dashboard back from the trash. |
| `list_versions` | Versions with author, source, message and time. |
| `restore_version` | Makes an older version current again, as a new version. |

Verification and saved queries:

| Tool | What it does |
|---|---|
| `render_dashboard` | Runs the panels of a stored dashboard or of an unsaved document like the viewer does and reports per panel. |
| `list_saved_queries` | The queries the token's user saved in Explore (read-only). |
| `get_saved_query` | One saved query: SQL, connection, variables, and the view that was on screen when it was saved (usable as the `view` of a panel). |

Showing a query in your browser:

| Tool | What it does |
|---|---|
| `list_explore_tabs` | The Explore pages you have open in the web app right now, and how the last query sent to each came out. |
| `show_in_explore` | Puts a query in one of those pages and runs it there, as a table or a chart, so you see the result drawn while the assistant works. |

Every Explore page you open is reachable this way, with nothing to switch on; it is only ever your own pages, those
of the token's user. With more than one open, the assistant asks you which one to use. The query runs with the
limits of Explore, and it is one change of the editor: undo takes it back. Leave an Explore page open for the
assistant to show you something — with none open, it gives you the address to open.

Alerts (editors author; destinations are managed by admins in the web app):

| Tool | What it does |
|---|---|
| `list_alert_policies` | The alert policies, and the destinations a policy can send to (id, name, kind). |
| `get_alert_policy` | One policy: grouping, closing rules, destinations. Its conditions are read with `list_alert_conditions`. |
| `create_alert_policy` | Creates a policy: grouping, closing rules, destinations. |
| `update_alert_policy` | Replaces a policy; a new grouping or disabling it closes its open issues. |
| `list_alert_conditions` | The alert conditions, each with the policy it refers to. |
| `create_alert_condition` | Adds a condition, referring to a policy; saving runs its query once to check its columns. |
| `update_alert_condition` | Replaces a condition, its policy included; its open issues stay and the next evaluation decides, unless it changes policy. |
| `preview_alert_condition` | Runs a definition over a range: each signal's min, max and last value, and where it would have fired. |
| `list_issues` | Alert issues, newest first, by state or condition. |
| `close_issue` | Closes an issue as the token's user; a breach that goes on opens a new one. |

The full descriptions and argument schemas are what the client shows the model (`tools/list`); the assistant does
not need this table. There is no tool to manage connections, users or tokens, none to delete anything permanently,
none to write saved queries, and none to manage alert destinations.

## Limits

| What | Limit |
|---|---|
| Panel query | 10,000 rows, 30 s |
| Filter options query | 1,000 rows, 10 s |
| Ad-hoc query (`run_query`) | 1,000 rows, 30 s |

- These are the built-in limits; an administrator may set others for each connection ([Query limits](connections.md#query-limits)).
- A result with more rows is cut and reported as `truncated`: the query should aggregate or bucket. `run_query`
  returns 100 rows unless `max_rows` asks for more (up to 10,000), never more than the connection's row limit; `render_dashboard` returns the first 3 rows of each
  panel (`sample_rows`, 0 to 20) together with the full row count.
- Statements: panels and filters are one `SELECT` or `WITH` statement; `run_query` also accepts `EXPLAIN` (not
  `EXPLAIN ANALYZE`), `SHOW`, `DESCRIBE` and `DESC`. One statement per call.
- One token runs at most 4 `run_query` / `render_dashboard` calls at the same time, `preview_alert_condition` calls
  included; further ones fail at once with kind `too_many_concurrent_queries` and should be retried.
- Panel results are cached for 10 seconds by default (`IKKEN_CACHE_TTL_SECONDS`, [Configuration](configuration.md)),
  also for `render_dashboard`; `run_query` is never cached. `get_authoring_guide` states the instance's value.
- Each connection runs at most 5 queries at a time against its database, shared with the people using the web app; an
  administrator may set another number for each connection ("Queries at once", [Connections](connections.md)).

The per-token cap is fixed in this version.

## Errors the assistant gets

A failed tool call carries `{ "kind", "message", "details" }`. The assistant is told how to react; for you, the kinds
you may see quoted:

| Kind | Meaning |
|---|---|
| `validation` | The document or an argument is wrong. `details.errors[]` lists `path`, `code` and `message`; nothing was saved. |
| `conflict` | The dashboard changed since the `base_version` used (someone else, or you in the YAML editor, saved): the assistant must read it again and re-apply its change. Also: a folder with this name exists already, or the dashboard is in the trash and must be restored first. |
| `not_found`, `forbidden` | Unknown id; or the token's user may not do this. |
| `database_error` | The database refused the SQL; the message is the database's. |
| `timeout` | The query ran longer than the limit. |
| `cancelled` | The query was cancelled. |
| `unset_variable` | A variable of the SQL has no value. In `render_dashboard` it is a panel's `status`, not a failed call: the panel uses a filter without a default and `filter_values` gave none. |
| `invalid_template` | The SQL cannot be read: a malformed `{{…}}` placeholder, one inside a string literal or quoted identifier, or an unterminated string, quoted identifier or comment. |
| `connection_not_found`, `connection_failed` | No connection has this slug or id (it may have been deleted); or the database cannot be reached / the password cannot be decrypted. |
| `connection_busy` | The database answered, but every query the connection may run at once was taken until this call's own time limit ran out. Nothing was run: wait, then repeat the call. |
| `read_only_violation`, `statement_not_allowed` | The statement tried to write, or is not an allowed kind of statement. |
| `result_shape` | (per panel in `render_dashboard`) the query ran but the view does not fit its result. |
| `too_many_concurrent_queries` | The per-token cap above. |
| `internal` | An error inside the Ikken server; the call may be retried, the server log has the details. |

HTTP-level answers of `/mcp`, before any tool runs: `401` (missing, wrong, expired or revoked token; or its owner is
disabled or no longer an editor), `403 Invalid Host` (see "Before you start"), `403 Invalid Origin` (a web page of
another site made the request), `413` (a request body over 1 MiB), `503 setup_required` (the first-run setup was not
done). Only the `Authorization` header authenticates: the session cookie of the web application is never looked at.

## Safety model

What an assistant connected with your token **can** do:

- read whatever the database users of the connections can read (schemas, tables, query results) — the same as you
  in Explore;
- create and change dashboards, create folders, move dashboards to the trash and restore them, restore versions;
- create and change alert policies and conditions, and close alert issues;
- put a query into one of your open Explore pages and run it there (`show_in_explore`).

What it **cannot** do:

- write to your databases with the statements it sends: the database runs every query in read-only mode, with a
  time and row limit. With a connection whose database user can write (administrators are warned about those),
  this does not cover side effects outside the query's transaction, such as PostgreSQL's `dblink_exec`: connect
  with read-only users ([Security notes](security.md#what-this-does-not-protect-against));
- see or change connection settings and passwords, users, or tokens;
- delete anything permanently: dashboards go to the trash, every change is a version that can be restored;
- act with more rights than you have: the token has your role, and stops working when it is revoked, expires, or
  your account is disabled or becomes a viewer.

Keep in mind:

- **Query results are sent to the assistant**, and so to the company that runs the model. Connect only databases —
  and grant the database user only tables — whose content may go there.
- Table comments, column names and cell values are text the model reads. Data from untrusted sources could contain
  instructions aimed at the model (prompt injection). The damage it can do through Ikken is bounded by the list
  above; what else your assistant can do on your machine is a matter of its own permissions.
- Every changing tool call is written to the audit log (logger `ikken.audit`, event `mcp_mutation`, with user, tool,
  the error kind when it failed, and what it changed: dashboard and version, folder, alert policy, condition or issue).
- A token is a password. Do not commit client configuration files that contain it; revoke it under **API tokens**
  when in doubt.
