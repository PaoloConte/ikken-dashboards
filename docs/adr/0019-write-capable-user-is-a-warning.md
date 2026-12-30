# 0019 — A write-capable database user is a warning, not a refusal

**Status:** accepted (2026-09-20) — supersedes the "hard-fail" decision recorded in contract `03` §5.1 / `04` §4

## Context
Connections whose database user can write were refused at save time (the error carried the SQL to create a read-only
user). Trying the product with an existing user — the common first step — was therefore blocked.

## Decision
The connection is saved and works. The admin gets a **warning** — in the form after testing / saving and as a badge and
banner in the connections list — explaining that a read-only user is recommended, with the copyable SQL that creates
one. Same mechanism as the ClickHouse "limited guards" warning; cleared when the connection is saved again with a
user that cannot write.

## Consequences
- The per-query guards are unchanged and mandatory: PostgreSQL queries run in a `READ ONLY` transaction that is always
  rolled back; ClickHouse requests carry `readonly`. Ikken itself still never writes.
- With an over-privileged user the guards are the only layer: side effects reachable from a read-only statement
  (PostgreSQL volatile / `SECURITY DEFINER` functions, `dblink` / FDW) are not prevented. The documentation says so.
- The error kind `write_capable_user` disappears from the API.
