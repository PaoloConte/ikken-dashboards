# 0008 — MCP scope for the MVP

**Status:** accepted (2026-09-19)

## Decision
The MCP server exposes:
- dashboard create / read / update / delete and version history;
- connection schema exploration: connection names (never credentials), databases, tables, columns, types;
- ad-hoc **read-only** queries with an enforced row limit and timeout;
- dashboard validation / rendering: per-panel query results and errors, so the LLM can verify its own work.

It does **not** manage connections or users: database credentials must not flow through an LLM conversation. Those
stay in the admin UI.

## Consequences
- Read-only enforcement per datasource is investigated in spike 0.2c and specified in
  `contracts/03-query-semantics.md`.
- The tool surface is specified in `contracts/05-mcp-tools.md`.
