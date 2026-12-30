# Connections and TLS

A connection is a database that dashboards, Explore and MCP clients may query. Administrators manage connections
under **Admin → Connections**. Editors can use them (they see each connection's name and type, never its settings);
viewers only see the results in dashboards.

Before adding one, [create a read-only database user](database-users.md).

## Adding a connection

"New connection" asks for:

| Field | Notes |
|---|---|
| Name | How the database is called in the UI. Unique. |
| Type | ClickHouse, PostgreSQL, [Render](render.md) (an API key only: no host, database, user or TLS) or [BigQuery](bigquery.md) (a service account key only). Cannot be changed later. |
| Slug | How documents name the connection, e.g. `clickhouse-acme`. Proposed from the type and the name; lowercase letters, digits and hyphens; unique. See below. |
| Host, Port | As reachable **from the Ikken container**. Defaults: PostgreSQL 5432; ClickHouse 8123 (HTTP interface), 8443 with TLS. The port follows the TLS switch as long as you did not change it. |
| Database | PostgreSQL: the database name. ClickHouse: the default database of the session. |
| User, Password | The database user; a [read-only user](database-users.md) is recommended. The password is stored encrypted with the master key and is never shown again, to anybody, through the UI, the API or MCP. |
| Connect with TLS | See below. |
| Knowledge | Optional markdown about this database for the [AI chat](ai.md) and MCP clients: what the tables mean, how they join, pitfalls. |
| Query limits | See below. |
| Queries at once | How many queries run at once on this connection (default 5, at most 100). The others wait in a queue: the options of a filter go first, the rest in order of arrival. A query that has waited as long as its own timeout fails with "The database is busy". Raise it only if the database can take it. |

"Test connection" connects with the values in the form, without saving, and shows the server version. "Create
connection" runs the same test and saves only when it passes. Outcomes:

- **Connection successful**, possibly with a warning about the database user. Each warning explains itself and shows
  the SQL that removes it, with a copy button:
  - "This database user can write" — a read-only user is recommended; the SQL creates one. See
    [Read-only database users](database-users.md).
  - "Query limits are not enforced by the server" — a ClickHouse user whose profile is `readonly = 1`. See
    [`CHANGEABLE_IN_READONLY`](database-users.md#users-whose-profile-is-already-readonly--1-changeable_in_readonly).
- A connection error (host unreachable, wrong password, TLS failure) with the driver's message. Nothing is saved.

A connection with a warning is saved and works. After such a save the form stays open, confirms "Connection saved"
and shows the warning; "Close" returns to the list, where a warning mark follows the connection's name (its tooltip says "This
database user can write" or "Query limits are not enforced by the server") and the same warning with its SQL is shown
above the table. A warning reflects the last save: it goes away
when the connection is saved again with a user that does not cause it. Only administrators see warnings and SQL.

A common mistake with Docker: `localhost` inside the Ikken container is the container itself. Use the database
container's service name when both are on the same Docker network, the host's address, or `host.docker.internal`
where Docker provides it.

## Query limits

How long a query on the connection may run and how many rows it returns, for each kind of query. An empty field
keeps the built-in value, shown in grey:

| Queries | Built-in timeout | Built-in row limit | Highest row limit |
|---|---|---|---|
| Panels (dashboards, the panel editor, MCP `render_dashboard`) | 30 s | 10,000 | 100,000 |
| Filter options | 10 s | 1,000 | 100,000 |
| Explore | 60 s | 10,000 | 100,000 |
| MCP and chat (`run_query`) | 30 s | 1,000 | 10,000 |
| Alerts (conditions run by the scheduler, and when saved; [alerts](alerts.md)) | 30 s | 10,000 | 100,000 |

A timeout is at most 600 s. A result with more rows than the limit is cut and marked "truncated". Every row of a
result is held in the server's memory and, for panels, in the result cache for a few seconds: raise a limit only as
far as the dashboards on the connection need it. The rows of MCP and the chat go into an AI model's context, which is
why their ceiling is lower. The logs page keeps its own limits.

## TLS

"Connect with TLS" encrypts the connection. "Server certificate" chooses how the server's identity is checked:

| Option | Behaviour |
|---|---|
| Verify with the system certificates | The certificate must chain to a CA trusted by the Java runtime of the image, and (PostgreSQL) match the host name. Right for managed databases with public certificates. |
| Verify with a custom CA certificate | Paste the PEM text of the CA that signed the server's certificate. Right for private CAs and self-signed certificates. PostgreSQL also checks the host name. |
| Do not verify (insecure) | Encrypted, but the server's identity is not checked: the password and the data can be intercepted. For testing only. |

Details per database: PostgreSQL uses `sslmode=verify-full` for the two verifying options and `sslmode=require` for
"Do not verify"; without TLS it uses `sslmode=disable`. For ClickHouse, host-name mismatch behaviour was not tested.
Client certificates (mutual TLS) are not supported in this version.

## Editing and deleting

- Editing: leave the password empty to keep the stored one. Type it again when you change the host, the port, the
  user or the TLS settings: a stored password is only ever sent to the server it was entered for. Saving tests the connection again with the same rules.
  Changing the **slug** is possible but breaking: see [How connections appear in dashboards](#how-connections-appear-in-dashboards).
- Deleting asks for confirmation. If current dashboards, saved queries, log sources or alert conditions use the
  connection, they are listed first ("Delete anyway"). Afterwards their panels show "Connection not found" until they
  are edited to use another connection; saved queries need another connection chosen before they run; alert
  conditions fail at every evaluation (their destinations are told once) until they are pointed at another
  connection. Do not give a new connection the slug of
  a deleted one that conditions still name: they would query it. This cannot be undone: a connection
  created again, even with the same name, has a new id.

## How connections appear in dashboards

A dashboard names a connection by its **slug**:

```yaml
query:
  connection: clickhouse-acme
```

The slug is made once, from the type and the name, and does **not** follow the name: renaming a connection breaks
nothing. The list of connections shows each slug; MCP clients read it from `list_connections`.

The **id** (a UUID) is accepted everywhere the slug is, so dashboards written before slugs existed keep working, and
nothing is rewritten on save. Ask your AI assistant to convert a dashboard when you want it to read better.

Changing a slug is like renaming a file: documents that name the old one stop finding the connection and their panels
show "Connection not found" until they are updated. The form says how many dashboards, saved queries, log sources and
alert conditions name it before you save.

Each connection runs at most "Queries at once" queries at the same time against its database (default 5); further
queries wait in its queue, each as long as its own timeout, then fail with "The database is busy". ClickHouse may also
refuse a query because the database user runs too many at once; Ikken then tries again after short, growing pauses,
until the query's timeout.
