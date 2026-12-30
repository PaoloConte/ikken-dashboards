# M16 — Connections named by a slug — built 2026-09-20

ADR 0024. Contracts 01, 02, 05 and the user docs change with the code.

## Model and store
- `Connection.slug`; migration V12 adds the column, unique, and fills it for the connections that exist from their
  type and name (collisions get `-2`, `-3`…).
- `shared`: `connectionSlug(type, name, taken): String` — lowercase, accents folded, anything else a hyphen, no
  leading or trailing hyphen, capped in length, never empty (falls back to the type), and never equal to a slug or an
  id already taken. Pure, unit-tested; the same function the form uses to propose one.
- `ConnectionService`: `create` makes the slug when none is given; `update` takes one (validated: the pattern, unique
  among ids and slugs, not blank). Audit keeps the old and the new slug when it changes.

## Resolving a reference
- One place in `core`: a reference is a connection whose **id** it is, else one whose **slug** it is, else none.
  Used by panel queries, filter option queries, saved queries, Explore, the MCP tools and document validation
  (an unknown connection stays a warning).
- What Ikken writes uses the slug: Explore's "add to dashboard", the panel editor, the examples of the authoring
  guide, and `list_connections`, which returns `slug` beside `id` and `name`.

## UI
- Connections list: the slug under the name, in monospace, copyable.
- Connection form: a **Slug** field, proposed from the type and the name while it is untouched and the connection is
  new; for an existing connection, changing it warns that documents naming the old slug will not find it any more
  and says how many dashboards and saved queries use it (the count `ConnectionInUse` already knows).

## Docs
Contract 01 (the field and its rules), 02 §4 (`connection` is an id **or** a slug; what Ikken writes), 05
(`list_connections`, the `connection_id` arguments), `docs/user/connections.md`, `dashboard-yaml.md`, `mcp.md`.

## Not in this milestone
No conversion of documents, in a pass or on save (ADR 0024): the owner's own dashboards are converted through MCP
when they ask.

## As built
- The resolver is `ConnectionStore.findByReference` (id first, then slug), reached through `DataSourceRegistry.open`:
  panel queries, filter option queries, saved queries, Explore, MCP and document validation go through it, and the
  datasource pool and the result cache are keyed by the resolved connection, so the two ways of naming it are one.
- A slug that is taken answers `validation` with the field error `taken` on `slug` (new `FieldErrorCode.TAKEN`),
  rather than a conflict reason: it is a field the admin typed.
- `GET /api/connections/{id}/usage` gives the form the dashboards and the saved-query counts behind the warning; it
  is the same list `DELETE` returns without `confirm`.
- The panel editor and the filter form write the slug only for a connection chosen there: one the document already
  names keeps its own words, so opening and applying changes nothing.
- Migration V12 is a Flyway **Java** migration (`db.migration.sqlite.V12__connection_slugs`) so that the backfill uses
  `connectionSlug`; SQLite cannot add a unique column, so it adds, fills, then indexes.

### Not verified
The full build was not re-run: `shared` on JS, the datasource modules, `llm` and `mail-smtp` were not touched and not
run. Nothing checked the form in a dark theme, in Italian or on a narrow screen. No real dashboard was converted.
