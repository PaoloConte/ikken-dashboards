# 07 — UI foundations

**Status:** draft for owner review (2026-09-19). *Proposed* = not yet confirmed by the owner. Decided inputs:
requirements (Basedash-like UI, New Relic-like time picker, light + dark), ADR 0012, 0014; owner answers (fully
responsive; English + Italian; kiosk mode later).

Reference study: Basedash's logged-in app could not be observed; findings come from the HTML product mock-ups on its
public site, docs text and changelog. We take its **visual character**, not its information architecture (Basedash is
chat-first and edit-heavy; Ikken's MVP is view-mostly). Not observable there and therefore designed by us: tooltips,
panel loading/error states, collapsed sidebar, user/theme controls, SQL editor layout.

## 1. Visual language

- Near-monochrome chrome: neutral surfaces, hairline borders (1px, low-contrast), almost no shadows. One brand accent
  (`--accent`, a dark teal — owner decision 2026-09-20) carries the logo and the few things the eye should land on:
  the primary button, a selected option, a checked box or toggle, the focus ring. Everything else in the chrome is
  neutral, and **beyond the accent, color is reserved for data and semantic states** (success, danger, warning).
  Values: `#0c759e` with white on it in light; `#2a9fd0` with near-black on it in dark, because the light value
  reaches only 3.6:1 against the dark surface. The inverted neutral card (`--inverted`: black in light / white in
  dark) stays for what floats above everything, i.e. tooltips.
- Typeface: Inter for UI, a system monospace stack for SQL, identifiers and the row-index column (*Proposed*; Inter is
  OFL-licensed and is bundled, not loaded from a CDN — self-hosted installs may be offline).
- Weights: 400 body, 500 titles/active states, 600 large numbers. Text hierarchy through opacity tiers of one text
  color (≈100 / 72 / 55 / 36 %).
- Radius scale: 5 (badges) · 8 (buttons, chips, nav items) · 10 (inputs, panels) · 14 (large containers).
- Density: 12px grid gap, 12px panel padding, 20–24px page padding; compact controls (~30px high).
- Scrollbars (owner decision 2026-09-20): a 4px rounded thumb in one color, in a 10px band that stays easy to grab,
  tinted from the text color like the hairlines, no track behind it, and nothing drawn until the pointer is over the
  region that scrolls — the platform ones are heavy and, where the system asks for them always, permanently on
  screen. The thumb fades in and out over 200ms and does not change color under the pointer, so crossing one quickly
  does not flicker. The end a row that scrolls sideways (the tab strip) can still be scrolled towards fades out over
  28px, so an entry cut off by the edge reads as "there is more" rather than as a clipped word; **neither end fades
  when there is nothing more that way, and neither does a row with nothing to scroll at all** (owner, 2026-09-21).
  Two scroll-driven animations put the fade on and nothing declares it, so a row with no timeline to drive them is
  drawn whole. A row that stops overflowing needs saying twice: Chrome holds whatever the animations last computed
  rather than dropping back, so the row carries `data-scrollable` while it has more than it can show — measured
  with a `ResizeObserver` — and without it the stylesheet takes the animations away.
- All colors are CSS variables (design tokens) mapped into Tailwind v4's theme; components never use raw color values.
  Dynamic values (grid placement, series colors) are inline styles (contract `00` §6).

### Themes
`light`, `dark`, `system` (default). Dark = near-black neutral surfaces with off-white text, not inverted light.
Preference is stored per user (`06` preferences) and mirrored in `localStorage` so the login/setup pages and first
paint use it. Charts re-theme live when the theme changes.

### Data palette
Named categorical colors referenced by documents (`02` §5.1): `blue, orange, green, pink, purple, yellow, red, teal`
(*Proposed* names). Exact values were fixed in M6 as `--data-*` tokens with their measured contrast ratios
(`milestones/M6-charts.md`): every colour reaches ≥ 3:1 against its panel surface in both themes; light "yellow" is
a dark gold because a true yellow cannot reach 3:1 on white. Series
without an explicit mapping take palette colors in a stable order. Semantic green/red are used for positive/negative
deltas in tables.

## 2. App shell

```
┌──────────────┬──────────────────────────────────────────────────────────┐
│ Ikken        │ Folder / Dashboard title  ···    [width] [time] [refresh] │  page header (thin bar)
│              ├──────────────────────────────────────────────────────────┤
│ Dashboards   │ (tabs as pills)                                           │
│ Logs         │ (filter bar: "Label: value ▾" chips / inputs)             │
│ Explore  (E) │ ┌────────┐┌────────┐┌────────────────┐                    │
│ Admin    (A) │ │ panel  ││ panel  ││ panel          │   12-column grid   │
│              │ └────────┘└────────┘└────────────────┘                    │
│ ──────────── │                                                           │
│ user menu    │                                                           │
└──────────────┴──────────────────────────────────────────────────────────┘
```

- Left sidebar, no global top bar (narrow screens get a thin bar with the drawer button). Contents: product name,
  **Dashboards**, **Logs** (every role — ADR 0025), **Explore** (editor+),
  **Admin** (admin: Users, Connections, Sources). One entry per destination and nothing under them: the sidebar
  named every folder and dashboard until the owner asked for it to stop (2026-09-21), because the home page behind
  the **Dashboards** entry already lists them all, with folders, recently viewed and the row menus. Active
  item = faint neutral fill, no accent bar. Collapsible to icons (*Proposed*).
- **Dashboard search** (owner, 2026-12-10; supersedes "search lives on the home page only", 2026-09-20): under the
  product name, outside the scroll, a button drawn as a search field ("Search dashboards", `⌘K` on Apple devices,
  `Ctrl+K` elsewhere, not shown on a touch screen); a magnifier alone with the sidebar as icons. It, and the shortcut
  from any page, open a dialog: a field (ARIA combobox) over a list. Empty field: the recently viewed dashboards.
  Typed: dashboards whose title contains the text, case ignored, those starting with it
  first, each group by title; the folder beside the title. Then (owner, 2026-12-10) the tabs whose title contains it,
  as "Dashboard › Tab", opening the dashboard on that tab — only of dashboards with two tabs or more, since a single
  tab is not shown and is often "Main"; starting with it first, then by dashboard title and the document's order.
  On the dashboard being read, a result keeps its time range and filters and changes only the tab. Arrows move, Enter opens (the first at the start), a click
  opens, a modified click opens another tab; Escape or the backdrop closes; the shortcut again closes it. Opening it
  reloads the catalog, so dashboards made since (often through MCP) are found. It is the only dashboard search: the
  home page's own search box was removed as redundant with it (owner, 2026-12-15).
- **Favorites under the navigation** (owner, 2026-12-04): the user's favorite dashboards, by title, a list of its own
  (`nav` "Favorites") that scrolls together with the navigation above the user menu (owner, 2026-12-08: a list
  scrolling by itself inside a scrolling column gave two scrollbars on a phone). Not shown with the sidebar as icons alone, nor while there
  are no favorites; in the drawer below 768 px like the rest of the sidebar. The dashboard being read is the active row.
- User menu at the sidebar bottom: display name, Preferences (timezone, language, theme), API tokens (editor+),
  Change password, Log out.
- Admin screens are plain pages (list + form), not command-palette modals.
- **An update behind an open page** (owner, 2026-09-23): the bundle knows the release it was built from, and every
  API answer names the server's (`06` §1). Once they differ the page says, where the toasts are and until it is
  reloaded, "Ikken has been updated" with **Reload** — never a reload of its own, which would lose unsaved work; a page
  holding some asks before it is left, as on any reload. The fingerprinted bundle and the `no-cache` page make the
  reload fetch the new release. Nothing is asked of the server for it: an idle page learns at its next request.
- What a row of a list carries beside its name — a badge, a warning — stays on that name's line: the cell does not
  wrap, so one mark cannot make every row two lines tall while the columns beside it have room to spare (owner,
  2026-09-22). A **warning** there is one mark in the warning colour with the reason in its tooltip, not a badge of
  text: a connection whose user can write, or whose query limits the server refuses, is said in full by the banner
  above the list, and the row only has to point at it.
- Logo (owner decision 2026-09-20): a lowercase "i" drawn as the tallest bar of a three-bar chart, its dot a data
  point; side bars at 35% opacity. Drawn in the accent color in both themes, whatever the text around it. Shown left
  of the name in the sidebar, on standalone pages (login, setup) and in About; alone when the sidebar is collapsed.
  Favicon: `favicon.svg`, same shapes and colors, follows `prefers-color-scheme`.
- The dashboard `···` menu (editor+): Edit YAML, Version history, **Rename…**, Move to folder, Delete. It sits after the header's
  Edit and Edit with AI buttons, which are icon-only at every width so the header keeps room for the controls on its
  right (owner decision 2026-09-20). Viewers see no editing affordances at all.
- Routes (*Proposed*): `/d/{dashboardId}`, `/explore`, `/logs`, `/admin/users`, `/admin/connections`,
  `/admin/sources`, `/login`, `/setup`.
  `/admin/connections?edit=<connectionId>` and `/admin/sources?edit=<sourceId>` (or `?edit=new`) are the forms of those
  pages, each a history entry of its own: back returns to the list, a reload opens the same form (owner, 2026-12-11).
  Dashboard view state lives in the URL so it can be shared and survives reload:
  `?tab=…&last=7d` or `&from=…&to=…`, filters as `f.<name>=value` (repeated for lists), `unset=<name>` for a filter
  explicitly without a value, `empty=<name>` for a multi-select with nothing selected. Only what differs from the
  document defaults is written; invalid parts are dropped; changes use `history.replaceState` (as built in M5).

## 3. Dashboard page

Moved to contract 11 on 2026-11-17: §3 is its §1, §3a its §1a. References to "contract 07 §3" and "§3a" in code and
older notes mean those.

## 4. Time range picker (New Relic-like, from the owner's screenshot)

- Trigger: chip showing the current range (`Last 7 days` or `Sep 12, 10:16 – Sep 19, 10:16`).
- Popover, left column "Relative range": `Default` (= the document's `time.default`), then grouped presets
  5 / 30 / 60 minutes · 3 / 6 / 12 / 24 hours · 3 / 7 days · 1 / 3 / 6 months, then `Set custom`.
- `Set custom` opens the right pane: from – to date-time inputs, `Set end time to now`, `Apply`; below, "Recently
  used" custom ranges (*Proposed*: last 5, stored per browser in `localStorage`).
- Footer: current timezone `(GMT+02:00) Europe/Rome` + `Change settings` → Preferences. Timezone preference defaults
  to the browser's zone; it drives the picker, axis/table date rendering and `{{timezone}}` (`03` §4).
- Relative ranges stay relative (re-resolved on every refresh); custom ranges are absolute.
- The same component is used in Explore.

## 5. Explore, Logs and Alerts pages

Moved to contract 12 on 2026-11-17: §5 (Explore) is its §1, §5a (Logs) its §2, §5b (Admin → Sources) its §2a,
§5c (Alerts) its §3. References to "contract 07 §5", "§5a", "§5b" and "§5c" in code and older notes mean those.

## 6. Responsive behaviour (owner decision: fully responsive)

- ≥ 1024px: layout above; the sidebar collapse button, the dashboard full-width toggle and a column of filters
  (contract 11 §1) are shown only here, being the only widths where any of them has room to act. 768–1023px: sidebar collapsed
  to icons, and the filters back over the panels whatever the dashboard says.
- < 768px: sidebar becomes a drawer; header controls wrap; filter bar scrolls horizontally; panels stack in one column
  in `(y, x)` order keeping their pixel height; tables scroll horizontally inside the panel; the time picker becomes a
  full-screen sheet with the two panes stacked.
- Admin: tables become stacked cards. Explore: schema browser becomes a drawer, editor above results, and the chart
  settings, when they are open, go under the chart rather than beside it (contract 12 §1: below 1200 px they start closed). Logs:
  the rows of controls wrap, the row detail becomes a sheet, and below 768 px the page scrolls as a whole.
- A page header's actions wrap onto lines of their own rather than run past the edge of the page (owner, 2026-11-04,
  of "New dashboard" cut in half on a phone); from 768 px they sit on one line at the end, as before. On the home
  page the two that make something are the noun alone beside the plus — **Folder**, **Dashboard** — the plus saying
  "new": three buttons spelling it out are wider than a phone. The row menu of a folder, which has room, still says
  "New dashboard".
- Touch: targets ≥ 40px on touch devices. A chart's tooltip is shown by **a finger held still on the chart for
  0.4 s** (owner, 2026-12-05: shown on a tap it stayed, as no pointer leaves a touch screen, and came up under a
  finger that only scrolled the page): it then follows the finger across the chart and goes when the finger is
  lifted or the page starts to scroll. A tap and a scroll show nothing; a tap still clicks what a click does.
  A popover or sheet that opens takes no focus on a touch device (`pointer: coarse`): a text field focused from
  code opens no keyboard there, and Safari on iOS 26 then scrolls the page instead of the list under the finger
  (2026-12-15, a filter's list that would not scroll on iPhone and iPad). With a mouse or a keyboard the focus goes
  in as before.

## 7. Languages (owner decision: English + Italian)

- Every UI string comes from a message catalog in `web` (no literals in components). Languages: `en`, `it`; per-user
  `language` preference (added to `06` preferences), default from the browser, fallback `en`.
- Numbers, currencies and dates are formatted with the browser `Intl` APIs using the user's language and timezone.
- The server returns error **kinds**; `web` owns the translated messages. Database error messages are shown verbatim.
- Dashboard content (titles, labels) is not translated.

## 8. Accessibility baseline (*Proposed*)

Keyboard reachable controls with visible focus ring, text contrast ≥ WCAG AA in both themes, `prefers-reduced-motion`
respected, charts expose their title/description to assistive tech.

Text for assistive technology only (`sr-only`) is out of the flow, so it is laid against the nearest positioned
ancestor rather than the box it is written in: it is pinned to that ancestor's origin and takes no clicks. Left where
the flow would put it, it adds that place to the scrollable area of that ancestor, and a page built to fill the
height scrolls by whatever lies below the fold of a box inside it that scrolls on its own.

Dialogs are native `<dialog>`s, so the browser gives them the focus trap, Escape and the inert page behind them. A
dialog that only informs also closes on a click outside it; **a dialog with fields in it does not** (owner) — what
is typed is kept only by its submit button, so a stray click may not throw it away. Escape and the dialog's own
Cancel and close buttons close it either way.

## 9. Open questions

1. Confirm the *Proposed* items (Inter bundled, palette names, collapsible sidebar, routes/URL state, row unit 36px,
   recently-used storage, CodeMirror 6, accessibility baseline).

Decided: the app gets an **About** entry in the user menu showing the version and the origin of the name — Ikken
(一見, "one look"), from the proverb *hyakubun wa ikken ni shikazu* (百聞は一見に如かず), "hearing it a hundred
times doesn't beat seeing it once" — in both languages. To be built with the viewer milestone (M5); same text as
`README.md`.

Decided: after login the user lands on a **dashboards home page** (folders and dashboards, "recently viewed"
tracked per user — `01` §2 DashboardView). CSV export is **later**.

Decided (owner, 2026-11-19): **favorites** (`01` §2). The home page opens with a *Favorites* section of cards, by
title, above *Recently viewed*; a favorite keeps its row in its folder, with a filled star after the title. The star
is in the row's `···` menu ("Add to favorites" / "Remove from favorites" — every role has that menu now, a viewer's
holding only this item), on each card of both sections, and in the dashboard page's header, first of its actions.
The home page's lists come from the catalog loaded at sign-in (folders, dashboards, favorites, recently viewed, asked
for at once), and opening a dashboard puts it first among the recently viewed there, so the page draws them with the
rest instead of after another request; a star shows at once and is put back, with a toast, if the server refuses.
