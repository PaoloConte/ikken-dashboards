# 0004 — Pluggable internal store and data sources

**Status:** accepted (2026-09-19)

## Decision
- The internal store (users, connections, dashboards, versions…) sits behind an interface. First implementation:
  SQLite. Planned: Postgres.
- Data sources (the databases dashboards query) sit behind a datasource SPI. First implementations: ClickHouse and
  Postgres.

## Consequences
- `core` depends only on the ports; implementations are separate Gradle modules.
- The SPI is specified in `contracts/04-datasource-spi.md`; the store in `contracts/01-domain-model.md`.
