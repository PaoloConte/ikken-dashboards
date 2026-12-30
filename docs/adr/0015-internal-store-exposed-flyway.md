# 0015 — Internal store: Exposed DSL + Flyway, one SQL store module, Testcontainers

**Status:** accepted (2026-09-19) — refines 0004

## Decision
- The internal store is implemented once, in a single `store-sql` module, with JetBrains Exposed (DSL only, no DAO)
  over JDBC. SQLite first; Postgres later is a second dialect of the same module, not a second implementation.
- Schema migrations: Flyway, hand-reviewed SQL scripts in vendor-specific locations, applied at startup.
  (Owner delegated this choice.) Exposed's `MigrationUtils` is a drafting aid only; `SchemaUtils.create` is not used
  in production.
- A test runs Flyway and then asserts that Exposed's `statementsRequiredForDatabaseMigration` is empty, to keep table
  definitions and migrations in sync.
- Integration tests against real ClickHouse / Postgres use Testcontainers (Docker required on dev machines and CI).

## Verified facts (2026-09-19)
Exposed 1.5.0 (packages `org.jetbrains.exposed.v1.*`, `suspendTransaction`), Flyway 13.7.0 (Apache-2.0; SQLite support
inside `flyway-core`, Postgres needs `flyway-database-postgresql`), `org.xerial:sqlite-jdbc` 3.53.4.0,
pgjdbc 42.7.13. Flyway on SQLite: no concurrent migration — only one process may migrate.

## Unverified, to check in M1
Exposed (built with Kotlin 2.3.20) under Kotlin 2.4.x; how Exposed stores UUID / timestamp on SQLite; SQLite pragmas
(WAL, `foreign_keys=ON`, `busy_timeout`) and single-writer setup; false positives of the sync test on SQLite.
