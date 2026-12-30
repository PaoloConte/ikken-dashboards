# Configuration reference

Ikken is configured with environment variables, read once at start. Everything else — users, connections,
dashboards — lives in the internal database (the data directory, or PostgreSQL) and is managed in the application.

## Settings

| Variable | Default | Meaning |
|---|---|---|
| `IKKEN_MASTER_KEY` | none, **required** | Base64 text of exactly 32 random bytes. Encrypts the secrets Ikken stores (AES-256-GCM): the passwords of the database connections, the mail server password, the AI provider's API key, the Slack tokens of alert destinations and the refresh tokens of the identity provider. The server refuses to start when it is missing (`IKKEN_MASTER_KEY must be set…`), not base64 (`The master key is not valid base64`) or of another length (`The master key must be 32 bytes, base64 encoded`). Must never change: see [The master key](install.md#the-master-key). Create one with `head -c 32 /dev/urandom \| base64`. |
| `IKKEN_PORT` | `8080` | TCP port the server listens on, on all interfaces. In Docker, change the published port instead (`-p 9000:8080`). A value that is not a number from 1 to 65535 stops the start (`IKKEN_PORT: '…' is not a port number (1 to 65535)`). |
| `IKKEN_DATA_DIR` | `./data` (the Docker image sets `/data`) | Directory of the internal database `ikken.db` (SQLite). Created when missing. Only one Ikken process may use it. Not used when `IKKEN_DATABASE_URL` is set. |
| `IKKEN_DATABASE_URL` | not set | Keeps the internal database in PostgreSQL instead of SQLite: `postgresql://host:5432/database`, optionally followed by `?` and parameters of the PostgreSQL JDBC driver (e.g. `?sslmode=verify-full`). The database must exist and may be empty; the tables are created at start. Only one Ikken process may use it. The user and password do not go in the address (`IKKEN_DATABASE_URL: the user and password go in IKKEN_DATABASE_USER and IKKEN_DATABASE_PASSWORD, not in the address`). See [PostgreSQL as the internal database](install.md#postgresql-as-the-internal-database). |
| `IKKEN_DATABASE_USER` | not set | The PostgreSQL user; required with `IKKEN_DATABASE_URL` (`IKKEN_DATABASE_URL needs IKKEN_DATABASE_USER`). It creates the tables, so it needs the right to create them in the database. |
| `IKKEN_DATABASE_PASSWORD` | not set | The password of `IKKEN_DATABASE_USER`. Leave it unset for a server that does not ask for one. Setting it, or the user, without `IKKEN_DATABASE_URL` stops the start. |
| `IKKEN_PUBLIC_URL` | not set | The address people use, e.g. `https://dashboards.example.com`. When set: an `https` address marks the session cookie `Secure`; changing requests from browsers must carry this origin (others get `403 Cross-site request refused`); `/mcp` accepts only this host name, `localhost`, `127.0.0.1` and `[::1]` in the `Host` header (others get `403 Invalid Host`), and the same in an `Origin` header; dashboard links returned by MCP tools start with it; an `https` address also turns on OAuth for hosted MCP clients ([MCP](mcp.md)). When not set: cookies are not `Secure`, any origin is accepted as long as the request carries the `X-Ikken-Request` header, `/mcp` answers under any host name — a web page (an `Origin` header) is accepted only from that same host or a loopback name — and MCP tools return relative links (`/d/<id>`). |
| `IKKEN_TRUSTED_PROXIES` | empty | Comma-separated IP addresses and CIDR ranges (IPv4 and IPv6) of reverse proxies, e.g. `10.0.0.5, 172.16.0.0/12`. `X-Forwarded-For` is believed only when the TCP peer is in this list; the client address is then the right-most entry that is not itself a trusted proxy. Used for login throttling and the audit log. Host names are not accepted; an invalid entry stops the start (`IKKEN_TRUSTED_PROXIES: '…' is not an IP address or a CIDR range`). |
| `IKKEN_VERSION_RETENTION` | `200` | How many versions of each dashboard are kept; older ones are removed when a new version is saved. At least 1; anything else stops the start. |
| `IKKEN_SHARE_TTL_DAYS` | `365` | How many days a panel shared by link stays reachable; when it expires the picture disappears, from Slack messages already sent too. Sharing needs `IKKEN_PUBLIC_URL` to be an `https` address. At least 1; anything else stops the start. |
| `IKKEN_CACHE_TTL_SECONDS` | `10` | How many seconds a panel's result is reused for everyone who asks for the same query, in whole seconds. It is also the step of relative time ranges: "Last 15 minutes" ends at the current time rounded down to a multiple of this value, so that people opening the same dashboard get the same query and share its result. With `60`, a relative range ends at the last full minute and the data of the current minute appears only once that minute is over, also after the refresh button. At least 1; anything else stops the start (`IKKEN_CACHE_TTL_SECONDS: '…' must be at least 1`). |
| `IKKEN_OIDC_ISSUER` | not set | The issuer of the [identity provider](users-and-roles.md#single-sign-on), e.g. `https://accounts.google.com`. Exactly as the provider writes it in its discovery document and its ID tokens (a trailing `/` makes it another issuer). Set together with the client id and secret, and with `IKKEN_PUBLIC_URL`; otherwise the start stops. `IKKEN_OIDC_DISPLAY_NAME`, `IKKEN_OIDC_REQUIRED_CLAIM`, `IKKEN_OIDC_AUTH_PARAMS` or `IKKEN_OIDC_SCOPES` set without these three stop the start too. Must be `https` (plain `http` only for `localhost`, `127.0.0.1` and `[::1]`). |
| `IKKEN_OIDC_CLIENT_ID` | not set | The client id Ikken has at the provider. |
| `IKKEN_OIDC_CLIENT_SECRET` | not set | The client secret Ikken has at the provider. |
| `IKKEN_OIDC_DISPLAY_NAME` | `SSO` | The name on the login button: "Log in with …". |
| `IKKEN_OIDC_REQUIRED_CLAIM` | not set | `name=value`: a claim the ID token must carry with exactly this value; only claims whose value is text are compared. With Google, `hd=example.com` lets in only accounts of that Workspace domain. Another form stops the start. |
| `IKKEN_OIDC_AUTH_PARAMS` | not set | `name=value&name=value`: extra parameters of the login request. With Google, `access_type=offline` is what gives Ikken a refresh token. The parameters Ikken sets itself (`response_type`, `client_id`, `redirect_uri`, `scope`, `state`, `nonce`, `code_challenge`, `code_challenge_method`, `prompt`), or a pair without a name, stop the start. |
| `IKKEN_OIDC_SCOPES` | `openid profile email` | The scopes asked for, separated by spaces. Must contain `openid`. |

There are no other environment settings in this version: session lifetimes and password rules are fixed (their values
are in [Security notes](security.md)), and query limits are set per connection by an administrator
([Query limits](connections.md#query-limits)); those of MCP are in [Authoring dashboards through MCP](mcp.md#limits).

## Where the values come from

1. The process environment (`docker run -e`, `environment:` or `env_file:` in Compose).
2. A file named `.env` in the working directory of the server process, for variables that the environment does not
   define. The environment wins. A `.env` file that cannot be parsed stops the start.

With Docker the natural way is `--env-file .env` / `env_file: .env`, which turns the file into environment variables
of the container; the working directory inside the image is `/app` and normally has no `.env`. Running the jar
directly (`java -jar server-all.jar`), the `.env` next to where you start it is read.

`.env` format: one `NAME=value` per line, no quotes needed for base64 text:

```
IKKEN_MASTER_KEY=3q2+7wAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=
IKKEN_PUBLIC_URL=https://dashboards.example.com
```

(The key above is an example. Never use a key copied from documentation.) Restrict the file: `chmod 600 .env`.

## JVM options of the Docker image

The image starts `java --enable-native-access=ALL-UNNAMED $JAVA_OPTS -jar /app/ikken.jar`.

| Variable | Default in the image | Meaning |
|---|---|---|
| `JAVA_OPTS` | `-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError` | Extra JVM options. The heap may grow to 75 % of the container's memory limit (of the host's memory when there is no limit); on an out-of-memory error the process exits, so that the restart policy brings it back. Setting the variable replaces the whole default. |

`--enable-native-access=ALL-UNNAMED` is always passed: the SQLite driver loads a native library, and JDK 25 prints
warnings without it. To give the container a memory limit in Compose, add `mem_limit: 1g` (any value you choose) to
the service.

## Logs

Everything goes to standard output (`docker compose logs ikken`), one line per event, level `INFO` and above. Audit
events (logins, user, token, connection and dashboard changes) are lines of the logger `ikken.audit` whose message is
one JSON object. There is no log file and no log setting in this version.
