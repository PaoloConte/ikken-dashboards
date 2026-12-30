# 0006 — Per-dashboard permissions: model now, enforce later

**Status:** accepted (2026-09-19)

## Decision
The MVP enforces only the `admin` / `viewer` roles (viewers see all dashboards). The schema and the authorization
layer are designed so per-dashboard grants can be added later without migration pain.

## Consequences
- All access checks go through one authorization component in `core`, used by both the HTTP API and the MCP server.
- Enforcement of per-dashboard grants is Phase 2.
