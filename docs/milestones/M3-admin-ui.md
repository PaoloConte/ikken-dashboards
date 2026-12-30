# M3 — App shell + admin UI

**Reads:** `contracts/07-ui-foundations.md` (§1, §2, §6, §7, §8), `contracts/06-http-api.md` (§1, §3 users / me /
tokens / connections rows, §5), `contracts/01-domain-model.md` §3, `contracts/03-query-semantics.md` §5 + §5.1,
`contracts/00-architecture.md` §2 + §6, the Findings of `milestones/M1-store-auth.md` and `M2-query-backend.md`
(established conventions), and the existing `web/` and `e2e/` code.

## Goal
The first real UI: the app shell and component layer of contract `07`, and every account / admin screen on top of the
APIs of M1 and M2. After this milestone an admin can run the product from the browser up to "connections configured".

## Scope

### `web` foundations
- Design tokens as CSS variables mapped into the Tailwind v4 theme (surfaces, text tiers, borders, radius scale,
  semantic success / danger / warning); `light`, `dark`, `system` themes; preference applied live, mirrored in
  `localStorage` for first paint and for the login / setup pages. No raw color values in components.
- Inter bundled (OFL, no CDN); system monospace stack.
- Own component layer — the only place that touches Compose HTML primitives with styling: button (primary / secondary /
  danger / ghost), text input, select, checkbox / switch, field with label + hint + error, dialog (confirm and form),
  dropdown menu, table, badge, banner / inline alert, toast, empty state, skeleton, icon set (inline SVG), page header.
  Keyboard reachable, visible focus ring, labels bound to inputs (accessibility baseline `07` §8).
- Router for `/`, `/login`, `/setup`, `/admin/users`, `/admin/connections`, `/account/preferences`,
  `/account/tokens`, `/account/password`; unknown paths → not-found page; role guards (viewers / editors never see or
  reach admin routes; viewers do not see tokens).
- App shell of `07` §2: sidebar (product name, Dashboards section with an empty state for now, Explore entry shown to
  editor+ but disabled until its milestone, Admin section for admins), user menu at the bottom, collapsed-to-icons
  state, drawer below 768 px. Fully responsive per `07` §6 (admin tables become stacked cards on narrow screens).
- All strings in the `en` / `it` catalogs; API error **kinds** translated in `web`; field validation errors shown on
  their fields using the `errors[{path,message}]` of the API.

### Screens
- **Users** (admin): list (name, email, role, status, created), create, edit (name, role, enable / disable), reset
  password, per-user API tokens (name, prefix, last used, revoke) and "log out everywhere". The last-admin rule's
  refusal is shown as a clear message.
- **Connections** (admin): list (name, type, host, database), create / edit form per type (ClickHouse, PostgreSQL)
  with TLS options (`system` / `custom_ca` with PEM textarea / `none` flagged as insecure); password is write-only
  (empty on edit = keep). **Test connection** button → server version or the error. A write-capable user is refused:
  show the explanation and the read-only-user SQL in a copyable block. Delete with confirmation.
- ClickHouse degraded guards (`03` §5, owner decision: accept): extend `ConnectionReport` with a flag (and the
  constraint SQL) set by the ClickHouse datasource when the user's profile prevents per-query limits; the form and the
  list show a warning with the SQL. Covered by a Testcontainers test.
- **Account**: preferences (timezone with IANA list + browser default, language, theme — applied immediately), change
  password (then back to login, since all sessions end), API tokens (editor+: create with optional expiry, clear token
  shown once in a copyable dialog, list, revoke).

### `server`
Only what the screens need and M1 / M2 did not provide (e.g. the report flag above). The Ktor default `400` that echoes
a parser message for malformed headers must be replaced by the standard error body (contract `06` §5).

### `e2e`
Playwright tests for: admin creates an editor and a viewer; role-based navigation (viewer sees no admin / tokens);
editor creates and revokes a token; preferences change theme and language live and persist after reload; change
password ends the session; last admin cannot be demoted; connections against real PostgreSQL and ClickHouse
containers (Testcontainers): refused write-capable user shows the SQL, read-only user saves, test connection shows the
version, edit keeps the password, delete; a narrow viewport shows the drawer. Docker needs the `DOCKER_CONFIG`
workaround of `STATUS.md`.

## Out of scope
Dashboards, Explore, MCP, dashboards home content, charts.

## Verification
`./gradlew build` green including `e2e`; screenshots of every screen in light and dark, desktop and 390 px wide, saved
under the session scratchpad for the reviewer.

## Findings

### Part 1
Foundations, app shell, Account screens, server `400` fix. Recorded on 2026-09-19.

#### Verified facts
- **Ktor default `400`**: `ContentNegotiation` parses the request's `Accept` header *while responding*
  (`parseAcceptHeader`, read in the 3.5.1 sources). With `Accept: garbage` it threw `BadRequestException` also inside
  our `StatusPages` handler, so the engine answered its default body (`Illegal Accept header format: …`). Error
  bodies are now serialized in `respondError` as `TextContent`, which `ContentNegotiation` skips. Side effects,
  checked with curl on the fat jar: error responses no longer depend on `Accept` / `Accept-Charset` at all (before:
  `Accept-Charset: ;;` → empty `500`, `Accept: text/html` → empty `406` instead of the real error).
- Still Ktor defaults, outside the application pipeline (Netty rejects them before routing): e.g.
  `Content-Length: x` → `400` with a plain-text parser message. Not changed.
- Inter comes from the npm package `@fontsource-variable/inter` 5.3.0 (OFL-1.1); webpack 5 emits the `woff2` files
  referenced by its CSS without extra configuration; they are served from the jar (`font/woff2`).
- Tailwind 4.3.3: `@theme { --color-*: initial }` + `@theme inline { --color-x: var(--x) }` (official docs), variants
  `pointer-coarse:`, `backdrop:` and the utility `wrap-anywhere` exist in the installed version.
- Compose HTML 1.12.0 has no `value` for `<select>`: the property is set in a `DisposableEffect` after the options.
  `<dialog>` has no builder: `ElementBuilder.createBuilder("dialog")`. SVG needs the `html-svg` artifact (experimental
  opt-in, confined to `ui/Icon.kt`).
- `e2e`: the fat jar was not an input of the `test` task, so a change in `web` alone left the browser tests
  "up to date" (observed). `inputs.file(fatJar)` added.

#### Choices made where the spec / contracts are silent — open points for the owner
1. **Field validation messages are the server's English texts** (`errors[].message`, e.g. "must be at least 10
   characters"), shown verbatim (first letter capitalised) also in the Italian UI: the API carries no error codes to
   translate. Translating them needs a code per validation error in `06` §5.
2. **Third text tier is 60 %, not ≈55 %**: at 55 % the light theme misses WCAG AA (≈4.1:1); 60 % gives ≈4.7:1. The
   36 % tier is used only for placeholders and disabled entries.
3. **Routes a role may not reach show the not-found page** (same as unknown paths), not a "forbidden" page.
4. **Theme `system`** is resolved in JS to `data-theme=light|dark` on `<html>` (live on OS change); `localStorage`
   key `ikken.theme` holds `light` / `dark`, absent = system. The logged-in user's preference overwrites the mirror;
   logging out keeps it. Sidebar collapsed state: `localStorage` `ikken.sidebar.collapsed`, per browser, not a user
   preference.
5. **Preferences are saved on every change** (no Save button), with a toast. A null theme is shown as "System";
   choosing "System" stores `system`. "Browser default" for language / time zone stores null. The time zone list is
   the browser's `Intl.supportedValuesOf('timeZone')`; the server validates against the JVM's list, a mismatch would
   show the server's error on the field.
6. **Token expiry** is a date; the token expires at 23:59:59 of that day **in the browser's time zone** (not the
   preference time zone). The token list shows the stored `prefix` without the `ikk_` marker.
7. **Dates** use `Intl` with the UI language tag (`en` → US style "Sep 19, 2026", also for an `en-GB` browser) and the
   preference time zone.
8. Change password has no "confirm new password" field (the API has none; not in the spec).
9. The component gallery `/dev/components` is reachable by every logged-in user (not linked); its sample texts are
   literals, not catalog entries. Remove or gate it before a release?
10. Narrow screens get a thin top bar (menu button + product name) although `07` §2 says "no global top bar": the
    drawer needs a trigger. The drawer and the dialogs are native `<dialog>` elements (focus trap, Escape, inert page).
11. After login the user always lands on `/`, not on the deep link that redirected to `/login`.
12. Product mark = first letter of the name in a primary-coloured square (placeholder, `07` §9.2).
13. The existing e2e test logged out through the only button of the old home page; it now uses the user menu.
14. `kotlin-js-store/yarn.lock` was regenerated (`kotlinUpgradeYarnLock`) for the new npm dependency.

#### Not done in part 1
Users and Connections screens (routes and sidebar entries point to a placeholder page), `ConnectionReport` flag,
their e2e tests. Touch targets ≥ 40 px use `pointer-coarse:`; not verified on a real touch device.

### Part 2
Users and Connections screens, degraded-guards flag, their e2e tests. Recorded on 2026-09-19.

#### Verified facts
- **ClickHouse 26.8, constraint SQL** (tried in a container, then fixed by the Testcontainers test): for a user whose
  profile is `readonly = 1`, `ALTER USER u MODIFY SETTINGS max_execution_time CHANGEABLE_IN_READONLY, …` (no value)
  makes `system.settings.readonly = 0` for those settings, **keeps the user's other settings** (`readonly = 1`,
  `max_threads = 3` stayed) and also works when `readonly = 1` comes from a settings profile. After it, `test()` no
  longer flags the user and the server-side guards apply (UTC session, `Timeout` at the limit). Not tried on older
  ClickHouse versions (`MODIFY SETTINGS` is recent syntax).
- **The flag**: `ConnectionReport.degraded_guards` + `guard_limits_sql`. The datasource flags a user when `system.settings`
  says it may not change at least one of the six limit settings it sends; the SQL lists exactly those settings. Plain
  `readonly = 1` → flagged; `readonly = 1` with constraints, `readonly = 2`, SELECT-only and the write-capable admin →
  not flagged (`ConnectionTest`).
- The Flyway ↔ Exposed sync test stays green with `V3` (`ALTER TABLE connections ADD COLUMN guard_limits_sql TEXT`).
- Compose HTML inserts a dialog opened from inside another dialog *before* it in the DOM (seen in the e2e test); the
  browser's top layer still stacks them by `showModal()` order, so the screen is right. Tests address dialogs by name.

#### How the degraded state reaches the list
Saving always runs `test()`, so the `guard_limits_sql` of that report is **stored with the connection** (nullable
column; `NULL` = guards complete; the flag is "SQL present") and returned to admins in `ConnectionDto`. The list never
re-tests connections. Consequence: the stored state is as old as the last save — after applying the SQL the warning
stays until the connection is saved again (the warning text says so; covered by the e2e test).

#### Additions to the API (contract `06` / `04` must be updated by the owner — not edited here)
1. `GET /api/connections/types` (admin) → `[{ type, default_port, default_tls_port, uses_endpoint }]` from the registered
   factories' `settingsSchema()` (M2 open point A.8). Type display names are product names held in `web`.
2. `POST /api/connections/test`: `password` is optional and `connection_id` was added — a null password tests with the
   stored secret of that connection (otherwise "Test connection" could not work on the edit form without retyping the
   password). Same exposure as the existing `PUT` with a null password.
3. `ConnectionReport.degraded_guards`, `guard_limits_sql`; `ConnectionDto.guard_limits_sql` (admins only).
4. `ApiResult.Failure` in `web` now keeps the server's `message`; it is shown verbatim only for `connection_failed`,
   `database_error` and `read_only_violation` (`07` §7), under the translated kind.

#### Choices made where the spec / contracts are silent — open points for the owner
1. **The connection form is a page state, not a route**: `/admin/connections` shows the list or the form; the form has
   no URL of its own (the spec's route list has none), so browser Back leaves the screen and a reload returns to the
   list. After a successful save the page returns to the list, which is where the degraded warning is then shown.
2. **Degraded warning in the list** = a badge on the row plus one warning banner with the SQL per degraded
   connection above the table. Fine for a few; many degraded connections would need a collapsed form.
3. **Users: enable / disable is the switch of the Edit dialog** (one `PUT` with name, role, disabled), not a separate
   action. Row actions sit in a "⋯" menu (Edit, Reset password, API tokens, Log out everywhere). Users cannot be
   deleted (no API, M1). The admin's own row is marked "You"; nothing stops an admin from disabling or demoting
   themselves when another admin exists (the server allows it).
4. **Per-user tokens** show name, prefix, last used (the spec's list); revoke asks for confirmation like the owner's
   own page. Reset password has no "confirm" field (same as part 1, point 8).
5. **Port**: prefilled with the type's default; it follows the type and the TLS switch only while it still equals the
   previous default. A non-numeric port is sent as `0`, so the server's range error lands on the field.
6. **TLS choices that are not visible are not sent**: TLS off → default `tls` object; a CA text typed and then hidden
   by choosing another verify mode is dropped. (`core` validates `ca_certificate` even when TLS is off; without this a
   hidden error blocked the save — found with the screenshots.)
7. The result of "Test connection" stays on screen until the next test or save, also if fields are edited meanwhile.
8. Connection deletion is immediate after the confirmation dialog; the "referencing dashboards" answer of `06` is
   still `TODO(M4)` in the route.
9. `DataTable` cards (narrow screens) now carry their actions in the top right corner instead of a footer row, and are
   `role=list` / `listitem`; this also changed the part 1 tokens page (checked with a screenshot). `DropdownMenu` got
   a viewport-positioned placement for menus inside tables (the table wrapper clips overflow); it closes on scroll and
   resize.
10. `PlaceholderPage` and its two catalog entries were removed (no longer used).
11. e2e database fixtures run SQL through `psql` / `clickhouse-client` inside the containers (no JDBC driver in `e2e`);
    images `postgres:17` and `clickhouse/clickhouse-server:26.8` as in the datasource modules.

#### Not done / not verified
- Contracts `04` / `06` and `STATUS.md` were not updated (outside the allowed edits of this part).
- Not verified on a real touch device; ClickHouse versions other than 26.8; the Italian texts were checked on two
  screens only (new connection, new user).

