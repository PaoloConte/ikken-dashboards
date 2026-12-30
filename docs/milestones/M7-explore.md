# M7 — Explore data

**Reads:** ADR 0012, `contracts/07-ui-foundations.md` §5 + §6, `contracts/06-http-api.md` (explore, saved-queries,
connections schema rows, `POST /api/dashboards/{id}/panels`), `contracts/01-domain-model.md` (SavedQuery, §3, §4),
`contracts/03-query-semantics.md` (§2–§6, §9), `contracts/02-dashboard-schema.md` §2, §4, §5, the Findings of
`milestones/M5-viewer.md` (time range picker API, `DataGrid`, view state) and `M6-charts.md` (`Chart`, `chartData`),
and the existing `web/` + `e2e/` code.

## Goal
Editors and admins write a query against a connection and look at the result as a table or chart, with the schema
at hand, keep queries for later, and turn a result into a dashboard panel.

## Scope
### Backend
- **Saved queries** (`01`): store table + migration, `SavedQueryService` (own queries only: list, get, create, update,
  delete; name unique per owner; SQL is stored as written, validated only as a template — placeholders well formed),
  routes of `06`. The saved document holds connection id, SQL, declared variables (name, type, list?, last value)
  and the view (`table` / `line` / `bar` model of `02`).
- **Add to dashboard**: `POST /api/dashboards/{id}/panels` `{ base_version, tab_id, panel }` → new version with
  `source = explore`; the panel gets a layout at the bottom of the tab when none is given (first free row, full
  width 12 × 8 — record the rule); variables used by the SQL must exist as dashboard filters or built-ins, otherwise
  a validation error names them (the user adds the filter through YAML / MCP; Explore does not edit filters).
- Editors' ad-hoc queries already exist (`POST /api/explore/query`, guarded, audited with SQL hash).

### Web — `/explore` (editor+; sidebar entry enabled)
- **Schema browser** (left, 240 px, drawer below 1024 px): connection selector (remembers the last one per browser),
  "Filter tables" input, lazy tree schema → table → columns with normalised type badges and comments as tooltips;
  clicking a name inserts it at the cursor (quoted when the dialect needs it — decide the rule per dialect from
  evidence and record it).
- **SQL editor**: CodeMirror 6 (MIT) with SQL highlighting for the connection's dialect, `{{variable}}`
  highlighting, line numbers, Run = Ctrl/Cmd+Enter, light / dark theme from our tokens. Wrap it in the component
  layer behind a small Kotlin API (it will be reused by the YAML editor in M9); bundle through the existing webpack
  setup with modular imports; record the bundle size impact and the interop approach (verify, do not guess).
- **Variables**: every `{{name}}` that is not a built-in gets a typed input row (type selector, list toggle, value)
  generated from the SQL; the time range picker of M5 drives `from` / `to` / `interval_seconds`; timezone from
  preferences.
- **Result**: status line (rows, duration, truncated), `Table | Chart` toggle; the table is the M5 `DataGrid`; the
  chart tab has a small settings form for the `02` view model (type line / bar, x, y (multi), series, stacked, legend
  position) with column pickers fed by the result columns, and shows result-shape problems from `chartData`. Errors
  show the database message (editors may see it).
- **Save / Saved queries**: save, save as, open, rename, delete; unsaved-changes indicator; the URL carries the saved
  query id (`/explore?q=…`) so it can be reopened, not shared with other users.
- **Add to dashboard**: dialog to pick a dashboard and tab (and panel title), calls the endpoint above with the
  current SQL + view, handles `409 conflict` by reloading the version, then links to the dashboard.
- Responsive per `07` §6: below 768 px the editor sits above the result and the schema browser is a drawer.
- All strings in `en` and `it`.

## e2e
Real PostgreSQL and ClickHouse fixtures: browse schema and insert names; run with keyboard shortcut; variables of
every type incl. a list; time range change re-runs; truncated and failing queries; statement gate refusal (e.g.
`INSERT`) shown clearly; table ↔ chart with settings and a shape problem; save / reopen / rename / delete, isolation
between two users; add to dashboard (new version with `source = explore`, conflict path, missing filter error);
viewer cannot reach `/explore` nor its APIs; narrow viewport. Screenshots in light / dark at 1440 and 390 px under the
scratchpad `m7-shots/`, reviewed and fixed by the implementer.

## Out of scope
AI chat that writes the query (Phase 2), sharing saved queries, query history, CSV export, autocomplete from the
schema (nice to have — only if CodeMirror's SQL language gives it cheaply from the loaded schema; otherwise record
it as an open point).

## Findings

### Part 1 — backend + code editor component (2026-09-19)
Legend as in M6: [T] covered by an automated test, [S] read in the library source / type definitions installed in
`build/js/node_modules`, [M] measured, [B] checked by hand in the development build (`/dev/components`).

#### Saved queries
- Model: `SavedQuery(id, ownerId, content, createdAt, updatedAt)`, `content = (name, connectionId, sql, variables, view)`;
  `variables` are `VariableValue`s of `shared` (name, type, list, value; JSON `null` = no last value), `view` is the
  `View` of `02`. Table `saved_queries` (V6): text UUID id, `owner_id` FK → users, unique `(owner_id, name)`,
  `variables` / `view` as canonical JSON (`DocumentJson`), epoch-millis timestamps. `connection_id` is **not** a
  foreign key, because `01` lets a connection be deleted under its saved queries [T].
- Authorization: new action `MANAGE_OWN_SAVED_QUERIES` (editor+, own account only), checked by the `Authorizer` with
  the owner's account as the resource. Viewers and disabled users get `403`; the query of someone else is `404` for
  everybody, admins included (its existence is not revealed) [T core + server].
- Routes (all editor+, DTOs `SavedQueryDto` / `SaveSavedQueryRequest`): `GET /api/saved-queries` → whole list ordered
  by name (full objects: lists are small, `06` §3); `POST` → `201`; `GET /{id}`; `PUT /{id}` replaces the whole content
  (rename = `PUT` with a new name); `DELETE /{id}` → `204`. Request `{ name, connection_id, sql, variables?: [{ name,
  type, list?, value }], view: { type: table|line|bar, … } }`. Errors: `400 validation` with paths `name` (`blank`),
  `sql` (`blank`, `invalid_template`), `connection_id` (`connection_not_found`), `view.type` (`invalid_value` for
  `text`), `variables[i].name` (`invalid_variable_name`, `built_in_variable`, `duplicate_variable` — the same rules
  as an ad-hoc run, one shared function), `variables[i].value` (`wrong_variable_type`); `409 conflict` for a name the
  owner already uses; an unknown field or view type is the generic `400 Malformed request` of every typed DTO.
- Validation choices: the name is trimmed; the SQL is lexed in the dialect of its connection (placeholders well
  formed and not inside literals) and stored byte for byte; the **statement gate is not applied** at save (spec:
  "validated only as a template"; every run applies it). The connection must exist when saving; one that exists but
  cannot be opened (unregistered type, undecryptable secret) leaves the SQL unchecked. The view is only refused when
  it is `text`; its chart rules (`single_y_with_series`, colours…) are **not** checked, so that a half-configured
  chart can be saved — they are checked when the query becomes a panel. Declared variables need not match the
  placeholders of the SQL.
- Audit lines `saved_query_created` / `_updated` / `_deleted` with `actor_id`, `saved_query_id` (never name or SQL) [T].

#### `POST /api/dashboards/{id}/panels`
- Request `{ base_version, tab_id, panel }`, `panel` = a panel of `02` §4 as JSON, `id` and `layout` optional.
  Response `201` + `DashboardDetails` (dashboard, new version with `source = explore`, document, warnings) — the
  same body as a save; the generated id is `document.tabs[..].panels.last().id`. No version `message` (not in `06`).
- How: the current document is re-encoded to its JSON tree, the panel is appended to the tab, and the tree goes
  through the ordinary `DocumentValidator` + `appendVersion`, so every rule, path (`tabs[i].panels[n]…`), warning
  and the atomic conflict check are those of `PUT` [T]. Errors: `400 validation` (`tab_id` → new code `unknown_tab`,
  en / it texts added; a missing filter → `unknown_variable` at `tabs[i].panels[n].query.sql` with `params.name`
  and the message "uses {{region}}, which is neither a built-in variable nor a declared filter"; shape errors such as
  `unknown_field`, `wrong_type`; `overlap`, `duplicate_id`, `statement_not_allowed`…), `403` viewer, `404`,
  `409 conflict` + `details.current_version` for a stale base, `409` for a deleted dashboard [T].
- **Layout rule**: without `layout` the panel gets `x = 0, w = 12, h = 8, y = max(y + h)` over the panels of that tab
  (0 in an empty tab) — the first row below everything, never a gap higher up. A given layout is validated as is.
- **Panel id rule**: without `id`: title → NFD, diacritics dropped, lower case, every run of characters outside
  `[a-z0-9]` → `_`, trimmed of `_`; empty → `panel`; starting with a digit → prefixed `panel_`; then `_2`, `_3`, …
  until no panel **of the whole document** has it (ids are unique per document). A given id is validated as is
  (`duplicate_id` when taken). Letters of non-Latin scripts are dropped ("日本" → `panel`).
- Testcontainers [T]: `DashboardsOnRealDatabasesTest` runs an ad-hoc query with a scalar and a list variable on real
  PostgreSQL, adds it as a bar panel, and a viewer gets the same rows by reference from version 3.

#### Code editor (`ui/CodeEditor.kt` + `resources/codemirror.mjs`)
- API: `CodeEditor(value, onChange, language: CodeLanguage.Sql(SqlDialect.POSTGRESQL | CLICKHOUSE) | CodeLanguage.Yaml,
  label, readOnly = false, onRun: (() -> Unit)? = null, handle: CodeEditorHandle? = null)`; `CodeEditorHandle.insert(text)`
  replaces the selection / inserts at the cursor, scrolls there and focuses the editor (no-op while read-only or not
  on screen). The editor fills its parent (`h-full`): the parent gives the height. Mapping a connection type to a
  `SqlDialect` is left to the Explore page.
- Interop: unlike ECharts, the shim is not only imports. `codemirror.mjs` assembles the editor (extensions, theme,
  highlight style, compartments) and exports one `createEditor(parent, config)` returning `{ setValue, setLanguage,
  setLabel, setReadOnly, setDark, insert, destroy }`; Kotlin binds just that with `@JsModule("./codemirror.mjs")`.
  Reason: CodeMirror's API is dozens of classes and facets; modelling them as Kotlin externals (or `dynamic`) would be
  more code with no type safety gained. Packages (all MIT [S: `npm view`]): `@codemirror/state` 6.7.5, `view` 6.43.12,
  `commands` 6.11.1, `language` 6.12.4, `lang-sql` 6.10.0, `lang-yaml` 6.1.3, `@lezer/highlight` 1.2.3 — not the
  `codemirror` meta package (it would add search, lint and autocomplete UI). `kotlin-js-store/yarn.lock` updated with
  `kotlinUpgradeYarnLock`.
- Dialects [S `lang-sql/dist/index.js`]: `PostgreSQL` exists; there is **no ClickHouse dialect** (StandardSQL, PostgreSQL,
  MySQL, MariaSQL, MSSQL, SQLite, Cassandra, PLSQL). The nearest preset, MySQL (backticks, `#` comments), is wrong for
  us: it makes `"…"` a string, where ClickHouse has an identifier, and has no `//` comments or backslash escapes. Chosen: `SQLDialect.define({ backslashEscapes, hashComments,
  slashComments, identifierQuotes: '"`' })` — exactly the ClickHouse lexical rules `core` already uses (`SqlSyntax`,
  verified in M2), with the standard SQL keyword / type lists. ClickHouse-only words (`PREWHERE`, `DateTime64`, …)
  are therefore not coloured [B: `# comment` is a comment only with the ClickHouse dialect; the switch is live].
- `{{variable}}`: a `MatchDecorator` view plugin with the placeholder regex of `03` §2, in SQL and YAML alike; it
  also marks a placeholder inside a string literal or comment (the server refuses / ignores those) [B].
- Keys [S `commands`]: `defaultKeymap` binds `Mod-Enter` to `insertBlankLine`, so Run is bound with `Prec.highest`
  and handles the key only when `onRun` is given [B: Cmd+Enter ran once, no line inserted]. `Tab` is not bound
  (`indentWithTab` is left out on purpose): Tab moves the focus, so the editor is not a keyboard trap.
- Controlled value: `onChange` fires for every document change except those made by `setValue` (own annotation);
  `setValue` dispatches only when the text differs from the document, so the echo of `onChange` never touches the
  selection [B: typing in the middle of a line keeps the cursor]. An external value replaces the whole document and
  stays undoable.
- Theme: `EditorView.theme` + `HighlightStyle` written with our CSS variables, so a theme switch repaints through CSS
  alone; `EditorView.darkTheme` is reconfigured too for CodeMirror's own defaults [B: live switch, computed colours].
  New tokens `--code-keyword|string|number|type|property|variable` in `theme.css` = data colours mixed 70 % with
  `--fg`: every one ≥ 5:1 on `--surface` in both themes [M] (the pure data colours go down to 3.1:1 as text).
  Monospace = `--font-mono`, size `--text-sm`.
- Accessibility [S + B]: CodeMirror gives the content `role="textbox"`, `aria-multiline` and, with the `readOnly`
  facet, `aria-readonly`; the label is set through `contentAttributes` (`aria-label`). Read-only keeps the editor
  focusable and selectable (`editable` is left on). Dispose: `view.destroy()` in `onDispose` [B: the editor's DOM is
  detached from its parent after leaving the page, no console errors].
- context7 was not used: everything above was read in the installed sources and type definitions instead.

#### Bundle [M] (`ikken-web.js`, production, bytes raw / `gzip -9`)
before 2,326,049 / 671,146 · after 2,680,010 / 786,929 (**+354 KB / +116 KB**) although only the development-only
gallery uses the editor: the shim has top-level side effects, so webpack keeps it. With a real use of `CodeEditor`
compiled in (temporary, reverted): 2,684,681 / 788,454. The autocomplete and search UI and the other dialects'
word lists are tree-shaken out [M: their strings are not in the bundle].

#### e2e of the editor: left to part 2 — decision
The gallery is not in the production jar, and no production page can host the editor honestly before `/explore`
exists. Writing a second e2e harness against the webpack dev server for one component was judged speculative: the
Explore e2e list of this spec (insert names, Ctrl/Cmd+Enter, variables highlighted, theme screenshots) exercises every
editor feature on the real jar. Part 1 checked the component by hand in the development build (items marked [B]).
Hooks for the tests: the wrapper has `data-code-editor`; the content is `role=textbox` with the given `aria-label`.
**Not verified in part 1**: narrow viewport / touch behaviour, screenshots, the YAML editor's needs beyond highlighting.

#### Open points for the owner
1. `06` says deleting a connection returns "the referencing dashboards/saved queries". Only dashboards are listed
   (unchanged): saved queries are private, so showing an admin other users' query names needs a decision (count only?).
2. Status `201` for `POST …/panels` (a panel and a version are created); `POST …/versions/{n}/restore` answers `200`.
3. Saved-query validation choices above (no statement gate, view rules unchecked, connection must exist) — confirm.
4. No limit on the number of saved queries per user, nor on name / SQL length.
5. ClickHouse keyword colouring: acceptable as standard SQL words, or add a ClickHouse word list later?
6. Autocomplete from the schema (spec "nice to have"): `lang-sql` has `schemaCompletionSource`, but it needs
   `@codemirror/autocomplete`'s UI in the bundle and a schema fed into the editor — not part of this API; open.
7. The server test world (`World`, `world()`) moved from `DashboardsTest` to `TestSupport.kt` to be shared.

### Part 2 — the `/explore` page and its e2e tests (2026-09-19)
Legend: [T] asserted by `e2e/ExploreTest` (real Chrome, PostgreSQL 17, ClickHouse 26.8) or a server test, [E] tried by
hand against the real servers that day, [L] looked at in the screenshots (light / dark, 1440 / 390 px, `m7-shots/`).

#### Placeholders → variables form: one small endpoint, no lexer in the browser
- Evidence: the rules live in `core` (`SqlLexer` + `QueryTemplate`, JVM only) and depend on the `SqlSyntax` each
  datasource declares; `shared` has none of it (only `BUILT_IN_VARIABLES`). Moving the lexer to `shared` would also move
  `SqlSyntax` and make the browser know each connection's syntax; a second lexer in Kotlin/JS could drift.
- Built: `POST /api/explore/variables` `{ connection_id, sql }` → `{ variables: [names] }` (editor+; `QueryService.placeholders`
  = `QueryTemplate.parse` with the connection's syntax; names in order of first use, built-ins included, nothing is
  executed or audited). Errors are those of a run: `422 invalid_template`, `422 connection_not_found`, `403` [T server].
- The page asks 300 ms after the SQL or the connection last changed and keeps the previous names while the template
  is malformed. **Run asks again first when the text changed since the last answer**, so Ctrl/Cmd+Enter right after
  typing never runs with stale names; all handlers read the state when they run, not values of the composition.
  A placeholder in a comment gives no row; one in a string literal is the server's `invalid_template` [T].

#### Identifier quoting when a name is inserted (`explore/Identifiers.kt`)
- PostgreSQL = the rule of its own `quote_ident()` [E: `quote_ident` leaves `events`, `name` bare and quotes `Events`,
  `user`, `time`, `a b`, `_x1$`, `1abc`, `été`]: bare only for `[a-z_][a-z0-9_]*` that is not a keyword with
  `catcode <> 'U'` (164 words of `pg_get_keywords()` on PostgreSQL 17, embedded); else `"…"` with `"` doubled.
- ClickHouse [E]: names are case-sensitive (`Events` works bare, `events` does not find it); there is no quoting
  function in SQL (`backQuoteIfNeed` does not exist). Each of the 421 one-word entries of `system.keywords` was used as
  a column and a table name (select first / later, `WHERE`, `GROUP BY`, `ORDER BY`, qualified, as table): only `all`,
  `distinct`, `false`, `not`, `null`, `top`, `true` did not read the column back; `inf`, `infinity`, `nan` (any case)
  are literals. Rule: bare for `[A-Za-z_][A-Za-z0-9_]*` except those ten words; else backticks with `\` and `` ` ``
  escaped by a backslash [E]. `1abc` and `_x$` also worked bare on 26.8 but are quoted (conservative).
- A table is inserted with its schema (`public."Order Items"`, ``default.`Page Views` ``): always correct whatever the
  search path / default database; a column and a schema alone. The inserted queries run on both databases [T].
- A connection type other than `clickhouse` gets PostgreSQL highlighting and quoting (only two types are registered).

#### How the tests type into CodeMirror
Measured against the body of the run request: `locator.fill(text)` on the content element (`[data-code-editor]
[role=textbox]`), `keyboard.insertText` and `pressSequentially` all produced exactly the text (multi-line, indented,
with `{{…}}` and brackets). The tests use `fill` for whole texts and `keyboard.type` to continue at the cursor after
an insertion from the schema browser (which also proves the editor got the focus back). A test must wait for a modal
dialog to be gone before pressing keys in the editor: while `<dialog>` is open the page behind it is inert.

#### Choices where the spec is silent
1. **Layout**: editor above result at every width (fixed share 32 % of the height, 220 px below 768 px), the result
   scrolls inside itself; no resizable split (not needed for a stable layout — open point 3). Run and Cancel are one
   button of fixed width; a result stays on screen, dimmed, while the next run is on its way.
2. **Connection**: the first by name, then the one last chosen in this browser (`localStorage ikken.explore.connection`).
   Changing it keeps the SQL. A single schema is unfolded from the start (ClickHouse `sel` sees only `default`).
3. **Filter tables** loads the tables of every schema (one request each) and hides schemas without a match.
4. **Variables**: type `string` until changed; changing type or list empties the value. A list is typed as values
   separated by commas (a string containing a comma cannot be typed). `datetime` is typed on the wall clock of the
   preference zone (`datetime-local`), a list of them as ISO instants. An empty value = unset: Run is then refused in
   the browser ("Give every variable a value", the rows say which) and nothing is sent [T]. Ctrl/Cmd+Enter works from
   anywhere on the page, not only the editor [T].
5. **Time range**: default and `Default` = last 7 days (not saved with the query — `SavedQuery` has no field for it).
   A change runs the query again only if it has run and uses `from` / `to` / `interval_seconds` [T]. The chip has no
   resolved-range tooltip: `QueryResult` does not carry the resolved instants.
6. **View**: what is on screen is what is saved / added (`table` while the table shows — chart settings made before
   switching back are then not saved). The first look at the chart proposes x = first date/datetime, else first text
   column, y = first other numeric column. y offers numeric columns only; columns a view names but the result lacks stay
   listed. Colors, labels, axes, `smooth` of a reopened view are kept untouched (no form for them). The table uses the
   saved `TableView` as is (25 rows per page).
7. **Unsaved changes** = SQL, connection, variables (type / list / value) or view differ from what was opened or
   saved; a never-saved query without SQL has nothing to lose. In-app navigation asks through a new `Router.leaveGuard`;
   closing / reloading the tab through `beforeunload` [T both]. Back / forward: the URL has already changed when
   `popstate` fires, so the page's entry is pushed again and the question asked — after "Discard" the history has one
   extra entry (not tested). "Save" on a new query is "Save as". Deleting the open query leaves its text as a new query.
8. **Add to dashboard**: the dialog loads the chosen dashboard with `GET /api/dashboards/{id}`, which records a view
   (it appears under "Recently viewed"). `409` + `current_version` → the dashboard is loaded again and the panel posted
   once more [T: 409 then 201, version 3, `source = explore`]; a tab that disappeared meanwhile is reported instead.
   `unknown_variable` errors are shown as "The dashboard has no filter for {{region}}" with what to do; other field
   errors as `path: text`. The link opens `/d/{id}?tab=…`; with an unsaved query the leave question comes first [T].
9. `Api.request` now aborts its `fetch` when its coroutine is cancelled (all calls; abandoned panel requests too).
10. Shared code touched: `Filter.parseValue` → `VariableType.parseValue`; `TruncatedBadge` public; `Tooltip(fill)`;
    `Field(labelHidden)`; `Drawer` extracted from the shell's navigation drawer; `DisabledNavItem` removed (unused);
    `Messages.fieldErrorText` / `failureText` replace three copies of the same mapping.

#### New `ui` components (all in `/dev/components`, "Query workbench")
`Workbench(title, actions, sideLabel, side(act), toolbar, editor, inputs, resultLabel, result, onShortcut)`,
`WorkbenchTitle`, `SidePane`, `ResultBar`, `ResultBody(stale)`, `ResultWithSettings`, `StatusLine(kind, text, details)`,
`SegmentedToggle` + `Segment`, `NamedRow`, `InputGroup`, `Sized(widthPx, grow)`, `ControlLine`, `Tree` / `TreeBranch` /
`TreeLeaf` / `TreeNote`, `Drawer`, `FieldGroup`, `HeaderAction`, glyphs `PLAY STOP TABLE COLUMN SAVE`. The gallery was
compiled, not looked at (the e2e jar is a production build).

#### Changed after looking at the screenshots [L]
Header actions are icons below 768 px (they took two rows); one Run / Cancel button of fixed width (the time chip
jumped); stale result dimmed while running; "Unsaved changes" no longer appears after only picking a connection;
everything on one 12 px gutter (status, table text, editor and schema pane were 4 px apart); chart settings in two
columns (the form was cut at 900 px height) with "Stacked" away from the y check boxes; y offers numeric columns only;
variable rows: name on its own line and a growing value field at 390 px, check box on the controls' center line.

#### Open points for the owner
1. **Cancel is client-side only** [E]: after the browser aborts the request, `pg_sleep` was still `active` in
   `pg_stat_activity` 1.5 s later — Ktor / Netty does not cancel the call when the client goes away, so the query ends
   by itself or at the 30 s guard. A server-side cancel (contract `03` §5 has the datasource mechanics) needs a design.
2. `POST /api/explore/variables` is new in `06`; the ClickHouse word list and the PostgreSQL keyword list are tied to
   the verified versions (26.8 / 17).
3. Resizable panes, autocomplete from the schema, a saved time range and keeping chart settings while the table shows
   were left out; Escape inside a menu that is inside a dialog closes the dialog too (native `<dialog>` behaviour).
4. `unset_variable` for a list: an empty text is "no value"; an empty list cannot be typed.

#### Not done / not verified
Contracts and `STATUS.md` not edited. Touch devices, Safari, Firefox not tried. Back / forward with unsaved changes
and the 768–1023 px range (drawer + icon sidebar) were not tested. No Kotlin/JS unit tests exist in `web`: the quoting
rules are covered by the e2e insertions and the [E] experiments only.

### Follow-ups (cancel, smooth, connection references) (2026-09-19)
Legend: [T] automated test (`core`, `server` with Testcontainers, `e2e`), [S] read in the source / compiled output.

#### 1. Cancel ends the statement on the database
- HTTP: `POST /api/explore/query` takes an optional `run_id` (string chosen by the client); `POST /api/explore/cancel`
  `{ run_id }` → always `204` for an editor+ (`403` for a viewer): an id that is unknown, already finished or of another
  user changes nothing and is answered the same. The cancelled run itself answers `422` with the new kind `cancelled`
  (`QueryError.Cancelled`, `ErrorKind.CANCELLED`, en / it texts; the `adhoc_query` audit line has `error=Cancelled`).
  A `run_id` the same user already has on its way is refused with `409 conflict` (`Reason.RUN_ID_IN_USE`) instead of
  silently making the first run uncancellable. Without `run_id` (API clients, later MCP) nothing is registered.
- `core`: `QueryService` keeps `ConcurrentHashMap<(userId, runId), Job>`. The key holds the user id, so a foreign id
  simply does not exist for the caller. The run is a lazy `async` child registered with `putIfAbsent` before it starts
  and removed in `finally` (`remove(key, job)`) — after success, failure, cancel and a cancelled caller [T: registry
  empty after each]. Cancelling the child throws `CancellationException` into the datasource call, which is what M2
  verified to end the statement; `coroutineScope` returns only after the datasource finished its clean-up, so the
  `cancelled` answer is sent after the cancel request went to the database. A cancelled *caller* still propagates
  (`ensureActive()`), it is not turned into `Cancelled`.
- Real databases [T `DashboardsOnRealDatabasesTest.aCancelledExploreRunEndsItsStatementOnTheDatabase`, through the HTTP
  API]: `SELECT pg_sleep(30)` is `active` in `pg_stat_activity`, and `SELECT count() FROM numbers(1000000000000)` is in
  `system.processes`; after `POST …/cancel` both are gone within the 2 s the test allows (measured once: first poll
  after the cancel, 46 ms PostgreSQL / 64 ms ClickHouse including the `exec` round trip) and the run answers `422
  cancelled`. The observation queries are those of the M2 datasource tests, run as the database admin in the container.
- **Decision — how the page learns the outcome**: it does not wait for it. A `fetch` that was aborted cannot receive
  the `cancelled` answer, and keeping it open instead would add a "cancelling…" state and a second path for every other
  way a run is given up. So there is one function, `ExploreState.abandon()`: abort the request (as before) **and** send
  `POST /api/explore/cancel` fire-and-forget; "Cancelled" is shown at once as before. It is used by Cancel, by a new run
  while one is on its way (Ctrl/Cmd+Enter, time range change), by opening another query, and when the page goes away
  (`DisposableEffect` — the cancel request is launched in `GlobalScope` because the page's scope is the thing being
  cancelled). The `cancelled` kind is therefore seen by API clients that keep their request open, and by the audit log.
  Run ids are `kotlin.uuid.Uuid.random()`: the compiled stdlib uses `crypto.getRandomValues` [S], which also works on
  plain-http deployments where `crypto.randomUUID` does not exist.
- e2e [T]: Run on `SELECT pg_sleep(20) AS cancel_me` → seen `active` in `pg_stat_activity` → Cancel → "Cancelled", the
  request is aborted, and the statement is gone within 2 s.
- Known limits: (a) a cancel that reaches the server before its run was registered (request still being read /
  authenticated) does nothing, and the statement then ends by itself or at the 30 s guard — not observed, the window is
  a few ms; (b) closing the tab or losing the network sends no cancel; (c) the registry is per process (fine for the
  single-process MVP).
- **Dashboard path — checked, unchanged on purpose**: panel and filter-option queries run in the `ResultCache` scope
  ("a caller that goes away does not cancel", single flight) [S `ResultCache.kt`], and Ktor / Netty does not cancel a
  call whose client left (part 2, open point 1). A panel request abandoned by the browser (tab switch, navigation,
  refresh) therefore runs up to its 30 s guard and still fills the shared cache, which the next viewer benefits from.
  No cancellation was added there.

#### 2. `smooth` in the chart settings
"Smooth lines" check box under "Stacked", only while the type is line; `ChartView.edit(smooth = …)`. It is part of
`state.view`, so it is saved with the query and sent by "Add to dashboard" without further code. Switching to bars and
back loses it (a `BarView` has no such field) — same as before for a reopened view. [T e2e: `series[].smooth` false →
true through `element.chart.getOption()`, check box absent for bars, `"smooth":true` in `GET /api/saved-queries`,
checked again after a reload, and `smooth = true` on the chart of the panel added to the dashboard.]

#### 3. Deleting a connection lists saved queries too
- `CoreError.ConnectionInUse(dashboards, savedQueries: List<SavedQueryUse(ownerName, count)>)`; new store function
  `SavedQueryStore.countByOwner(connectionId)`; `ConnectionService` now also gets the saved-query and user stores.
  A connection used only by saved queries now needs `confirm=true` as well (one existing server test adjusted).
- HTTP: the `409 conflict` of `DELETE /api/connections/{id}` has `details.saved_queries: [{ owner_name, count }]`
  (ordered by owner name) next to `details.dashboards` (now possibly `[]`). No id, name or SQL of a query is sent
  [T server: the body contains neither]. Message: "Dashboards or saved queries use this connection; repeat the request
  with confirm=true to delete it anyway".
- Connections screen: the confirm dialog lists the dashboards (as before, omitted when there are none) and one line per
  owner: "2 saved queries of Editor" / "1 query salvata di …"; the explanation text names both.
- Explore with a query whose connection is gone — it was **not** handled: the selector was blank (a `<select>` whose
  value matches no option), the schema tree showed a red "Connection not found" and Run produced the same error. Now:
  the selector shows a "Deleted connection" option (only in that case), the schema tree and the result area say "The
  connection of this query was deleted. Choose another connection to run it.", no schema request is made, Run is
  disabled and Ctrl/Cmd+Enter does nothing; choosing a connection makes everything work again [T e2e: counts in the
  dialog, no private name, placeholder, disabled Run, no run request from the shortcut, then a run on the other
  connection]. Saving such a query unchanged is still refused by the server (`connection_id: connection_not_found`,
  part 1 validation choice) and shown as a toast.
- [T]: `core` (counts per owner, other connections not counted, queries survive the delete), `store-sql`
  (`countByOwner`), `server` (shape, privacy, the query stays readable and answers `422 connection_not_found`), e2e.

#### Open points for the owner
1. `run_id` is optional and free text (no length limit, like the other Explore fields). Make it required for
   cookie-authenticated calls?
2. Two owners with the same display name give two identical lines in the delete dialog (no email is shown).
3. Contracts `01` (references), `03` §9 (`Cancelled`), `06` (`/explore/cancel`, `run_id`, `details.saved_queries`) and
   `STATUS.md` were not edited, as instructed.
4. "Add to dashboard" is still offered for a query whose connection was deleted; the panel is then saved with the
   `connection_not_found` warning of the document validator (unchanged behaviour, not tested here).
5. The known "test server did not start within 120 s" happened again once during these builds, in an untouched test
   (`DashboardPageTest`, table formats): last probe `java.net.SocketException: Unexpected end of file from server`,
   while the server log ends with `Application started in 0.116 seconds` / `Responding at http://0.0.0.0:57395` — the
   server was up and the probe still failed for 120 s. Not investigated; the next full build was green (370 tests).
