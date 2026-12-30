# M5 — Viewer

**Reads:** `contracts/07-ui-foundations.md` (all), `contracts/02-dashboard-schema.md` (all), `contracts/06-http-api.md`
(§3 folders / dashboards rows, §4, §5), `contracts/03-query-semantics.md` (§4, §7–§9), `contracts/01-domain-model.md`
§3, ADR 0017, 0018, the Findings of `milestones/M3-admin-ui.md` (component layer, conventions) and
`milestones/M4-dashboards-backend.md` (document model, HTTP shapes), and the existing `web/` + `e2e/` code.

## Goal
Every role can find and look at dashboards: home page, dashboard page with tabs, the 12-column grid, panels with all
their states, the New Relic-like time range picker, the filter bar, auto and manual refresh, shareable URL state.
Chart drawing itself is M6: until then `line` / `bar` panels show their result through the table renderer with a small
"chart coming" note, so the whole data path is real and tested.

## Part 1 — home, dashboard page, panels
- **Dashboards home** (`/`): folders (single level, collapsible) and root dashboards, search by title, "recently
  viewed" (last 8, per user). Sidebar "Dashboards" section lists the same folders / dashboards (replaces the empty
  state). Empty states for "no dashboards" (different text for viewers and for editors, who are pointed to MCP / YAML).
- **Recently viewed**: new store table + Flyway migration (user, dashboard, viewed_at — one row per pair, updated),
  recorded by the server when a session-authenticated user fetches a dashboard; `GET /api/dashboards/recent`. Deleted
  dashboards are excluded. Add the entity to the Findings for contract `01`.
- **Dashboard page** (`/d/{id}`): header (breadcrumb `Folder / Title`, description tooltip), tabs as pills (hidden for a
  single tab), the grid of `07` §3 (12 columns, 12 px gap, row unit 36 px; inline styles for placement; one column in
  `(y, x)` order below 768 px keeping pixel heights), panel frame (title, description tooltip, hairline border,
  radius 10).
- **Panel loading**: one request per panel to `POST /api/dashboards/{id}/query` with bounded parallelism (4), only for
  the visible tab; panels keep their previous data visible while reloading. States of `07` §3: `loading` skeleton,
  `ok`, `empty`, `error` (database details only when the API returns them), `unset variable` ("Select <label>"),
  `connection not found`, `truncated` badge with the row limit in a tooltip. When the response says the dashboard has
  a newer version, offer a reload.
- **Views**: `table` per `07` §3 and `02` §5.2 (sticky header, 32 px rows, right-aligned numbers with tabular figures,
  value formats of `02` §5.4 via `Intl` in the user's language, dates in the user's timezone, client-side sort and
  pagination, nulls empty); `text` = sanitized markdown (no raw HTML, no images, links in a new tab with
  `rel="noopener noreferrer"` — ADR 0018); choose the markdown library by evidence (permissive licence, maintained,
  safe by default or paired with a sanitizer) and record why. `line` / `bar`: table renderer + note (until M6).
- **Dashboard `···` menu** (editor+): Move to folder, Delete (soft) with confirmation; "Edit YAML" and "Version
  history" entries are shown disabled until their milestone. Deleted dashboards: an editor+ "Trash" view on the home
  page with Restore. Folder management for editors: create, rename, delete (refused when not empty, clear message).
- **About** dialog in the user menu: version (from `/api/info`) and the origin of the name as in `README.md`, in both
  languages.
- **Carry-over**: Connections screen — deleting a connection that dashboards use shows the referencing dashboards and
  asks for confirmation (`?confirm=true`).

## Part 2 — time range picker, filters, refresh, URL state
- **Time range picker** exactly as `07` §4 (from the owner's New Relic screenshot): chip trigger; popover with
  `Default` + grouped relative presets + `Set custom`; custom pane with from–to date-time inputs, `Set end time to
  now`, `Apply`, recently used custom ranges (last 5, `localStorage`); footer with `(GMT+02:00) Europe/Rome` and
  `Change settings` → Preferences. Full-screen sheet below 768 px. Keyboard operable. All date handling in the user's
  preference timezone (not the browser's) — verify the approach for timezone-correct conversion of the custom
  inputs (`Intl` based; no heavy date library unless justified and recorded).
- **Filter bar**: one control per filter in document order — select chips (`Label: value ▾`, searchable, checkboxes
  when `multi`, options from `static` or `POST …/filter-options`, dependent filters reload when an earlier filter
  changes), typed free inputs applied on Enter / blur, date / datetime inputs. Defaults from the document; an unset
  single-value filter shows its panels as "Select <label>".
- **Refresh**: selector `off 30s 1m 5m 15m 1h` (default from the document) + manual refresh button (sends
  `refresh: true`, ADR 0018); no refresh for hidden tabs or a hidden browser tab; relative ranges re-resolve on every
  refresh (the server returns `from` / `to`, shown in the chip tooltip).
- **URL state** (`07` §2): `?tab=…&last=7d` or `&from=…&to=…`, filters as `f.<name>=value` (repeated for lists),
  restored on load, updated without adding history entries for every keystroke; shareable between users.

## e2e (both parts)
Playwright tests against real PostgreSQL and ClickHouse containers with seeded data and dashboards created through the
HTTP API (reuse / extend the fixtures): home, search, recents, folders; viewer vs editor affordances; tabs; grid
placement at 1280 px and stacking at 390 px; every panel state; table sort / pagination / formats in `en` and `it`;
text panel sanitization (script and image are not rendered, link opens in a new tab); time presets, custom range in a
non-browser timezone, recently used; filters incl. multi-select, dependent query-driven filter, unset filter; manual
refresh bypasses the cache (assert through the `cached` flag); URL state round trip in a second browser context;
About; connection-in-use delete. Screenshots of every screen and state in light / dark at 1440 and 390 px under the
scratchpad `m5-shots/`, reviewed and fixed by the implementer.

## Out of scope
Chart drawing (M6), Explore, YAML editor + version history UI, MCP, kiosk mode, CSV export.

## Findings
### Part 1
Recorded on 2026-09-19. **[T]** = asserted by a test of this part, **[D]** = read in the library's documentation
(context7, `/markdown-it/markdown-it`), **[N]** = `npm view` on 2026-09-19.

#### Markdown library: `markdown-it` 15.0.2 (npm, bundled by webpack, version in `libs.versions.toml`)
- MIT [N]; last publish 2026-09-12 [N]; its dependencies are MIT / BSD-2 (`entities`) / Python-2.0 (`argparse`, used
  by its CLI only) — licences as declared on npm, not audited further.
- **Safe without a sanitizer while raw HTML stays off** [D `docs/safety.md`: "Output will be safe without sanitizer";
  `javascript:`, `vbscript:`, `file:` and `data:` links are refused by `validateLink`]. We construct it with
  `html: false` (also its default) and `linkify: false`. [T]: `<script>`, `<img onerror>` and `<b>` arrive as visible
  text, no element is created, `window.injected` stays unset, a `javascript:` link is not a link.
- Links: the `link_open` renderer rule sets `target="_blank"` and `rel="noopener noreferrer"` (the documented way
  [D `docs/architecture.md`]) [T: attributes and a real popup]. Images: the `image` rule returns the escaped
  alternative text, so no `<img>` is ever produced [T].
- The HTML string is set with `innerHTML` inside `ui/Markdown.kt` only; its typography is the `.markdown` block of
  `theme.css` (generated HTML cannot carry utility classes).
- Rejected: `marked` (not safe by default: needs DOMPurify as a second dependency); building Compose nodes from a
  markdown AST (more code, same safety). Kotlin/JS consumes the CommonJS build through `@JsModule` [T: the bundle runs].

#### Entity for contract `01` (owner to add): `dashboard_views`
`user_id`, `dashboard_id` (both FK), `viewed_at` (epoch ms); primary key `(user_id, dashboard_id)`, one row per pair,
replaced by an upsert (Exposed `upsert` → SQLite `ON CONFLICT DO UPDATE`) [T]. Migration `V5`; Flyway ↔ Exposed sync
test green [T]. Purging a dashboard deletes its views; soft-deleted dashboards are filtered out when listing and
come back with a restore [T]. It lives in `DashboardStore` (`recordView`, `listRecentlyViewed`), not in a store of
its own.

#### API additions (contract `06` to be updated by the owner)
1. `GET /api/dashboards/recent` (viewer+) → `DashboardDto[]`, latest view first, at most 8, deleted ones left out. The
   constant path wins over `/{dashboardId}` in Ktor's routing [T].
2. A view is recorded by `GET /api/dashboards/{id}` **only for a session call** (no `Authorization: Bearer` header),
   also when an editor opens a dashboard that is in the trash. Requests with an API token never record [T].
3. `ApiErrorDetails.variable`: the filter name of an `unset_variable` error, so the panel can say "Select <label>"
   without parsing the English message. Like the other `details` fields it is serialized as `null` everywhere else
   (the wire-shape test was updated).
4. Nothing else was missing for folders and trash.

#### Hand-over to part 2
- `ikken.web.viewer.DashboardViewState(document)`: `timeRange: TimeRange` (starts as `time.default`),
  `filterValues: Map<String, JsonElement>` (only what the viewer changed: a missing name = the filter's default,
  `JsonNull` = unset — exactly the wire form of the API), `activeTabId`, `refresh(bypassCache)` /
  `refreshRequest`, and `resolvedRange` (the `from` / `to` of the latest response, written by the page). All are
  Compose state; `LoadedDashboard` in `pages/DashboardPage.kt` reloads the visible tab's panels when any of them
  changes (4 requests at a time, previous data stays visible). Controls and the URL only read / write this object.
- Slots (empty composables in `pages/DashboardPage.kt`): `HeaderControlsSlot(state)` — right side of the header bar
  (wraps under the title below 768 px) — and `FilterBarSlot(state)` — under the tabs. Their containers are
  `empty:hidden`, so nothing is reserved until part 2 fills them.
- `Router` still knows only `location.pathname`; part 2 adds the query string. The state is recreated when a newer
  version of the dashboard is loaded (tabs and filters may have changed).
- The timezone sent with panel requests is the preference, else the browser's zone (`browserTimezone()`).

#### Choices made where the spec / contracts are silent — open points for the owner
1. **Search is on the home page only** (client-side, substring of the title, any case, over the list already
   loaded); `07` §2 also draws a search box in the sidebar — not built.
2. **Trash is a state of the home page**, not a route (button "Trash", editor+). Deleted dashboards still open for
   editors at `/d/{id}` with a warning banner and "Restore".
3. **Breadcrumb is `Folder / Title`, the folder is text** (there is no folder page to link to).
4. **Sidebar tree**: folders are collapsed except the one holding the open dashboard; hidden entirely when the
   sidebar shows icons only. Collapsed state (sidebar and home) is kept in memory only.
5. **Numbers without a `format`** go through `Intl.NumberFormat` with the language's grouping and up to 20 fraction
   digits — so an integer column holding years shows `2,026`. An author avoids it with a `string` column; a
   `grouping: false` option would be a schema addition. `format` on a non-numeric column is ignored. Booleans show
   `true` / `false`. Numeric columns are right-aligned unless `align` says otherwise.
6. **`datetime` cells** use `dateStyle: medium` + `timeStyle: medium` (with seconds) in the preference timezone;
   `date` cells are calendar dates and are never shifted. [T] in `en` and `it` with `Asia/Tokyo`.
7. **Sorting**: header click cycles ascending → descending → query order; nulls stay last both ways; texts are
   ordered by `Intl.Collator` of the UI language; sorting returns to page 1 [T].
8. **Row limit in the truncated tooltip = number of rows received** (`QueryResult` has no `limit` field; `03` §9
   says a truncated result holds the first `limit` rows) [T: 10,000].
9. **A table column that the result lacks** shows an error state in the panel ("The query result has no column …").
10. **Database messages**: shown verbatim to editor+ for `database_error`, `connection_failed`,
    `read_only_violation`; viewers get the translated kind plus "Ask an editor…" (the server's English placeholder
    text is not shown). A failed request (not a query error) shows the translated error kind in the panel.
11. **"Newer version" notice** appears when any panel response carries a higher `current_version`; "Reload" fetches
    the dashboard again and resets the view state.
12. **Move to folder** is a dialog with a native select ("No folder" = root). Folder delete refused → toast with a
    clear text ("still contains dashboards, possibly in the trash").
13. `line` / `bar` panels ignore their view options until M6: table of all result columns, page size 25, plus the
    note. Text panels scroll inside their frame when the markdown is taller than the panel.
14. The dashboard `···` menu and the home row menus use the viewport-positioned menu (it now also keeps itself
    inside the viewport: found with the 390 px screenshot).
15. About: the origin text is the README sentence; Italian translation is ours. The version line is empty until
    `/api/info` answers.
16. Tooltips (new `Tooltip` component) open on hover and keyboard focus; on touch devices by tapping the "i" (focus).
    Not verified on a real touch device.

#### Not done / not verified
- Contracts `01` / `06` / `07` and `STATUS.md` were not edited (outside the allowed edits).
- Auto-refresh, hidden-browser-tab handling, URL state, filter controls, time picker: part 2.
- The component gallery additions were compiled but not looked at in a browser (the e2e jar is a production build
  without the gallery); every new component was reviewed in the real screens instead.
- Intl output was verified on the local Chrome only (the e2e assertions tolerate the narrow no-break space of newer
  ICU data before "AM").

### Part 2
Recorded on 2026-09-19. **[T]** = asserted by an e2e test of this part (`TimeRangePickerTest`, `FilterBarTest`,
`RefreshTest`; real Chrome, PostgreSQL 17, ClickHouse 26.8), **[M]** = read on MDN that day, **[N]** = tried in Node
26 (same V8 / ICU family as Chrome) before porting, **[P]** = Playwright documentation.

#### Timezone conversion: `Intl` only, no date library (`web/.../timerange/ZonedTime.kt`, ~60 lines)
- Facts used: the `value` of `<input type="datetime-local">` is always `YYYY-MM-DDTHH:mm`, carries no zone and is
  independent of the displayed format, which follows the *browser's* locale [M]; `Intl.DateTimeFormat` accepts any
  IANA `timeZone` and `formatToParts` with `hourCycle: 'h23'` gives the wall-clock fields (midnight is `00`) [M][N].
  `Date` is used only as an epoch-milliseconds carrier (`Date.UTC`, `toISOString`), never its local-time methods.
- instant → wall clock: the fields of `formatToParts` in the zone. Wall clock → instant: the two candidate offsets
  are those of the zone one day before and one day after; a candidate is valid when converting it back gives the
  same wall clock. **Rule at offset changes = `java.time` / Temporal `compatible`**: a repeated time is the first
  occurrence, a skipped time moves forward by the gap.
- [T] with preference zone ≠ emulated browser zone (`Asia/Tokyo` vs `America/New_York`, `Europe/Rome` vs
  `America/Los_Angeles`): Rome 2026-03-29 01:30 → 00:30Z, 03:30 → 01:30Z, skipped 02:30 → 01:30Z and shown as 03:30
  afterwards; 2026-10-25 repeated 02:30 → 00:30Z (first), 03:00 → 02:00Z; a link with the second 02:30 (01:30Z) shows
  02:30; "Set end time to now" with a fixed clock 10:15:30Z → `12:15`; footer `(GMT+02:00) Europe/Rome`,
  `(GMT+09:00) Asia/Tokyo`; a `datetime` filter input in Tokyo. [N] also New York, Lord Howe (30 min DST), Kolkata.
- The footer offset is computed from the same function (not `timeZoneName: 'longOffset'`, whose text is localized).
- Assumption, not verified beyond the zones above: a zone changes its offset at most once within ±24 h of a time.

#### Time range picker — API for Explore (`ikken.web.timerange`, independent of the dashboard page)
`TimeRangePicker(range: TimeRange, defaultRange: TimeRange, timezone: String, resolved: TimeRange.Absolute?,
onChange: (TimeRange) -> Unit)`; language from `LocalMessages`; helpers `timeRangeLabel`, `formatTimeRange`,
`isRelativeRange`, `toInstant`, `toLocalDateTime`, `gmtOffset`, `RecentRanges`. Choices:
1. `Default` is highlighted whenever the range equals the document's default (also after picking the same preset).
2. Chip text: `Last 7 days` / `Ultimi 7 giorni`; one unit reads `Last month` / `Ultimo mese`; absolute ranges use
   `Intl.DateTimeFormat.formatRange` (short month, day, hour, minute; the year only when it is not the current one).
   The tooltip shows the resolved `from – to` of the latest response with seconds.
3. The custom inputs are the native `datetime-local` controls: their displayed format and calendar follow the
   browser locale, not the language preference (the rest of the UI follows the preference). They start from the
   current absolute range or the latest resolved one, minute precision (seconds of a linked range are cut on Apply).
4. `Apply` is disabled until both ends are valid and start < end (message under Start); Enter in a field applies.
5. Recently used: key `ikken.recentTimeRanges`, 5 entries, latest first, de-duplicated; applying one moves it to the
   top; per browser, shared by all dashboards and users of that browser [T].
6. Below 768 px: a native modal `<dialog>` as full-screen sheet, both panes always visible (no `Set custom` entry) [T].
7. Keyboard [T]: Enter on the chip opens with the focus on the selected option; arrows / Home / End move; Enter picks;
   Escape, picking and the sheet's close button return the focus to the chip.

#### URL format as built (`viewer/DashboardUrl.kt`) [T]
`?tab=<id>` (omitted for the first tab) · `last=7d` | `from=<ISO instant>&to=<ISO instant>` (omitted when equal to
`time.default`) · `f.<name>=<value>` repeated for multi values · **`unset=<name>`** for a filter explicitly without
value although it has a default · **`empty=<name>`** for a multi-select with nothing selected. Only what differs from
the document's defaults is written, in document order. Unknown tabs / filters, wrongly typed values and bad ranges
are ignored and leave the URL. All changes use `history.replaceState` (tabs too — conservative reading of "may
push"); a query string that arrives by navigation (back / forward, sidebar link) is taken over by the state. The
deep link across login now keeps the query string. The refresh interval is **not** in the URL (not in `07` §2).

#### Filter bar
1. Select filters and `bool` inputs are chips with a list box; a search box appears from 8 options (`07` says
   "searchable"; a search over 3 options was judged noise — owner may prefer always).
2. Multi-select applies on every click (the running panel requests are abandoned); the value keeps the order of the
   options so the same selection is the same URL. `Clear` = empty list for multi, unset for single.
3. **Disappeared option rule**: a value *the viewer chose* (or a link carries) that is not among the loaded options
   is dropped — single: back to the filter's default (unset without one); multi: the missing values are removed,
   and a selection left empty by that goes back to the default. A document default that is not among the options
   is left alone. Known limit: a valid value beyond the 1,000-row option limit would be dropped too.
4. Option queries re-run when the time range, the timezone or the value of any *earlier* filter changes, whether
   or not the SQL uses them (optimisation skipped); not on refresh ticks. When an earlier filter is unset the
   server answers `unset_variable`: shown as "No options". Panels may run once with the stale value before the
   options arrive (no ordering between the two requests).
5. Free inputs: text field for `string` / `int` / `float` (parsed by type; a text that is not a value is marked
   `aria-invalid` and not applied), native `date` / `datetime-local` (in the preference zone). **An emptied input
   unsets the filter** — an empty string cannot be sent as a `string` value.
6. The filter row wraps from 768 px and scrolls sideways below (`07` §6 only speaks of the narrow case).

#### Refresh
- Manual button sends `refresh: true` [T: request body + `cached: false`, while a page reload inside the TTL gets
  `cached: true`]. It shows a spinner while panels load.
- Auto-refresh [T with Playwright's fake clock [P]]: fires at the interval without `refresh`; a tick that finds a
  load still running is skipped (no pile-up); while `document.visibilityState` is `hidden` [M] ticks only set a
  flag and the first `visibilitychange` back to visible refreshes once. **Verification limit**: headless Chrome
  never hides a page, so the test overrides `document.visibilityState` and dispatches `visibilitychange`; a real
  background tab was not observed. Hidden dashboard tabs are never loaded (part 1).

#### New `ui` components (all in the `/dev/components` gallery, "Dashboard controls")
`Popover(label, align, trigger, content(close))` (viewport-positioned; sheet below 768 px), `Chip`, `PopoverPanes`,
`PopoverPane`, `PopoverTitle`, `PopoverBody`, `PopoverFooter`, `OptionList(label, groups, selected, multi, search,
onPick)` with `ListOption` / `OptionSearch`, `InlineInput(label, value, kind, invalid, onCommit)`,
`InputKind.DATE_TIME`, `TextLink`, `TwoColumns`, `IconButton(variant)`, `SearchInput(autofocus)`, glyph `REFRESH`.

#### Bug found by the tests
A view-state change made right after another one was reverted: the effect that adopts an external URL ran late and
saw the URL of the previous change. Fixed by remembering the query string the page wrote itself.

#### Not done / not verified
- Contracts and `STATUS.md` not edited. The gallery section was compiled, not looked at (production e2e build).
- No Kotlin/JS unit tests exist in `web`; the conversion is covered by e2e and the Node prototype only.
- Touch devices, Safari and Firefox were not tried (`datetime-local` UI differs per browser [M]).


### Follow-up: time range picker tests

`TimeRangePickerTest` failed when run alone (`:e2e:test --rerun --tests '*TimeRangePickerTest'`). Three causes, one
in the fixture and two in the product; no assertion was changed.

1. **Fixture — a seed row exactly on a preset boundary** (`presets change the data…`, `Organic 3` instead of `2`).
   The ClickHouse seed had rows at `now() − 3 days`. A relative range ends at the request's now truncated to 10 s
   (`03` §4, `core/.../TimeRanges.kt`), so that row is inside `last=3d` for as long as the request falls into the
   10 s window of the seed: run alone, the class's first test starts the container and picks "3 days" a few seconds
   later; in a full build the container is minutes old. Host and container clocks were compared (no skew).
   Fix (`e2e/.../Databases.kt`): rows at 36 h, 48 h and 5 days — at least 12 h from the 24 h / 3 d / 7 d ranges the
   tests use, valid while the container is younger than 24 h. Counts per channel and plan are unchanged.
2. **Product — the chip was replaced when the first panel response arrived** (keyboard test, `chip` "inactive" after
   Escape; seen in about 1 run of 4). `TimeRangePicker` rendered `Chip` while `resolved` was null and
   `Tooltip { Chip }` afterwards: the `<button>` was removed and recreated, the focus fell to `<body>` and an open
   popover lost its keyboard. Evidence: with `/query` delayed by 1.5 s a DOM / focus event log shows `focusout` →
   `REMOVED <button>` → `ADDED <span><button>` at the time of the response, and the test fails every time; with the
   fix it passes under the same delay. Fix: `Tooltip(text: String?)` shows nothing while the text is null
   (`ui/Tooltip.kt`) and the picker always uses it, so the elements are the same before and after.
3. **Product — Enter applied the range of the previous composition** (keyboard test, chip `^Mar 2` never found:
   the URL was `?from=<now − 60 min>&to=<now>`, the values the fields had when the pane opened). The submit handler
   of the custom pane used `start` / `end` computed during composition; an Enter that comes before the frame that
   follows the last `input` event applied the old ones. Evidence: with `requestAnimationFrame` delayed by 300 ms the
   old code fails every time with that URL, the new code applies `2026-03-01T23:00Z–05:00Z`. Fix
   (`timerange/TimeRangePicker.kt`): the handler converts the fields' current state when it runs. A person cannot
   beat a frame by hand, but a busy main thread (charts) makes the window longer.

Not looked at: other forms that submit values derived during composition instead of reading state in the handler.
