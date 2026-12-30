# Security notes

What Ikken does to keep your databases and itself safe, and — just as important — what it does not do.

## Read-only: the model

Dashboards are written by LLMs and by people typing SQL, so Ikken assumes that **any SQL may arrive** and layers its
protection. From the strongest to the weakest layer:

1. **The database user cannot write.** This is the real boundary, and it is enforced by your database, not by Ikken.
   It is a recommendation, not a requirement: Ikken saves a connection whose user can write, warns the administrators
   on the form and on the connections page until it is saved again with a read-only user, shows the SQL to create
   one ([Read-only database users](database-users.md)) and records the audit event
   `connection_saved_with_write_capable_user`. With such a user this layer is missing and the ones below are all
   there is. The check looks at write and DDL privileges on data; it is not an audit of everything a user could do
   (see "What this does not protect against").
2. **Every query runs in read-only mode on the server.** PostgreSQL: inside a `BEGIN READ ONLY` transaction that is
   always rolled back; the query cannot switch it back to read-write. ClickHouse: `readonly = 1` (or `2` when the
   profile says so) is sent with every request. Verified against real servers: `INSERT`, DDL, `TRUNCATE`,
   `nextval` / `setval`, temporary tables (PostgreSQL 17) and, on ClickHouse, changing `readonly` or using the `url`,
   `remote` and `s3` table functions are refused.
3. **Limits on every query**, enforced by the database and again by Ikken (on Render connections by Ikken alone).
   Built in: panels 10,000 rows and 30 seconds, filter option queries 1,000 rows and 10 seconds, MCP ad-hoc queries
   1,000 rows and 30 seconds, Explore queries 10,000 rows and 60 seconds, alert conditions 10,000 rows and 30
   seconds; an administrator can change them per connection, up to 600 seconds and 100,000 rows (10,000 for MCP)
   ([Query limits](connections.md#query-limits)); at most 5 concurrent queries per connection by default (the admin sets it per connection), the rest wait in a queue; at most 4 concurrent query tools per API token
   through MCP. A cancelled or timed-out query is cancelled on the server too. (Exception: ClickHouse users with a
   plain `readonly = 1` profile —
   see [`CHANGEABLE_IN_READONLY`](database-users.md#users-whose-profile-is-already-readonly--1-changeable_in_readonly).)
4. **A statement gate**: exactly one statement, which must start with `SELECT` or `WITH` (Explore and `run_query`
   also `EXPLAIN` without `ANALYZE`, `SHOW`, `DESCRIBE`, `DESC`). This is a convenience layer that gives clear errors
   early; it is not a SQL parser and not the security boundary.
5. **Variables are bound as typed parameters**, never concatenated into SQL, so filter values chosen by viewers
   cannot inject SQL.

### What this does not protect against

- **Reading.** An editor — and an assistant with an editor's token — can read everything the connection's database
  user can read, through Explore and MCP, and can put it on a dashboard that every user sees. Decide what is readable
  with the grants of the database user. Ikken has no row-level or per-dashboard permissions in this version.
- **Expensive queries within the limits.** A 30-second query can still be heavy, and several can run at once. If the
  database is sensitive to load, point Ikken at a replica or restrict the user with the database's own resource
  controls.
- **Side effects of functions the database user may call.** A PostgreSQL read-only transaction refuses writes made
  inside it — also by a volatile or `SECURITY DEFINER` function (verified) — but not what a function does outside
  it: `dblink_exec` opens a second connection and writes there (verified with a superuser: the row stays after the
  rollback), and `dblink`, foreign data wrappers and functions with other side effects are limited only by the
  privileges of the user. This is the main reason to connect with a read-only, unprivileged user rather than a
  superuser or an owner; do not grant such functions to the Ikken user. On ClickHouse, `readonly` also refuses the
  `url`, `remote` and `s3` table functions, even for an administrator (verified), and `file()` is confined by the
  server to its `user_files` directory.
- **A database user that can write in ways the check does not look at**, e.g. rights on other databases of the same
  server reachable with cross-database syntax (ClickHouse grants are checked across all databases; PostgreSQL
  privileges only in the connected database), or the right to create objects in a schema. Create the user as
  documented and grant nothing else.
- **Data leaving through the LLM.** Results of MCP queries go to the assistant and its provider
  ([MCP safety model](mcp.md#safety-model)).

## Secrets

- Connection passwords, Render API keys and BigQuery service account keys, the AI provider's API key, the email (SMTP) password, Slack tokens of
  alert destinations and the identity provider's refresh tokens are encrypted with AES-256-GCM under
  `IKKEN_MASTER_KEY`; the passwords and keys are never returned by the UI, the API or MCP. Keep the key out of the data
  volume and its backups, and restrict `.env` (`chmod 600`). Anyone with both the data and the key can decrypt them;
  with another key none of them can be read. There is no key rotation in this version.
- User passwords are stored as argon2id hashes; session ids and API tokens as SHA-256 hashes. A token is shown once.
- Database error messages are shown to editors and administrators only; viewers get a generic text.
- Dashboard documents, SQL and saved queries are stored in clear text in the internal store (`ikken.db`, or the
  PostgreSQL database of `IKKEN_DATABASE_URL`): do not put secrets in SQL.

## The web application

- Sessions: cookie `ikken_session`, `HttpOnly`, `SameSite=Lax`, and `Secure` when `IKKEN_PUBLIC_URL` is `https`. Idle
  timeout 14 days, absolute lifetime 90 days. Changing or resetting a password ends the user's sessions.
- Cross-site request forgery: changing requests without an API token need the header `X-Ikken-Request: 1`, and — when
  `IKKEN_PUBLIC_URL` is set — an `Origin`, when the request carries one, equal to it.
- Login throttling per email and client address ([details](users-and-roles.md#passwords-and-sessions)); no account
  lockout and no two-factor authentication of Ikken's own in this version.
- Single sign-on, when configured ([details](users-and-roles.md#single-sign-on)): OpenID Connect with the authorization
  code flow and PKCE. Only people an administrator registered or invited can log in: a pending invitation lets the
  account with that verified email in, with or without the link. The provider's refresh token is stored encrypted with
  the master key.
- Panels shared by link ([details](dashboards.md)): `/s/<token>` and its picture are served to anyone who has the
  link, without a login, until it expires (`IKKEN_SHARE_TTL_DAYS`, 365 by default); a link cannot be withdrawn
  earlier. The picture may be kept by caches in between for an hour. The token is stored as a SHA-256 hash. Sharing
  works only when `IKKEN_PUBLIC_URL` is an `https` address.
- Markdown in text panels: links are allowed (opened in a new tab without referrer), images and raw HTML are not
  rendered.
- The first-run setup page is open to whoever reaches the server first: complete it before exposing the server.

## Network

- Ikken speaks plain HTTP. For anything but a trusted network, put it behind a reverse proxy that terminates TLS, set
  `IKKEN_PUBLIC_URL` to the `https` address and `IKKEN_TRUSTED_PROXIES` to the proxy
  ([Install](install.md#behind-a-reverse-proxy)); do not expose port 8080 directly as well.
- Never list in `IKKEN_TRUSTED_PROXIES` an address range that clients can connect from directly: they could then
  forge their address with `X-Forwarded-For` and evade login throttling.
- `/mcp` authenticates by API token, or by an OAuth access token when `IKKEN_PUBLIC_URL` is `https`
  ([MCP](mcp.md#oauth-for-hosted-clients)), never by the session cookie, so a web page cannot make a browser act there
  with someone's login. With `IKKEN_PUBLIC_URL` set, it checks the `Host` header (and `Origin`, when a browser sends
  one) against that host and the loopback names, as a protection against DNS rebinding. Without it any `Host` is
  accepted — a local-network install is reached under names the server cannot know — and an `Origin` must be the
  same host as `Host`, or a loopback name; anything else gets `403 Invalid Origin`.
- `GET /api/info` tells the version only to a logged-in user or an API token; anyone else gets the product name.
- Request bodies over 1 MB are refused (`413`). Names and change notes may have 200 characters, the SQL of Explore
  and of a saved query 100,000; a dashboard document is bounded by the request body.
- `X-Forwarded-For` entries may carry a port (`203.0.113.7:51234`, `[2001:db8::1]:443`); it is ignored. Entries that
  are not IP addresses are never resolved as names.
- Use TLS with certificate verification for the connections to your databases when they are not on a private network
  ([Connections and TLS](connections.md#tls)).
- The container runs as a non-root user (uid 1000) and needs no Linux capabilities. It writes to `/data` and to
  `/tmp`, where the SQLite driver unpacks its native library at start. A hardened start that was verified:
  `docker run --read-only --tmpfs /tmp:exec --cap-drop ALL --security-opt no-new-privileges …` (in Compose:
  `read_only: true`, `tmpfs: ["/tmp:exec"]`, `cap_drop: [ALL]`, `security_opt: ["no-new-privileges:true"]`). Without
  `exec` on `/tmp` the server fails at start with `Failed to load native library`.

## Audit log

Security-relevant events are written to the log as JSON lines of the logger `ikken.audit`, logins with the client
address. The events, by area:

- Setup and sign-in: `setup_completed`, `login_success`, `login_failure`, `login_throttled`, `logout`,
  `logout_everywhere`, `oidc_identity_linked`, `oidc_identity_rejected`, `oidc_provider_unavailable`.
- Users and invitations: `user_created`, `user_updated`, `user_invited`, `invitation_renewed`, `invitation_accepted`,
  `invitation_deleted`, `password_changed`, `password_reset`.
- API tokens and connected apps: `token_created`, `token_revoked`, `oauth_grant_created`, `oauth_grant_revoked`,
  `oauth_refresh_token_reused`.
- Connections and log sources: `connection_created`, `connection_updated`, `connection_deleted`,
  `connection_saved_with_write_capable_user`, `source_created`, `source_updated`, `source_deleted`.
- Dashboards and saved queries: `dashboard_deleted`, `dashboard_restored`, `dashboard_purged`, `panel_shared`,
  `saved_query_created`, `saved_query_updated`, `saved_query_deleted`.
- Queries and the chat: `adhoc_query` (Explore and `run_query`), `log_search`, `alert_preview`, `chat_message`.
- Alerts: `alert_policy_created`, `alert_policy_updated`, `alert_policy_deleted`, `alert_condition_created`,
  `alert_condition_updated`, `alert_condition_deleted`, `alert_destination_created`, `alert_destination_updated`,
  `alert_destination_deleted`, `alert_issue_closed`.
- Settings: `ai_settings_updated`, `mail_settings_updated`.
- MCP: `mcp_mutation`, for every changing tool call.

They go to standard output with the rest of the log; collect and retain them with your container platform's logging.
