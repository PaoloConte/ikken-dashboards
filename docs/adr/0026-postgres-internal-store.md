# 0026 — PostgreSQL as the internal store

**Status:** accepted (2026-09-22) — refines 0004 and 0015

## Decision (owner, 2026-09-22)
- **Configuration:** `IKKEN_DATABASE_URL=postgresql://host:5432/database[?driver parameters]` with
  `IKKEN_DATABASE_USER` and `IKKEN_DATABASE_PASSWORD`. Unset = SQLite in `IKKEN_DATA_DIR`, as before. The user and
  password are refused inside the address, so no error message repeats a password; either one set without the address
  stops the start rather than being ignored.
- **Existing installations:** a one-shot command, `import-sqlite [file]` (default `<IKKEN_DATA_DIR>/ikken.db`), copies
  every table of a SQLite store into an **empty** PostgreSQL store in one transaction. Secrets stay encrypted with the
  master key, so the same key must be used.
- **One Ikken process per database**, as with SQLite. The in-memory state (result cache, per-token MCP cap, running
  queries and chats, login throttling) stays per process.

## Consequences
- Same `store-sql` module and the same Exposed tables (ADR 0015); a second Flyway location, `db/migration/postgres`.
  Its first script is **`V16__schema.sql`**, the schema SQLite had reached at V16, so later changes carry one version
  number on both vendors (V17 in each).
- Store work on PostgreSQL is serialized on one thread, like SQLite's: what a transaction reads, no other transaction
  of the process changes before it writes, so the store's read-then-write code behaves identically on both. The pool
  holds two connections because Flyway takes two while it migrates. Exposed runs PostgreSQL at `READ COMMITTED`; the
  conditional update that detects dashboard save conflicts was tested concurrently on it (two stores, two threads).
- Every store test class runs on both vendors (Testcontainers `postgres:17`), including the Flyway ↔ Exposed sync
  test.
- Names sort by the database's collation on PostgreSQL and by bytes on SQLite; not normalized (documented).
- The fat jar merges `META-INF/services` files. Before, first-one-wins had hidden pgjdbc from the JDBC drivers (the
  PostgreSQL *datasource* never noticed: it builds its data source directly), and adding
  `flyway-database-postgresql` hid flyway-core's own plugins, which broke Flyway on SQLite at start. Every other
  library's service files are now merged too.
