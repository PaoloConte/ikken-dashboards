# 0017 — Dashboard storage, organization and lifecycle

**Status:** accepted (2026-09-19) — complements 0010

## Decision
- **Canonical form:** each version stores the validated typed document serialized as JSON. YAML (editor, MCP) is a
  generated view; YAML comments/formatting are not preserved. The schema gives dashboards, tabs and panels explicit
  `description` fields as the durable place for notes.
- **Organization:** single-level folders. A dashboard is in exactly one folder or in the root.
- **Deletion:** soft delete, restorable by editors/admins (also via MCP). Permanent purge is a separate admin-only
  action.
- **Concurrency:** every save carries the version number it was based on; a stale save is rejected with a conflict
  error. Nothing is silently overwritten.
