# 0013 — Typed variables; ClickHouse binds through server-side typed parameters

**Status:** accepted (2026-09-19) — refines 0009

## Context
Spike 0.2c found that the ClickHouse JDBC driver renders `?` placeholders client-side into SQL text. Server-side
binding in ClickHouse exists only as typed `{name:Type}` parameters, available through the Java client-v2. PostgreSQL
(pgjdbc) binds `?` at protocol level.

## Decision
- ClickHouse is accessed with the official Java client-v2; `{{var}}` is translated to `{name:Type}` so values never
  enter SQL text. ADR 0009 stays literally true on both databases.
- Every filter / variable (including the time range) has a declared type in the dashboard schema. The type set and the
  mapping to each datasource's types are specified in `contracts/02` and `contracts/03`.
- The common `{{var}}` syntax is rendered per datasource (`{name:Type}` on ClickHouse, positional `?` on PostgreSQL) by
  the datasource implementation.

## Consequences
- Unverified in the spike and to be prototyped in M2: `List` → `Array(T)` parameter serialization and datetime binding
  in client-v2.
- Variable types also drive the filter UI.
