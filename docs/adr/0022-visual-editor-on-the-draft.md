# 0022 — Visual editor: edit mode on the dashboard page, on the same draft as the chat

**Status:** accepted (2026-09-20, owner answers of that day). Requirement: "UI to edit all settings" (`REQUIREMENTS.md`, Later).

## Decision
- Editors get an **edit mode** on the dashboard page. Every change — layout, panels, tabs, filters, dashboard
  settings — goes to the unsaved **draft** that the chat already uses (ADR 0021): one "Draft — not saved" bar, Save =
  one version with a message, Discard, "Open in the YAML editor". Chat and manual edits mix in one draft.
- Panels are **dragged and resized** on the 12-column grid. Hand-written on the CSS grid of the viewer, with the
  layout rules (snap, push colliding panels down, bounds) as pure functions in `shared`; not gridstack, which owns
  and rewrites the DOM that Compose owns (spike 0.2a named it as a candidate only). Keyboard alternative: x / y / w /
  h fields.
- A panel's query and view are edited in a full-page **workbench built from the Explore parts** (SQL editor, schema
  browser, the dashboard's filters as variables, run, table / chart result, view settings); "Apply" returns to the
  draft.
- **Every field of the document** (contract 02) has a control. The YAML editor stays for bulk edits.

## Consequences
- No new server concepts: drafts are validated, previewed and saved with the APIs of the YAML editor and the chat.
- Document editing operations live in `shared` (typed model, pure, tested) so the browser applies them without a
  round trip; the server validates the result as it does every save.
- Touch devices: dragging is built on pointer events but only verified with a mouse (touch was never verified in
  this project).
