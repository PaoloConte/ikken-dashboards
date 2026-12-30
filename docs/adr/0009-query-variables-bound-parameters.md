# 0009 — Query variables are bound parameters only

**Status:** accepted (2026-09-19) — refined by 0013 (typed variables, ClickHouse server-side parameters)

## Context
Dashboard filters and the time range are referenced in queries as `{{name}}`. Alternatives considered: Grafana-style
textual interpolation with escaping, or bound parameters plus an explicit raw opt-in.

## Decision
`{{var}}` always becomes a driver-level bound parameter. List values expand to `IN (?, ?, …)`. There is no textual
interpolation.

## Consequences
- Injection-safe by construction; viewer-supplied filter values never reach SQL text.
- Variables cannot template identifiers (table/column names) or SQL fragments.
- Parsing and per-datasource binding are specified in `contracts/03-query-semantics.md`.
