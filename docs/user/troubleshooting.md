# Troubleshooting

Start with the log: `docker compose logs ikken` (or `docker logs ikken`). Errors of the server are there; audit
events are the lines of the logger `ikken.audit`.

## The server does not start

| Log message | Cause and fix |
|---|---|
| `IKKEN_MASTER_KEY must be set (base64 of 32 random bytes)…` | The key is missing. Create `.env` as in [Install](install.md#quick-start-with-docker-compose) and pass it (`env_file:` / `--env-file`). With `restart: unless-stopped` the container restarts in a loop until then (`docker compose ps` shows `Restarting`). |
| `The master key is not valid base64` / `The master key must be 32 bytes, base64 encoded` | The value is damaged or was made differently. It must be the base64 text of exactly 32 bytes: `head -c 32 /dev/urandom \| base64`. If connections already exist you need the **original** key, not a new one. |
| `[SQLITE_CANTOPEN] Unable to open the database file` | `/data` is not writable by uid 1000 — typical for a bind-mounted host directory. `sudo chown 1000:1000 <directory>`, or use a named volume. |
| `Failed to load native library: sqlite-…-libsqlitejdbc.so` | `/tmp` is read-only or mounted `noexec` (hardened containers). Mount `/tmp` as `tmpfs` with `exec`: see [Security notes](security.md#network). |
| `IKKEN_PORT: '…' is not a port number (1 to 65535)` / `IKKEN_TRUSTED_PROXIES: '…' is not an IP address or a CIDR range` / `IKKEN_VERSION_RETENTION: …` / `IKKEN_SHARE_TTL_DAYS: …` / `IKKEN_CACHE_TTL_SECONDS: …` | Fix the setting ([Configuration](configuration.md)). Host names are not accepted in `IKKEN_TRUSTED_PROXIES`. |
| `IKKEN_OIDC_ISSUER, IKKEN_OIDC_CLIENT_ID and IKKEN_OIDC_CLIENT_SECRET must be set together` / `The … settings need IKKEN_OIDC_ISSUER, IKKEN_OIDC_CLIENT_ID and IKKEN_OIDC_CLIENT_SECRET` / `IKKEN_OIDC_ISSUER needs IKKEN_PUBLIC_URL: the provider sends people back to that address` / `IKKEN_OIDC_ISSUER: '…' must be an https address` / `IKKEN_OIDC_SCOPES must contain openid` / `IKKEN_OIDC_REQUIRED_CLAIM: '…' is not of the form name=value` / `IKKEN_OIDC_AUTH_PARAMS: …` | Fix the single sign-on settings ([Configuration](configuration.md), [Single sign-on](users-and-roles.md#single-sign-on)). |
| `IKKEN_DATABASE_URL: '…' is not of the form postgresql://host:5432/database` / `IKKEN_DATABASE_URL: the user and password go in IKKEN_DATABASE_USER and IKKEN_DATABASE_PASSWORD, not in the address` / `IKKEN_DATABASE_URL needs IKKEN_DATABASE_USER` / `IKKEN_DATABASE_USER and IKKEN_DATABASE_PASSWORD need IKKEN_DATABASE_URL` | Fix the settings of the PostgreSQL internal store ([Configuration](configuration.md)). |
| `Address already in use` / Docker: `port is already allocated` | Another process uses the port. Publish another one: `ports: ["9000:8080"]`. |

The container is `unhealthy` although the log looks fine: the health check requests `GET /api/setup` on
`127.0.0.1:$IKKEN_PORT` inside the container; `docker inspect --format '{{json .State.Health}}' <container>` shows its
output.

## Cannot log in

- **Logging in fails and the API answers `403` "Cross-site request refused"** — `IKKEN_PUBLIC_URL` does not match the
  address in the browser: changing requests must come from exactly that origin, and with an `https` public URL the
  session cookie is `Secure`, which browsers do not send over plain `http://host:8080`. Open Ikken through the public
  URL, or fix / remove the setting.
- **"Too many failed attempts. Try again later." (`429`)** — login throttling after 5 failures for this email from this address; wait for the
  time in `Retry-After` (at most 1 hour). A restart of the server clears it. If everybody is throttled together behind
  a reverse proxy, set `IKKEN_TRUSTED_PROXIES`.
- **Single sign-on refuses the login** — "This account has no access to Ikken. Ask an administrator to add you.": no
  user and no pending invitation has the account's email; "The provider has not verified the email of this account.";
  "This invitation is for another account. Log in with the account of the invited email."; "This account does not
  belong to an organization allowed to use Ikken." (`IKKEN_OIDC_REQUIRED_CLAIM`). See
  [Single sign-on](users-and-roles.md#single-sign-on).
- **Forgotten password** — another administrator resets it under Admin → Users. If the only administrator lost
  theirs there is no recovery procedure in this version other than restoring a backup.
- **`503 setup_required` from the API** — the first-run setup was never completed: open the web page and create the
  administrator.

## Connections

| Symptom | Cause and fix |
|---|---|
| Warning "This database user can write", and a warning mark with that tooltip next to the name | The connection works; a read-only user is recommended. Create it with the SQL shown, put it in the connection and save: the warning reflects the last save ([Read-only database users](database-users.md)). |
| Connection refused / timeout to `localhost` | Inside the container `localhost` is the container. Use the database's service name on a shared Docker network, the host's address, or `host.docker.internal`. |
| TLS errors (`PKIX path building failed`, certificate or host name errors) | The server's certificate is not signed by a CA the image trusts, or (PostgreSQL) the host name differs from the certificate. Choose "Verify with a custom CA certificate" and paste the CA's PEM, and connect with the name that is in the certificate. |
| ClickHouse: "Query limits are not enforced by the server", and a warning mark with that tooltip next to the name | The user's profile is `readonly = 1` without constraints. Run the shown `ALTER USER … CHANGEABLE_IN_READONLY` statement, then save the connection again. |
| ClickHouse: port | Ikken uses the **HTTP** interface: 8123, or 8443 with TLS — not the native port 9000. |
| Panels say "The stored password cannot be decrypted with the current master key" (viewers see "The query failed; ask an editor of this dashboard for the details") | The server runs with a different `IKKEN_MASTER_KEY` than the one that encrypted the passwords. Put the original key back, or edit each connection and enter its password again. The AI provider's API key, the email password and the Slack tokens of alert destinations are encrypted with the same key and must be entered again too. |
| Render: "Render refused the API key (401)" (or `403`) | The API key is wrong or was revoked. Create a new one in Render and enter it in the connection ([Render metrics](render.md)). |
| Render: "Filter resource in the WHERE, e.g. WHERE resource = 'srv-…' …" / "A statement over Render's tables is one SELECT: …" / "Filter quantile in the WHERE of http_latency, …" | The statement is not one Ikken can read for its call to Render. Write it as [Writing a query](render.md#writing-a-query) says. |
| Render: "Render allows 30 calls a minute for metrics: the query waited for that limit past its timeout" / "Render refused the call: too many requests (429)" | Too many requests for the account's allowance. Fewer panels or a slower refresh; other tools using the same key share it ([Limits](render.md#limits)). |

## Panels and queries

| Symptom | Cause and fix |
|---|---|
| "Select <filter>" | The panel uses a filter that has no value: pick one, or give the filter a `default`. |
| "No data" although there is data | Check the time range (top right) and list filters: an empty selection matches no rows. On PostgreSQL a list filter must be written `= ANY({{name}})`. Check the time column against `{{from}}` / `{{to}}`: the session is UTC. |
| "Truncated" | More rows than the row limit (built in: 10,000 for panels and Explore, 1,000 for filter options and MCP): aggregate or bucket in SQL (`{{interval_seconds}}`), or raise the limit of the connection ([Query limits](connections.md#query-limits)). |
| "The database is busy" | Every query the connection may run at once (setting "Queries at once", default 5) was taken for longer than this one could wait. The panels of the dashboard are slow, or too many run together: make the slow queries cheaper (time range, aggregation, indexes) or raise "Queries at once" on the connection if the database can take it. |
| Timeout | The query ran longer than its timeout (built in: 30 seconds, 60 in Explore). Make it cheaper: filter on the time range, aggregate, use suitable indexes / sorting keys. An administrator can raise the timeout per connection, up to 600 seconds ([Query limits](connections.md#query-limits)). |
| `unknown_variable` when saving | The SQL uses `{{name}}` but the dashboard has no filter `name`. Add the filter or remove the placeholder. |
| `invalid_template` | A placeholder is inside quotes (`'{{x}}'`) or malformed. Write `{{x}}` without quotes. |
| `statement_not_allowed` | Only one `SELECT` / `WITH` statement per panel; no second statement after `;`. |
| ClickHouse: "Cannot modify '…' setting in readonly mode" | The SQL contains a `SETTINGS` clause; remove it. |
| The chart says it cannot be drawn: missing column / not numeric | `view.x`, `view.y`, `view.series` must name result columns; `y` columns must be numeric — cast decimals or text in SQL (`::float8`, `toFloat64(…)`). |
| Viewer sees "The query failed; ask an editor…" | Viewers do not get database error texts. Open the dashboard as an editor to see the message. |
| "Connection not found" | The panel's connection was deleted, or its slug changed. Edit the YAML and set `query.connection` to the slug of an existing connection (an id works too). |
| No "Share link" in a panel's menu / `409` "Sharing needs IKKEN_PUBLIC_URL to be an https address" | Sharing panels by link needs `IKKEN_PUBLIC_URL` to be an `https` address. |
| Data looks up to 10 seconds old | The result cache, 10 seconds unless `IKKEN_CACHE_TTL_SECONDS` says otherwise. The refresh button bypasses it, but a relative time range still ends at the last multiple of that time ([Configuration](configuration.md)). |

## The YAML editor

- "A newer version exists" — someone saved meanwhile (often an assistant through MCP). Reload, or save over it.
- Comments disappeared — they are not kept; use `description` fields.
- `unknown_field` — the field does not exist at that place; the message lists the allowed names. Check indentation.
- `overlap` — two panels of a tab share grid cells; adjust `layout` (`y` of the next row = previous `y` + `h`).

## MCP

| Symptom | Cause and fix |
|---|---|
| `403` "Invalid Host: …" | `IKKEN_PUBLIC_URL` is set and the client reaches Ikken under another host name. Use the public address (or `localhost` on the same machine), or correct `IKKEN_PUBLIC_URL`; behind a proxy make sure the original `Host` header is passed on (nginx: `proxy_set_header Host $host;`). Without `IKKEN_PUBLIC_URL` every host name is accepted. |
| `403` "Invalid Origin: …" | A browser-based client (a web page) runs on another site than Ikken. Only pages of Ikken's own host, of the `IKKEN_PUBLIC_URL` host and of `localhost` may call `/mcp`. |
| `413` | The request is over 1 MB: send a smaller document. |
| `401` "A valid API token is required" | No or wrong `Authorization: Bearer …` header; the token was revoked or expired; its owner was disabled or is now a viewer; or its owner signs in only through single sign-on and the provider no longer accepts them. Create a new token. |
| `405` on `GET /mcp` | Normal: the server is stateless and only answers `POST`. A client that insists on an event stream cannot be used. |
| `503 setup_required` | Complete the first-run setup. |
| The client wants to open a browser / "OAuth" / "dynamic client registration" fails | The client signs in with OAuth (claude.ai, ChatGPT connectors…). OAuth is on only when `IKKEN_PUBLIC_URL` is an `https` address, and clients must identify themselves with a Client ID Metadata Document: dynamic client registration is not offered ([OAuth, for hosted clients](mcp.md#oauth-for-hosted-clients)). Otherwise use a client that can send a static header. |
| `too_many_concurrent_queries` | More than 4 query tools running at once for one token; the assistant should retry. |
| The assistant writes documents that fail validation again and again | Ask it to call `get_authoring_guide` first and to follow the `path` of each validation error. |
| The links the assistant returns are relative (`/d/…`) | `IKKEN_PUBLIC_URL` is not set. |

To test the endpoint without an assistant:

```bash
curl -s -X POST http://localhost:8080/mcp \
  -H "Authorization: Bearer ikk_…" \
  -H 'Content-Type: application/json' -H 'Accept: application/json, text/event-stream' \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/list"}'
```

A JSON answer listing the tools means server, token and host name are fine.

## Still stuck

Collect the version (your name → About), the relevant log lines and, for dashboards, the YAML; then open an issue in
the project's repository.
