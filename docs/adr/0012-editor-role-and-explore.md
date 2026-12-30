# 0012 — Editor role and Explore data

**Status:** accepted (2026-09-19) — amends 0005 (roles)

## Context
A new MVP feature, *Explore data*, lets a user write a query against a connection and view the result as a table or
chart. Running arbitrary (read-only) SQL against any connection is a security boundary, so it cannot be open to
viewers.

## Decision
- Roles are now `admin`, `editor`, `viewer`.
  - `viewer`: views dashboards only.
  - `editor`: viewer + Explore, YAML editor, dashboard editing through MCP. Cannot manage users or connections.
  - `admin`: editor + manage users and connections.
- Explore (first iteration): pick a connection, write SQL, run, view as table / line / bar / stacked bar, with
  - the same time range picker as dashboards, usable through the time range variables;
  - a schema browser (databases / tables / columns) using the same introspection as the MCP;
  - "add to dashboard": save query + chart settings as a new panel on an existing dashboard (new dashboard version);
  - saved queries: named queries persisted per user.
- Explore uses the same query path as dashboards and MCP ad-hoc queries (read-only, row limit, timeout, bound
  parameters — ADR 0008, 0009).
- Later iteration: a chat that lets the AI build the query.

## Consequences
- `contracts/01-domain-model.md` gains the `editor` role and a saved-query entity.
- Delivered as milestone M7, right after charts; MCP server and YAML editor move to M8 / M9.
