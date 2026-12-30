# M18 — PostgreSQL internal store — built 2026-09-22

ADR 0026. Contract 00 (§4, §5, §7) and the user docs (`configuration.md`, `install.md`, `backup-and-upgrade.md`)
change with the code.

Owner's ask: *"can we move on supporting postgres as back database"*. Owner's answers: one URL setting plus user and
password; a one-shot copy command for existing installations; one Ikken process per database.

## Built
- `SqlStore.openPostgres(jdbcUrl, user, password)`: HikariCP (two connections), Flyway location
  `db/migration/postgres`, store work on one thread. `SqlStore` is `AutoCloseable` (closes the pool).
- `db/migration/postgres/V16__schema.sql`: the whole current schema, drafted with Exposed's `createStatements` against
  PostgreSQL 17 and reviewed; booleans are `BOOLEAN` (SQLite's `is_default` is `INTEGER`).
- `Config.database` / `DatabaseSettings.fromEnv`: `IKKEN_DATABASE_URL`, `_USER`, `_PASSWORD`; `toString` leaves out
  the password and the driver parameters. The start logs which store it opened.
- `importSqlite(file, target)` in `store-sql` and the `import-sqlite [file]` command in `Main`: refuses a missing
  file (without creating it) and a target with any row; migrates the file first; copies table by table in reference
  order, 500 rows a batch, in one target transaction; prints the rows per table. Exit codes: 0 copied, 1 refused,
  2 usage.
- Docker: the entrypoint passes its arguments on (`docker compose run --rm ikken import-sqlite`).
- Fat jar: `META-INF/services` files are merged (see ADR 0026 for what first-one-wins had broken).

## Verified
- `store-sql`: every store test class runs on SQLite and PostgreSQL 17 (73 tests), including the Flyway ↔ Exposed
  sync test and the concurrent-save conflict test on PostgreSQL. `SqliteImportTest`: every column of every table
  arrives equal, across more than one batch; a non-empty target is refused and left alone; a missing file is not
  created; a copy that fails halfway (a dangling foreign key, which SQLite let in with its checks off) leaves no row.
- `server`: `PostgresStoreTest` — settings parsing and refusals; a server on PostgreSQL does its setup and the row is
  in PostgreSQL, with no SQLite file made.
- The real image (fat jar, `--build-arg JAR=prebuilt`): SQLite install with setup and a folder → `import-sqlite` into
  a `postgres:17` container (rows per table printed, exit 0) → run again refused (exit 1) → server on PostgreSQL:
  the session cookie from the SQLite run still works, the folder is there, a new folder is written, `healthy`.

## Not verified
- `pg_dump` / `pg_restore` of the store (documented as not tried).
- PostgreSQL versions other than 17; a managed service (TLS parameters pass through to the driver untested).
- Running the image against the owner's LAN data.
