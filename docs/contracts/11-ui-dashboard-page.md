# 11 — UI: dashboard page

**Status:** split out of contract 07 on 2026-11-17 (it had grown past ~300 lines); the text is unchanged but for
references to sections that moved. Contract 07 keeps the foundations: visual language, app shell, time range picker,
responsive behaviour, languages and accessibility. *Proposed* means what it means
there, and its open questions (contract 07 §9) cover this text too.

## 1. Dashboard page (was contract 07 §3)

- Header: breadcrumb `Folder / Title`, then the icon-only Edit and Edit with AI buttons and the `···` menu; right
  side: full-width toggle, time range chip, refresh selector + manual refresh.
- The breadcrumb, where there is another dashboard, opens a menu of them all from its folder or its title — a small
  faint chevron after the title says so. The menu has two columns (owner, 2026-11-19), up to 520 px wide: on the left
  the groups in the home page's order — the favorites, each non-empty folder by name, then *Without folder* — each
  with its count; on the right the dashboards of the group the pointer is on (or the focus, or a click: a touch has
  no hover, and the click leaves the menu open), by title, the one being read ticked. Each is a link to its
  dashboard (owner, 2026-11-23), so it opens in another tab with a modified or middle click; a plain click goes there
  in the app. On opening, the right shows the folder of the one being read (*Without folder* when it has none). A favorite is in its folder too. The menu is as
  tall as its longest list, up to 320 px, each column scrolling beyond. Where there is no other dashboard, the
  breadcrumb is plain text with no chevron.
- Dropdown menus (this one and every other; owner, 2026-09-23) are as wide as their longest entry, from 200 px up to
  360 px (and the screen less 2 rem); a longer entry wraps and its row grows from the 30 px of one line.
- Width (owner decision 2026-09-20): the full-width toggle, an icon-only toggle button carrying `aria-pressed`, is on
  by default. Turned off, everything below the header — tabs, filter bar, notices and the grid — is centred in a
  1200 px column, so panels stay readable on a wide monitor; the header bar and its hairline stay edge to edge. One
  setting for every dashboard, stored per browser in `localStorage` (`ikken.dashboard.fullWidth`), not in the URL and
  not in the document. Shown from 1024 px only (contract 07 §6). A width change does not re-run queries, so `{{interval_seconds}}`
  keeps the bucket size of the last run until the next refresh.
- Tabs: pill buttons under the header; hidden when the document has one tab (`02`).
- Filter bar: one control per filter in document order — select chips (`Label: value ▾`, searchable list, checkboxes
  when `multi`), typed inputs for `input` filters (applied on Enter/blur), date pickers for `date`/`datetime`.
  A `multi` list's rows end with an **Only** button (owner, 2026-12-04) that selects that value alone, the list
  staying open; shown while the pointer or the keyboard focus is on the row, always on a touch screen.
- **Filter groups** (`02` §3; owner, 2026-09-23): the filters of a group sit in a box (`role="group"` named by its
  header) with a 1 px border in the group's palette colour, `rounded-field`, and its header — small, semibold, the
  colour mixed 80 % with the text colour so light palette colours still read — before its controls. Over the panels
  the header and the controls run on one line (wrapping from `md`); in a column the header sits on top and every
  control takes the box's width, like the controls outside a group. A group without filters is not drawn. While a
  filter of the group is off its default, the header has a small reset button (owner, 2026-09-23; "Reset <group> to
  the defaults") that puts every filter of the group back to its default at once — one reload, the URL losing them.
- **Where the filters sit is the dashboard's own setting** (owner, 2026-09-23, replacing the reader's preference of
  2026-09-22): `filters_position` of the document (`02` §1), the same for everyone who reads it and chosen in Dashboard
  settings (§1a): `top` (the default, over the panels), `left` or `right` — a column of 252 px beside the
  panels, every control taking its width so it reads as one list. The tabs and the notices keep the whole width
  either way: a tab changes everything below it, and a notice is about the dashboard rather than about the panels
  beside it. Only from 1024 px (contract 07 §6): narrower than that a column of its own would leave the panels nothing, so the
  filters go back over them whatever the dashboard says.
- Grid: 12 columns, 12px gap, row unit *Proposed* 36px (a panel of `h` rows is `h·36 + (h−1)·12` px high).
- Panel: hairline border, radius 10, no shadow; title top-left (muted), description as an info tooltip; content fills
  the rest. States every panel must implement:
  `loading` (skeleton, keeps previous data visible during refresh) · `ok` · `empty` ("No data") · `error` (message;
  database details for editors only — `03` §9) · `unset variable` ("Select <label>") · `connection not found` ·
  `truncated` badge with row limit tooltip. **A panel says which filters it follows** (owner, 2026-11-17: *"it's not
  clear which panels are actually filtered and which are not"*): after the title, one chip per filter whose
  placeholder its query names (`06` §4 `variables`) and that has a value now — the viewer's or the default — a
  funnel and the value (a static option's label, a date-time on the viewer's wall clock, a multi-select's first two
  values then `+n`, "None" for an empty selection), and in the tooltip "Filtered by <label>: <every value>". A
  filter with no value (an optional one on "All", an unset one) has no chip, nor has a `column` filter, which picks
  a column rather than narrowing rows; a filter named only in a view field's `{{colvar}}` is no placeholder of the
  query and has none. From three filters the panel has **one chip**, a funnel and "3 filters", whose tooltip lists "Filtered by <label>:
  <values>" one per line (owner, 2026-11-17). Below 768 px, however many they are, the chips are **one funnel** with no text, whose tooltip (on tap) lists them the same way (owner, 2026-11-17: on a phone they took too much of the title row). The chips appear with the panel's first result. The dashboard turns them off with `panel_filter_chips: false`
  (`02` §1, a switch in Dashboard settings; owner: *"in certe dashboard è intrinseco"*), for everyone who reads it. A panel with its own time range (`02` §4, owner 2026-09-24) shows a
  neutral badge right after its title with the preset's duration ("24 hours", no "Last"), whatever the picker says;
  its tooltip says the panel has its own range and gives the exact range of the last run. Beside the panel's refresh button, shown like it (hover, focus, touch),
  a "more" menu with **View query**: a dialog with the inlined SQL of `03` §9 in the read-only code editor (syntax colours of its dialect, wrapped lines)
  and a copy button, for every role, plus **Explore query** for those who may use Explore: it opens `/explore` on the
  panel's connection with that SQL as an unsaved query (handed over in memory, not in the URL); the
  menu is absent while the panel has no such SQL. On a stored version that may be shared (06 §4d: not a draft, not a
  dashboard in the trash, an old version for editors only), the menu also holds **Share link** for every role (ADR
  0034), disabled with "Loading" while the panel's query has not answered. When `/api/info` says `panel_sharing:
  false` the entry is not there at all, and a panel with nothing else in its menu has no menu (owner, 2026-11-17). It opens "Share panel": the panel is captured as it is on screen with
  modern-screenshot — without its header buttons, its tooltips and the charts' pointer line and band, scrollbars
  hidden — about 1200 px wide (at most 2× its size, at most 4096 px a side; drawn again at 1× when over 720 KiB),
  uploaded, and the dialog shows the link with a copy button and until when it works. On every version, drafts
  included, the menu also holds **Copy image** (owner, 2026-11-19), whatever `panel_sharing` says, whenever the
  browser can write a PNG to the clipboard (a secure context with `ClipboardItem`; otherwise the entry is not there):
  the same picture, with no size limit, put on the clipboard, and a toast says whether it worked. The clipboard item
  is made in the click with the picture still to come, as Safari asks. For an **editor**, on the current version of a dashboard that is
  not in the trash, the same menu also holds the editing entries of ADR 0022 — Edit, Position and size…, Duplicate,
  Move to tab, Delete — **whether or not edit mode is on** (owner, 2026-09-22), and using one of them turns edit mode
  on along with what it does: they all change the dashboard, which is what edit mode is for. In edit mode the menu's
  button stays visible on every panel (owner, 2026-09-21): laying a dashboard out is a matter of those menus, so it
  is not hunted for panel by panel. Outside it the button is reached on hover, focus or touch, like the refresh
  button beside it, whatever the menu holds.
- **Maximize** (owner, 2026-11-25): outside edit mode every panel's menu starts with **Maximize**. The panel then
  takes the grid's place — the header, tabs, filters (on top or beside) and notices stay — as tall as what is left
  of the page (at least 320 px), so the page does not scroll. It keeps the result it had, drawn at its new size: no
  query runs (a later run of the tab asks for its buckets at the width it has then, as after the full-width toggle;
  the panels not drawn ask at the width they last had). The way back is **Restore size**, a button in its header kept
  in sight and the entry replacing Maximize in its menu, and Escape — unless a menu or a dialog is open or the focus
  is in a field. Page state only, not in the URL: a reload, another tab or edit mode draws the grid again.
- Charts (ECharts, behind the `Chart` composable): horizontal gridlines only, no axis lines, muted tick labels, lines
  ~1.5px, optional soft area fill, stacked bars with square corners; legend with round markers at the position from
  the document — our own HTML; entries are toggle buttons that select series: the first click shows one alone, an Alt-click (Option on a Mac) hides one alone (owner, 2026-10-28), further clicks add / remove, none shown or none hidden = all (per panel, reset on reload); hovering or focusing an entry shows a tooltip with what a click does there — "Click: show only this" with "Alt-click: hide only this" (Option on Apple devices) while all are drawn, then "show this too", "hide this" or "show all again" (owner, 2026-10-28); tooltip = our styled card listing all series at the hovered x, values formatted per `02` §5.5;
  compact axis numbers (12.4K, 4.4M); dates in the viewer's timezone and locale.
- **Two axes and mixed series** (`02` §5.1; owner, 2026-12-04): bars are drawn under lines. A y axis is drawn while
  one of its series is, so hiding every series of the right axis in the legend takes the axis away too. The
  gridlines are the left axis's, and the right axis's ticks fall on them (ECharts `alignTicks`): two grids out of
  step would make neither readable. What is on the right is marked, as other tools leave it to colour alone: an
  arrow `→` after the series's name in the legend and in the tooltip (words for a screen reader: "on the right
  axis"); the captions of the two axes stand above the plot at its two ends, and the caption of an axis that measures
  a single series has a dot of that series's colour before it — a dot rather than coloured text, which would not
  reach the contrast small text needs. The tooltip lists the left axis's series, then the right one's, each value in
  the format of its own axis.
- **A series column over several y columns** (`02` §5.1; owner, 2026-12-16): one legend entry per value of the
  series column, marked `→` only when all its series are on the right. The tooltip groups by value, in the legend's
  order: a line with the value and its colour, then one line per y column in the order of `y`, its name (`02` §5.1),
  `→` when it is on the right, and its value in its own axis's format. An axis caption has no dot: a value's colour
  is the same on both axes, so it would not say which axis is which.
- **A time axis spans the range** (owner, 2026-10-14: a chart with few points was drawn over less time than the
  others): when the query names both `{{from}}` and `{{to}}` (`06` §4 `uses_time_range`), its time axis runs from
  `from` to `to` — on a calendar axis, the dates they touch in the viewer's zone, `to` excluded — **widened to any
  point outside them**, so nothing is left out; on the dashboard, in the workbench's preview and in Explore, each
  with the range it ran with (a panel's own included). A query that does not name the range keeps an axis from its
  first to its last point, bars half a step wider on each side, as data that are not of the range would otherwise be
  squeezed into a corner of it.
- **A time axis across a change of the clocks** (owner, 2026-10-25): ECharts knows UTC and the browser's zone only,
  so a chart moves instants by **one** offset of the viewer's zone — the one in force at the end of its axis — and
  runs in UTC; ticks fall on that zone's midnights and hours. Each point's own wall clock would run back an hour at
  a fall-back and skip one in spring, putting points out of order and an axis an hour short. With one offset the
  points stay in order and spaced by the time between them; on the far side of a change the ticks sit an hour off
  the round time. Where the axis holds a change: tick labels and the tooltip's times on another offset than the
  axis's start carry the zone's short name as the browser writes it (`CET`, `GMT+1`); a faint dashed line marks
  each change, and with the pointer on it says what it was — "Clocks went back 1 hour (GMT+2 → GMT+1)". The
  shared crosshair passes an instant between charts, as each has its own offset. A calendar axis holds dates and
  is not affected.
- **Drag to zoom** (owner, 2026-09-23): on the dashboard — viewing or in edit mode — dragging across a chart whose x
  axis is time sets the dashboard's range to what the drag covers, as the logs histogram does (contract 12 §2), with the same
  gesture: a band over the plot while dragging, Escape to cancel, a drag under 8 px changes nothing. Every time-axis
  chart takes it, whether or not its own query uses the range (as Grafana does). The range is where the pointer was,
  clamped to the axis and widened to whole seconds — to whole days, from midnight in the viewer's zone, on a calendar
  axis — and not snapped to the points, since what a point stands for (a bucket's start, a moment) is the query's.
  Always absolute, so the address stays shareable, and a **new history entry**: back returns to the range before,
  while every other change of the view state keeps replacing the address. Mouse and pen only: a finger scrolls the
  page. The cursor says the plot can be dragged and the tooltip card ends with what dragging does. Not in the panel
  workbench's preview or in Explore, whose ranges are their own; not on a category axis; not on a panel with its own
  time range, which the dashboard's range does not reach.
- **Shared crosshair** (owner, 2026-09-24): on the dashboard grid, the time the axis pointer of one time-axis chart
  is on (the value ECharts snaps it to) is marked on every other time-axis chart of the tab by a 1 px line in the
  pointer's colour, down the plot area, where that time is on its axis (a panel with its own range included); no
  tooltip there. Gone when the pointer leaves. Not in the workbench preview or in Explore.
- **Events** (`Events`, contract 02 §5.2c; owner, 2026-12-02): a scatter series per lane on a category y axis that
  names the lanes, each event an upright mark 2 px wide (1 px is drawn across two wherever its place is not a whole
  pixel) and 70% of its lane high, in the lane's colour. The time axis, drag to zoom and the shared crosshair are a
  chart's; the crosshair is where the pointer is, not snapped to an event. The card of a hovered mark says its time to
  the second and its lane, how many events a click there lands on when more than one, and "Click to open it.". **A
  click** lands on the events of the lane under the pointer within 3 px of it — the canvas is asked where the pointer
  was, not which mark was hit, as marks share pixels — and on every event whose mark touches theirs in an unbroken run
  (places 3 px apart at most, which leaves less than a pixel between two marks): a block reads as one thing, and the
  card of a hovered mark counts all of it (owner, 2026-12-02). One event opens the row detail of contract 12 §1 over
  the end edge of the window, titled *Event*; several open a list of their times where the pointer was (12 at most,
  from the first under the pointer, then "N more: narrow the range to tell them apart."), and the one chosen opens.
  The detail shows the row's own columns at once; where the view names a `source` it asks `POST /api/logs/row-keys`
  once per source and set of columns and then reads the whole row — three bars pulse under those meanwhile — or says
  which columns the `SELECT` lacks (contract 08 §3e). A lookup that fails says nothing. Escape closes it. Not while
  panels are laid out, in the workbench's preview or in a shared picture.
- Donuts (`Donut`, the same legend and tooltip card): a ring of slices told apart by a hairline of the surface, the
  hovered slice reaching a little further out; no labels drawn on the ring; in its middle the total of the slices
  drawn, in the panel's value format, over the word "Total"; the tooltip gives a slice's value and its share.
- Sankeys (`Sankey`, ECharts, the same tooltip card; `02` §5.2d): nodes 12 px wide, 8 px apart, flows in the colour of
  the node they leave at 0.35 opacity; hovering one shows its neighbours alone; nodes cannot be dragged.
- Billboards and gauges (`02` §5.2a / §5.2b; owner, 2026-09-24, after New Relic's): HTML and SVG, not the chart
  library — a number is text, so it scales with its tile, follows the theme through CSS and is read as written.
  The tiles fill the panel: as many columns as fit (140 px a billboard, 150 px an arc or a ring, 200 px a bar), the
  rows sharing the height, more than fit scrolling; one tile takes the whole panel. A number is semibold with
  tabular figures, sized from its tile (container units), its compact suffix in a lighter weight; the caption under
  it is muted, a crossed threshold named after it in the threshold's text colour and the number in the same colour.
  A gauge's track is `fill-strong`; its fill has round ends, the ends of an arc's or a bar's scale are written under
  its ends, and the number and caption sit inside the arc and the ring, above the bar. Each tile is a list item
  whose accessible name says the caption, the value, the scale and the threshold crossed.
- Tables: sticky muted header, ~32px rows, hairline separators, no zebra, no row hover, numbers right-aligned with
  tabular figures, internal scroll + client-side pagination (`page_size`), sortable headers.
- Text panels: sanitized markdown with the UI typography.

### 1a. Edit mode (was contract 07 §3a; ADR 0022, M14)

Editors: **Edit** turns the page into the editor of the draft (the draft of the chat, ADR 0021): toolbar (Add panel,
Add tab, Filters, Dashboard settings, Undo / Redo — a history of up to 50 drafts, Ctrl/Cmd+Z), draft bar with
validation problems (Save refused while there are errors), panel drag handle and resize corner on the grid from
768 px (pointer events, snap to cells, colliding panels pushed down by `shared` `GridLayout`, placeholder, Escape
cancels, one undo step per gesture; layout changes do not re-run queries), "Position and size…" as the keyboard
way, panel menu Edit / Duplicate / Move to tab / Delete, tab management. The **panel editor** is a full-page view
inside the page (the draft stays in place): Explore's parts with the dashboard's filter bar as run inputs, the run
through the unsaved-document preview API with the semantics of the dashboard, and forms for every field of `02` §4–5
(the panel's own time range: a "Time range" section with "The dashboard's" first, then the presets);
Apply = one undo step. Explore's chart settings are the same form.

**Save asks nothing first** (owner, 2026-09-23), here and in the YAML editor: the toast that says "Saved as version
N" holds the description of that version ("What changed", `06` `PUT …/versions/{n}/message`: saved by the confirm
button that appears once there is text, or Enter — both close the toast — or when the focus leaves the toast), **Undo**
and a close button, which drops what was typed. It lasts 10 s, and not while the focus is inside it; once the focus
leaves, the 10 s start again. A 2 px accent bar on its top edge empties over the time left and stays full while it
is held. Undo does not rewrite history (`01` §2): a new version restores the
one the save was based on, and the changes come back unsaved — the draft, in edit mode if it was saved from there;
the text of the YAML editor, unsaved again. A newer version saved meanwhile makes Undo a conflict. The toast goes
with the page that saved, or when the next save replaces it. The version history's detail has **Edit description**
for any version, the current one too.

**Filters dialog** (owner, 2026-09-23): the list is drawn as the bar is — a group is a box in its colour with its
filters inside, a group without filters after everything with a "drag filters here" hint. **Add group** asks for the
header; the colour is chosen for it (`02` §3) and can be changed in the group's Edit form. A group's Delete leaves its
filters in place. **Drag and drop** by each row's and group's grip (pointer events with capture, as the grid: Escape
or a lost pointer cancels, a drop is one undo step, a line shows where it lands): a filter dropped over a group's box
joins it where the pointer is, anywhere else it lands between the entries outside any group; a group moves with its
filters, only between those entries. The grips are out of the tab order: from the keyboard, the arrows move a filter
among the entries beside it (inside its group, or outside any) and a group among the entries outside any, and the
filter form's **Group** field (none or a group) puts the filter after the others of that group, or right after the
group it leaves.

**New dashboard** (owner, 2026-09-21): `/new` **makes** one — one empty tab, the default range, the title "New
dashboard", in the folder it was started from — and opens it in edit mode, where panels are added and laid out. It
is made before it is shown because edit mode is a state of `/d/{id}` and there is no id until a dashboard exists;
the title and the rest are changed in **Dashboard settings**, and the YAML editor is one entry of the dashboard's
own menu away, for a dashboard written rather than laid out. That page **replaces** the address rather than pushing
it: it makes a dashboard, so going back to it would make another. It is a typed document, so version 1 is recorded
as `api`, the source of every save the visual editor makes — not `yaml_editor`, which no longer creates anything.

