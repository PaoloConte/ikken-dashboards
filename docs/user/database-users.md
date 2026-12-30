# Read-only database users

Ikken only reads from your databases. **Connect with a database user that cannot write: this is recommended, not
required.** When a connection is tested or saved, Ikken checks whether its user can write. If it can, the connection
is still saved and works, with a warning: the form says "This database user can write", the connections page shows
a warning mark next to its name with the same text as tooltip, and both show the SQL to create a suitable user,
which is the SQL of this page. The state shown is the one found at the last save: after switching to a read-only user, **save the connection again** and the
warning goes away. The log gets the audit event `connection_saved_with_write_capable_user` at each such save.

What protects your data with a user that can write: Ikken itself never writes, and the database runs every query in
read-only mode (PostgreSQL: a `READ ONLY` transaction that is always rolled back; ClickHouse: `readonly` sent with
every request). Verified against real servers: `INSERT`, `UPDATE`, `DELETE`, DDL and `TRUNCATE` are refused for a
PostgreSQL superuser and for a ClickHouse user with write grants alike, and so is a PostgreSQL function that writes,
also when it is `SECURITY DEFINER`.

Why a read-only user is still recommended: dashboards are written by LLMs and by people typing SQL, and read-only
mode is not everything. It does not stop what a privileged user can do **outside** the query's own transaction — on
PostgreSQL a superuser can call `dblink_exec`, which opens a second connection and writes there (verified: the row
stays after Ikken's rollback), and other functions with side effects are limited only by the user's privileges. The database's own permissions are the real boundary: a user that cannot write cannot
be talked into writing. See [Security notes](security.md#what-this-does-not-protect-against).

A **log source** ([Logs](logs.md)) deserves a user of its own: its SQL condition box is open to every role, so
whatever that user can read, every person who can log in can read through it.

Create the user with your database's administrator account, not through Ikken.

## PostgreSQL

Tested with PostgreSQL 14, 16, 17 and 18.

```sql
CREATE ROLE ikken_readonly LOGIN PASSWORD 'change-me';
GRANT CONNECT ON DATABASE "analytics" TO ikken_readonly;
-- Repeat for every schema the dashboards may read:
GRANT USAGE ON SCHEMA public TO ikken_readonly;
GRANT SELECT ON ALL TABLES IN SCHEMA public TO ikken_readonly;
-- Covers tables created later by the role that runs this statement:
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT ON TABLES TO ikken_readonly;
```

Replace `analytics` with your database and choose a real password.

- `ALTER DEFAULT PRIVILEGES` only affects tables created later **by the role that runs it**. If another role creates
  tables, run it as that role too (or `ALTER DEFAULT PRIVILEGES FOR ROLE <creator> …`), or repeat the `GRANT SELECT`
  after creating tables.
- Grant only what dashboards should see: the schema browser of Explore and the MCP tools list what this role can
  read, nothing else. Grant `SELECT` on single tables or views instead of `ALL TABLES` to narrow it.
- The built-in role `pg_read_all_data` also passes the check.

What counts as "can write" (any one is enough): the role is a superuser; or it has `INSERT`, `UPDATE`, `DELETE` or
`TRUNCATE` on any table, view or foreign table outside the system schemas — directly, on single columns, through
membership of another role (including `pg_write_all_data`), or as the owner of a table. The right to create temporary
tables or objects in a schema does not count.

At run time every query runs inside a `READ ONLY` transaction that is always rolled back, with a `statement_timeout`.

## ClickHouse

Tested with ClickHouse 26.8. Ikken connects to the HTTP interface (default port 8123, 8443 with TLS).

```sql
CREATE USER ikken_readonly IDENTIFIED BY '<password>';
GRANT SELECT ON `analytics`.* TO ikken_readonly;
```

Replace `analytics` with your database. Creating users with SQL needs access management enabled for your
administrator account (`access_management = 1`); users defined in `users.xml` work as well, under the same rules.

This is the recommended user: **SELECT grants only, and no `readonly` setting in its profile**. Ikken itself sends
`readonly = 1` with every query, together with its limits.

What counts as "can write": the user's effective `readonly` setting is `0` **and** its grants (including those
inherited through roles) contain `ALL`, `INSERT`, `TRUNCATE`, `OPTIMIZE`, `UNDROP TABLE`, or anything starting with
`ALTER`, `CREATE` (except `CREATE TEMPORARY TABLE`) or `DROP`. The stock `default` user is write-capable and gets the warning.

### Users whose profile is already `readonly = 1`: `CHANGEABLE_IN_READONLY`

If your ClickHouse user has `readonly = 1` in its profile, ClickHouse forbids it to change **any** setting — and
Ikken's guards are settings sent with each query: the time limit, the row limit, the UTC session time zone and
"cancel the query when the client disconnects". With such a user the connection is accepted, but in a degraded mode:

- the connection test reports it, and the connections page shows a warning mark next to the name (tooltip: "Query
  limits are not enforced by the server") and the same warning with the SQL to fix it;
- Ikken still stops waiting after the time limit and still cuts results at the row limit on its side, but the
  abandoned query keeps running on the ClickHouse server, and the session time zone is the server's instead of UTC
  (so date-times without zone may be compared differently).

The fix is to allow exactly these six settings to be changed in read-only mode (ClickHouse constraint type
`CHANGEABLE_IN_READONLY`):

```sql
ALTER USER `your_user` MODIFY SETTINGS
    max_execution_time CHANGEABLE_IN_READONLY,
    timeout_overflow_mode CHANGEABLE_IN_READONLY,
    max_result_rows CHANGEABLE_IN_READONLY,
    result_overflow_mode CHANGEABLE_IN_READONLY,
    session_timezone CHANGEABLE_IN_READONLY,
    cancel_http_readonly_queries_on_client_close CHANGEABLE_IN_READONLY;
```

Ikken shows this statement with your user's name filled in, listing only the settings the user cannot change yet. The
warning appears as soon as one of the six cannot be changed, whatever the cause. After running it, open the connection and **save it
again**: the state shown in the list is the one found at the last save, so the warning stays until then.

Other profiles:

- `readonly = 2` profiles accept the limits and are not degraded. With such a user a query author can add a
  `SETTINGS` clause to a query (for example a longer `max_execution_time`); Ikken's own time limit still ends the wait
  and closes the connection, which makes the server stop the query.
- With the recommended user (and with `readonly = 1` sent by Ikken) **any `SETTINGS` clause inside a query is
  refused** by ClickHouse. Remove the clause from the SQL.
- A settings constraint with a `max` below Ikken's limit is respected: Ikken sends your maximum instead.
