# M14 — Visual editor (Phase 2, third item) — built 2026-09-20

ADR 0022. Contract 07 changes with the code.

## Part 1 — edit mode
- `shared`: layout engine (`move`, `resize` of a panel on the 12-column grid: snap to cells, keep inside the columns,
  push colliding panels down, never overlap; minimum 1×1) and document operations (dashboard settings; tabs: add,
  rename, describe, reorder, delete; panels: add, duplicate, delete, move to another tab; filters: add, edit,
  reorder, delete). Pure functions on the typed model, unit tested.
- Dashboard page, editors only: **Edit** enters edit mode (the draft mode of M13; a draft from the chat is the same
  draft). Toolbar: Add panel, Add tab, Filters, Dashboard settings, Undo / Redo (also Ctrl+Z / Ctrl+Shift+Z outside
  text fields). Panels show a drag handle in the header and a resize handle in the corner; a placeholder shows where
  the panel lands; other panels move out of the way while dragging. Panel menu: Edit, Duplicate, Move to tab, Delete.
  Tabs: rename in place, reorder, delete (with its panels, after a confirm). Below 768 px panels stack: no dragging
  there, the fields remain.
- Dialogs: dashboard settings (title, description, default time range, refresh); filters (every field of contract 02
  §3: name, label, type, input, multi, optional, static options or options query with its connection, default).
- The draft is validated like a save (the API of the YAML editor); problems are listed from the draft bar, each
  naming its panel / filter, and Save is refused while there are errors.

## Part 2 — panel workbench and view settings
- "Edit panel" / "Add panel" open a full-page workbench from the Explore parts: connection, SQL editor with schema
  browser, the dashboard's filters and built-ins as the variables (values from the page), query interval override,
  Run, result as table or chart.
- Panel fields: title, description, id (derived from the title for a new panel, editable), layout x / y / w / h.
- View settings, every field of contract 02 §5: type (line, bar, table, text); x, y, series, labels, stacked, smooth,
  legend show / position, colours per series (palette names or hex), x / y axis labels, y min / max, value formats
  (number, percent, currency with decimals and grouping); table columns (pick, order, label, align, format) and page
  size; text panels: markdown with preview.
- Apply writes the panel into the draft and returns to the dashboard; Cancel asks when there are changes.

## Verification
Unit tests of the layout engine and the operations; browser tests: drag and resize with the mouse (positions in the
saved document), keyboard fields, tabs, filters, settings, undo / redo, panel workbench for each view type, mixing a
chat change and a manual change in one draft, a viewer sees no Edit. Regression: `DashboardPageTest`, `ChatTest`,
`YamlEditorTest`, `ExploreTest`.

## As built (2026-09-20)

No backend change. One draft: the page's draft became a history of up to 50 drafts shared by the chat and the editor.
The panel editor is a full-page view inside the dashboard page, not a route (the draft survives by construction);
its runs go through `POST /api/dashboards/preview/query` with the draft's filters and this one panel as a table, so
that neither other panels nor a half-finished view block a run; filters appear as the real filter bar. Interval
override: Automatic | Fixed | Automatic within limits (`min_seconds` and `max_points` may both be set). Explore's
chart form is the same code and gained series names, colours, axis titles, y range and value format.

Known: no auto-scroll while dragging near the edge; no dragging below 768 px or verified on touch; Cancel of a
workbench run aborts the request only (whether the server statement ends was not verified — TODO in
`PanelWorkbenchState.cancel`); ids derived from titles fold only common accented letters in the browser (TODO in
`idFrom`); the options SQL of a query-driven filter is a plain text area; browser Back in the panel editor leaves
the page (the guard asks). Looked at only in temporary screenshots: dark theme, Italian, 390 px.

Tests (2026-09-20, run by the main session): `shared` jvmTest green (`GridLayoutTest` 7, `DashboardEditsTest` 8,
`ViewEditsTest` 5); browser `VisualEditorTest` 4, `PanelWorkbenchTest` 3, `YamlEditorTest` 8 green. Reported green
by the building agents: `DashboardPageTest` 11, `ChartsTest` 8, `ChatTest` 6, `ExploreTest` 12 (the known flaky
variables test needed a re-run). The full build was not re-run.
