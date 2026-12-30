# Product requirements (original brief, 2026-09-19)

Source for the contracts. Decisions derived from it are in `adr/`; details are specified in `contracts/`.

## Proposition
AI-first dashboards platform. The first intended admin is an LLM via the integrated MCP server, so little editing UI;
users only view dashboards with a minimal UI. UI reference: https://www.basedash.com/ (with adjustments).

## MVP
- Minimal admin section: manage users and connections.
- Main app: view dashboards. Creation and editing via MCP, plus a YAML editor for quick edits by users.
- Dashboards:
  - multiple tabs;
  - time interval selector similar to New Relic: relative presets (5/30/60 minutes, 3/6/12/24 hours, 3/7 days,
    1/3/6 months), custom range with "set end time to now", recently used ranges, timezone shown and changeable;
  - grid layout to place charts;
  - chart types: line, bar, stacked bar, table;
  - basic chart options: color mapping for series names, legend location and visibility, other standard options;
  - filters that can be referenced in queries with double curly brackets.
- Explore data (added 2026-09-19, see ADR 0012): write a query and view it as chart/table; time range picker, schema
  browser, add to dashboard, saved queries. Available to the `editor` and `admin` roles.
- Light and dark theme.
- Multi-user with roles (admin, viewer); permissions on specific dashboards anticipated.
- No registration: users are created by the admin; the admin user is set at first run.
- Modular: multiple internal databases (SQLite first, possibly Postgres) and multiple data connections (ClickHouse and
  Postgres first).

## Later
- Integrated chat to make edits directly in the UI (likely needs settings for domain knowledge).
- UI to edit all settings.
- Chat in Explore that lets the AI build the query itself.
