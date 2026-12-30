# 12 — UI: Explore, Logs and Alerts pages

**Status:** split out of contract 07 on 2026-11-17 (it had grown past ~300 lines); the text is unchanged but for
references to sections that moved. Contract 07 keeps the foundations, contract 11 the dashboard page. *Proposed*
means what it means in contract 07, and its open questions (contract 07 §9) cover this text too.

## 1. Explore page (was contract 07 §5; ADR 0012)

Three areas: schema browser (connection selector, "filter tables" input, schema → table → column tree with types;
clicking inserts the name) · SQL editor (Run = Ctrl/Cmd+Enter, time range picker, variables form for any `{{…}}`
found — every type of `02` §2, `column` included, which is written into the statement as a quoted name and is never
a list — Save / Saved queries) · result (Table | Chart toggle; chart settings form = the `02` view model: type
(`line` | `bar` | `donut` | `sankey` | `billboard` | `gauge`), then the fields of that type — x, y, series, stacked, legend, for
each y column when there are two or more its type (Line | Bars), axis (Left | Right) and "Stacked" (default the chart's) — with a series column too, which no longer clears them (owner, 2026-12-16); the names of the y columns, "Series names", or with a series column "Column names in the tooltip" (`02` §5.1) — then
one group per axis — horizontal (title, labels), vertical (title, minimum and maximum side by side, format; named
"Left axis" while a column is on the right) and right (the same fields, only while a column is on it; `02` §5.1) — a
donut's label, value and format, a sankey's steps (ticked, in result order), value, node colours and format, or a billboard's or a gauge's values, label, captions, thresholds and format (and a
gauge's shape, scale and colour); status line with rows, duration, truncated) and **Add to dashboard** (in the result bar, only while there is a result; adds the query that gave it, not later edits; pick dashboard + tab →
`06` panels endpoint).

The **result bar** — status at the start, *Add to dashboard* and the toggle at the end — is closed by a line across
the whole result, and the chart and its settings are the two areas under it. Without that line the settings
column's divider began under the *Add to dashboard* button, which read as the button crossing the edge of its own
area (owner, 2026-11-04).

The **chart settings** are a column of 320 px, and the bar carries a toggle for them — beside *Table | Chart*, and
only while a chart is shown. They are **open on arrival from 1200 px** and closed below it (owner, 2026-11-05): the
sidebar (232), the schema browser (240) and the settings themselves left the chart about 230 px, and at 1200 they
leave it 400. That width is read once, as the page arrives; from then on the toggle is the person's, at every width.
They also **open themselves** for a chart that names no columns yet: that chart is not drawn, and the hint in its
place asks for columns the settings are the only place to name. The bar's own controls wrap rather than run past
its edge — on a phone *Add to dashboard*, the toggle and *Table | Chart* are together wider than it.

**The table's result as CSV** (owner, 2026-11-19). While the table is on screen with rows in it, the result bar
ends with a *Result actions* menu (⋯): *Copy as CSV* and *Download as CSV*. Both are made in the browser from the
result already there (`shared` `resultCsv`) — nothing is run again — so a result the row limit cut gives its rows
alone and both entries say *(first N rows)*. RFC 4180: a header of the column names, the rows in the order the
query gave them (not a sort clicked in the table), `,` and CRLF, raw values (contract 03 §9's encoding; an array or
object as its JSON), `NULL` an empty field and an empty string `""`. Above **1,000 rows** the copy is disabled with
*Over 1,000 rows* beside it, and the download is the way. The file is the saved query's name, the characters a
file name cannot hold replaced by `_`, or `query.csv`; `text/csv;charset=utf-8`, no byte order mark.

**History** (owner, 2026-11-19). A button at the end of the toolbar, on Run's row, opens a dialog of the latest **20 runs**,
newest first: every run that returned a result (`ExploreState.run`), those of the chat or an MCP client included;
a run that failed or was cancelled, or that a newer run replaced before its answer, is left out (owner, 2026-11-19). An entry is the run whole — connection, SQL, variable values, time range — and the same
run again moves to the top instead of taking a second place. Each shows the start of the SQL, colored as the editor colors it
(`HighlightedCode`, CodeMirror's static highlighter; a deleted connection's in PostgreSQL's dialect), the connection, the
range and when it ran. Picking one puts all of it back on the page **without running it** (the range is set as the
latest run's, so `timeRangeChanged` does not run it either), the result on screen staying that of the latest run.
Held in the page's JavaScript memory (`QueryHistory`): navigation inside the app keeps it, a reload or closing the
tab loses it, each tab has its own; it is one user's, cleared when another signs in in the same tab.

**A row of the table opens its detail** (owner, 2026-11-06; ADR 0030). In the table, a row lights up under the
pointer and opens on a click — each cell a button, as a line of the logs list is (§2) — into the same panel the
logs page uses (`rowdetail/RowDetailPanel`): the panel over the end edge of the **result** alone, so the SQL
editor and the chart settings stay where they are, and a full-screen sheet below 1024 px. It opens with the values
the result itself holds, and when the result's rows turn out to be rows of a log source (`08` §3e) **every column
of the line replaces them**, columns the `SELECT` left out included. A lookup that is refused or finds nothing
leaves the row's own values where they are and says nothing: the panel is not wrong without it, only less complete.

**The line is read only when the `SELECT` carries every column that identifies a row** of that table (owner,
2026-11-06). With any of them missing the lookup would prune on part of the key and open a different line without
saying so (`08` §3e), so nothing is read and a neutral `Banner` above the values names the table and the columns to
add — *"Add at, log_id to the SELECT to read the whole line"*. The values on screen are then the row's own, which
is what the panel says they are. The note is Explore's alone: the logs list selects those columns for itself
(`08` §1.1), so there is never anything missing there.

What the panel does *not* carry here, there being nothing to point at: **a value is only copied** — Explore has no
short query language for *add this term* and no column picker for *show this column* — and there is **no link to
the row**, a row of an ad-hoc result having no address of its own. Nor do the arrow keys step from row to row. The
width and the wrap toggle behave as they do on the logs page, and are the page's. Showing the chart closes the
panel, and so does a new run: the row belonged to the result that is going.

**Ask AI** (ADR 0021): the panel is **closed on arrival**, at every width, and the header's button opens it
(owner, 2026-11-04; from 2026-09-21 it was open on arrival from 1024 px). While it is open the header carries no
button for it — a button beside an open panel offers what is already on screen; closing it brings the button back
and puts the focus on it. Below 1024 px the panel is a sheet over the whole page.

**Renaming** (owner, 2026-09-21) is in that menu and in the home page's row menu, where folders already had it —
the two places a wrong name is read. The title is part of the document (`02`), so a rename reads the version that
is current, changes that one field and saves a new one, with "Renamed to …" as its message: the history should
show it, and a newer version saved meanwhile is a conflict here as it is anywhere else. No edit mode, no YAML.

*Proposed:* CodeMirror 6 (MIT) as the code editor for SQL here and YAML in the dashboard editor; needs Kotlin/JS
externals like ECharts — effort to be verified at the start of M7.

## 2. Logs page (was contract 07 §5a; ADR 0025, M17)

Open to every role. Its own scaffold, not `Workbench`: the query is one line rather than a third of the height, and
the histogram, the status line and the list share what is left with only the list scrolling.

- **Filters** (`08` §3c; owner, 2026-09-23): a start-edge pane of 240 px under the header, beside everything the search
  shows, when the source has facet columns; below 1024 px a drawer. One `CollapsibleSection` per column, its count
  the number of values the range has, the first two open; each value a checkbox, the value in monospace (an empty
  text and NULL in italics, as the absences they are) and its count at the end. Five show, then **Show N more**; a
  ticked value is shown whether or not it is among them. **Clear** beside a column with ticks; at the top the pane's
  name and **Clear all**, always there and disabled while nothing is ticked, so the lists never move (owner). A tick searches at once. The toggle leads the first row, **Filters (N)** in the primary colour while anything
  is ticked, so the ticks are never out of sight; the pane's open state is the page's, not kept. The ticks are in the
  address as `facets=<json>`.

- The page opens on the source an admin marked as the default (`08` §1), else on the first by name; an address that
  names one wins over both. Admin → Sources sets it, one source at a time, and its list badges the one that has it.
- **What is shown**, on the first row: the source · the `SELECT` column picker (over the source's own columns, plus a key
  under its attribute columns typed by hand; never a free expression — those belong to the source's `default_select`,
  which is admin-only; owner, 2026-12-17: below) · the sort of the source's
  instant, as one arrow that points the way time runs. Both pickers are chips of contract 07 §1, so each takes the room its own
  value needs. The order is kept per browser (`localStorage`, `ikken.logs.order`; owner, 2026-09-22) and comes back
  on the next visit — but only to a page opened with no address, as the sidebar opens it: an address names its own
  order (`sort=asc`, or nothing for newest first), so a link opens as it was sent and does not change what the
  reader's own list comes back to.
- **What is searched**, on the second row, in the order it reads: the language · the box · the time range picker of
  contract 07 §4 · Run.
- **One box, one language** (owner, reviewing M17): the query of `08` §2, or the raw SQL condition in the code
  editor with the dialect of the source's connection — never the two at once, joined by an invisible AND. A chip
  chooses which; the other text is kept while the page is open, is not sent, and does not reach the address. Nothing
  runs on its own: Run, or Enter in the box, which the editor is configured for as well as Ctrl/Cmd+Enter. Run also
  reads past the result cache — asking again for the search on screen is asking for what has arrived since — while
  a changed range, language or query reads it as a panel does.
- **Query syntax** (owner, 2026-10-24): an info button at the end of the box, in the short language only, opens a
  popover of the examples of `docs/user/logs.md` (each written in the language, its meaning translated) and the rules
  a person would not guess: upper-case operators, quoting and `\`, case sensitivity, what is refused. Text only.
- **Suggestions as it is typed** (owner, 2026-10-25): a list under the box for the term the caret is in. Naming a
  field, the table's columns and the keys under its attribute columns (`08` §3d) that start with what is typed,
  then those that hold it; picking one writes `field:` and the list goes on to its value. In a value, the forms of
  `08` §3d with what they mean — equals, is not, starts with, ends with, contains, more or less than, has a value or
  none — and the facet values that hold what is typed. A phrase is matched without its quotes; a value already
  holding a wildcard, a range or a comparison begun, an operator, and nothing typed are offered nothing. The ARIA
  combobox: the focus stays in the box, the arrow keys move, Tab takes the entry moved to or the first, **Enter
  takes one only when the arrows moved to it** and runs the search otherwise (owner), Escape closes the list. The
  keys are read once per source and range, when the box is first typed into, not with every search.
- A query that does not parse shows its problem under the box with the character it is at, and a link that puts
  the caret there (as the YAML editor's problems do). The text and the rows already on screen stay.
- **Histogram**: counts per bucket as bars, stacked by the source's severity column, drawn as HTML rather than with
  ECharts — the chart layer registers no brush component, and a drag is the point of this chart. Dragging across it
  narrows the range to the bucket edges it covers and always yields an absolute range, so the address stays shareable.
  Bars are laid out from the resolved range and the interval the answer carries, with empty buckets filled in, and
  one bar is asked for per 14 px of width: a bar is something to aim at, and a difference in height has to be
  visible to be worth drawing. Behind the bars, a dashed line at each round time (1 s … 30 d, at most one per
  eight buckets, at most 12), labelled under the plot, in the zone with one offset as a time axis is (contract 11 §1, chart time
  scale); an empty bucket keeps a 1 px mark on the baseline, so a sparse result still reads as an axis (owner,
  2026-11-12). That width is measured before the **first** search is sent, not only when the page has
  settled: a first histogram asked for without a ceiling of its own comes back at whatever interval the server falls
  back to. The bar under the pointer shows what it counts — its instant, each severity in it,
  the total, and what dragging does — in a card **under** the plot, lined up with the bar, over the top of the list:
  over the plot it hid the bars being compared (owner, 2026-09-23). **No legend**: that same hover names and colours the severities, and so does
  the dot in front of every row, so a standing legend would say it a third time and cost a line of height. A bar is
  painted in its severity's colour softened towards the surface (a third of the way, owner): it is a large area
  beside the rows it is read with, where the full data colour of contract 07 §1 shouts. The dots that name a severity keep that full colour, because
  a 6 px mark has to hold one. The severities are coloured semantically, not in palette order — `error` is red on
  every source — and `warn` is the one that is **not** a data colour: `--severity-warn` (#da960f), because the
  palette's yellow reads as gold beside the other levels and a warning is orange (owner). It is under contract 07 §1's contrast
  floor for a mark on the light surface, which it may be here because a severity is never carried by colour alone:
  it is written in the row, in the tooltip and in each bar's label. The plot is short — 96 px, 72 px below 1024 — and stands off the row above it; while
  the first counts are on their way one quiet block of that size stands in for it, never rows, which above a list
  of rows read as part of it.
- **List**: the picked columns, 32 px rows, 200 a page, **loaded as the end of the list is reached** (owner,
  2026-09-21 — this replaces the "Load more" button it shipped with, and the reasoning for one). The end marker
  sits under the last row inside what scrolls, 400 px early so the rows are there before the edge is; the ceiling of
  ten pages still holds and past it the page asks for a narrower range instead. A page is gathered from the windows of
  `08` §3, and its rows are shown as each window answers, undimmed, with the marker's spinner under them until the
  page is whole; the status line's time is the sum over the windows. A window that fails after rows are shown leaves
  them and says why under them. The histogram fills in the same way, newest bars first. The marker is watched with an
  `IntersectionObserver` made again at every page, because one reports only a **change**: a page shorter than the
  viewport leaves the marker in view, nothing crosses again, and the list would stop halfway. No virtualization: each row is keyed
  so an appended page does not re-diff the ones before it, and `content-visibility` lets the browser skip what is
  off screen. The row under the pointer is marked, unlike `DataGrid`'s (contract 11 §1): here a row is a button. A column starts
  as wide as its own first rows need, capped, because a log line is one long message beside short fields; the end
  edge of a header resizes it, by drag or with the arrow keys, down to 40 px, and what was resized survives the next
  page. What is left of the page goes to **one filler cell** at the end of every row, never to the columns: a table
  that spreads the spare pixels over its columns hands them straight back to a column dragged narrower, so one could
  only ever be widened. The rows therefore still reach the end edge — the hairline between them, and the mark on the
  row under the pointer, run the width of the page — and the filler opens its row as the cells do, because the
  middle of a row is often over it. A cell never wraps and carries its whole value as its tooltip.
- **Row detail**: a non-modal panel on the **end** edge from 1024 px (`Drawer` opens from the start edge), a
  full-screen sheet below; Escape closes it and the focus returns to the row. It carries `shadow-edge` as well as
  its hairline — it lies **over** the rows, not beside them, and the page under it has to read as being behind it;
  that shadow has no offset, because which way it should fall depends on the writing direction and the three edges
  against the viewport are clipped anyway. While a line is open the **arrow keys step** to the line before and
  after it — up or left back, down or right on (owner) — which scrolls the list to keep the line in view and so
  loads the page after it. Not while something is being typed, because the panel's field filter and the query box
  are both text and their arrow keys move the caret, and not with a modifier held. It opens at 620 px — a document or a
  stack trace is readable without dragging first — its start edge resizes it the same way, and the width chosen
  holds for the next row opened. Every column as a key/value list, with a map, a JSON column, or **any text that
  reads as JSON**, expanded as a tree: which columns hold a document is not something the type says. A key that
  folds keeps its name in line with the others, its chevron in the margin beside it; folded it says what it holds
  beside its name, where every other value is read, and opened it gives its children a block of their own under the
  name, indented. **Every value begins at the same place**, whatever it is nested under (owner, 2026-09-21): a level
  takes its indent out of the column the names are written in, not out of the value beside them, so the values read
  down one edge rather than stepping in a little further at each key. Past a name column of 70 px there is nothing
  left to give and deeper levels simply indent. Below 768 px there is no room for two columns and a name goes above
  its value. A name longer than its column ends in an ellipsis and is **revealed in place** while the pointer is on
  it, or its key that folds has the focus — drawn whole over the value beside it, not in a tooltip (owner,
  2026-11-09) — wrapping only where it would pass the panel's edge.
  A value that **holds nothing** is left out altogether (owner, 2026-09-21): a null, a text of spaces or none, an
  object or array with no entries. A log table carries a column for every field any line might have, so most lines
  say nothing in most of them, and the few that do are what the panel is for; `0` and `false` say something and
  stay. The line is still **copied whole** — what is left out is left out of the reading, not of the row.
  Its header carries **Copy a link to this line** (owner, 2026-09-21), whose address opens that very line and is
  specified in contract 08 §3a; **Copy the line as JSON** — the values the answer held, in the order the panel reads
  them, not the tree it drew from them — and a **wrap** toggle: off, a value keeps one line and scrolls, which is how a
  column of stack traces is scanned. Wrapping is the page's, like the width; below the header a box **filters the
  fields** by name and by value, opening whatever holds a match and stopping at a name that matches itself, so the
  keys under it are shown whole. That box is the panel's own and is cleared with it.
- **What one value does** (owner, 2026-09-21; HyperDX): on the value under the pointer, at the end edge and over
  nothing until it is wanted — copy it, add `field:"value"` to the search, exclude it with `-`, search it alone, and
  show a column of the table in the list. A nested value offers the copy of its subtree and its column. The buttons
  stay in the page while they are invisible, so each is reached by the keyboard after the name it belongs to, and
  they take no clicks until then: over a message several lines long they lie on its first line, and a click meant
  for the text must not start a search. A key inside an object is inside every row above it, so only the innermost
  one under the pointer shows them — which also means a value holding others is acted on from **its own line**, not
  from over one of the keys under it. They are the height of a line of text and centre on the **first line of the
  value**, not on the row, so they read as belonging to what they act on. The terms are written as `08` §2 reads them — the value always quoted, so
  nothing a log line says is read as syntax — and are added beside what the search already asks, which means AND;
  the same term is not written twice. A search written this way is the short language, so the box is switched to it
  and the SQL that was there is kept, as changing the language by hand keeps it.
  Only a **field the language can name** carries them: a column of the table, or a key under one (`08` §2.1). The
  alias of an expression in a `default_select` is neither, and nor is an array's index or a key holding the
  language's own `.`. Whether the column a key hangs under really holds attributes is the database's to say — a
  `Map`, a `jsonb` and a plain text column with a document in it all arrive as text (`03` §9) and nothing in the
  type tells them apart — so a key asked of a column that does not is answered under the query box, like any other
  refusal. **The search buttons stop at the first level** (owner, 2026-12-17): a column and `attrs.host` carry them,
  `attrs.pricing.unitPrice` does not. The list takes a column of the table and a **key at any depth** under one
  holding attributes (`08` §3), so *show as a column* is on every such key, and the column it gets is named by the
  whole path — `attrs.pricing.unitPrice` — so the header and the panel read the same. A key picked this way is taken off again in the `SELECT` picker, which offers whatever is
  picked whether the table names it or not.
- **Keys in the `SELECT` picker** (owner, 2026-12-17). The picker **lists** the table's columns only, never the keys
  under them. A key is **typed**: text that is a column holding attributes (which the source's columns name, `04`
  §1a), a dot and a key or a path of keys, none empty — `attrs.flight_numbers`, `attrs.pricing.unitPrice` — is
  offered as *Add* that text when no listed column is that name in any case, and picks it; a key no row has is an
  empty column, not an error. Anything else typed matches nothing: the server would drop it (`08` §3).
- **Joined to Run**, sharing its colour and its edge as one split control, a menu with one entry: the search's own
  SQL opened in Explore, over the range it ran on (`08` §3b). Shown to those who may explore, and disabled with a
  note until a search has come back, so the row of controls does not change width when one does.
- Address: `?source=…&lang=sql&q=…&where=…&c=…&sort=…` beside the range parameters of contract 07 §2, only what differs from the
  **source's** defaults. Each search the reader runs is a new history entry (`pushState`; owner, 2026-09-23), so back
  and forward step through the searches; an address the page takes over — on opening, or by back and forward — is
  written back in place (`replaceState`), so back never lands on it a second time.

### 2a. Admin → Sources (was contract 07 §5b)

List and form in the style of Connections. Connection, schema, table and every column select is filled from
introspection, and the selects that name a column offer the ones that fit first — instants for the timestamp
column, text for the message column.

## 3. Alerts (was contract 07 §5c; contract 09 §8, M19)

Navigation: an **Alerts** section for every role, with **Issues** (`/alerts`), **Conditions** (`/alerts/conditions`)
and **Policies** (`/alerts/policies`); **Alert destinations** (`/admin/alert-destinations`) under Admin. An issue is
`/alerts/issues/{id}`, which is the link of every notification. A policy is `/alerts/policies/{id}`. A condition's
editor is `/alerts/conditions/{id}`, or `/alerts/conditions/new` for editors.
- **Issues:** a segmented Open / Closed / All, and a table (title linking to the issue, state badge, its conditions,
  signal count, opened, closed); no policy filter or column (`09` Q16, owner 2026-10-27). The list is read when the page opens, and does not refresh itself.
- **Issue page:** state, the condition(s) that triggered it (links for editors, names for viewers; no policy link,
  owner 2026-10-27), opened and closed. A **Close issue** button, confirmed, for an open issue.
  Then the breaching signals (condition, signal, last value, time) and the timeline. "Closed by you" when the viewer
  closed it, "a user" otherwise, since names of other users are not readable by every role.
- **Policies:** the list; the form (name, grouping, close on recovery, maximum age in hours or never, destination
  checkboxes, enabled). Editors get destinations by name only.
- **Conditions** (`09` Q16): **New condition** for editors, and the conditions table, with no policy filter (the
  policy is one of a condition's settings, owner 2026-10-22): name (a link
  for editors) with a failing badge, and a disabled one for viewers; the policy (a link); **Last evaluated**, the time
  alone (or "Not evaluated yet"), a failure's message under it in danger, wrapping; and for editors an **Enabled**
  column of switches with no label of their own, here and under Used by, turning one on or off at once without
  opening it (`PUT …/enabled`), off withdrawing it from its issues as in its editor. No rule: the condition's page
  has it (owner, 2026-11-23: the row ran past the table's edge, the time's prefix and the switch's label repeated
  on every row).
- **Policy page:** its settings, then **Used by**: the conditions that refer to it, in the conditions table without
  its policy column ("No condition uses this policy." when none; owner, 2026-11-23). Conditions still refer to a
  policy rather than belong to it (`09` Q16): no New condition there, and a condition changes policy in its own
  editor. Deleting one that conditions refer to is refused, the error naming them.
- **Condition editor:** panels General (name, the policy as a select, enabled), Query (connection, the SQL editor with the starter at the panel's width, the bucket size with the allowed sizes in its hint, columns), Rule,
  Evaluation, Preview, then Save / Cancel.
  - The Preview panel has the time range picker and **Run preview**. The chart is the line chart of contract 11 §1, one series
    per signal, the threshold dashed and the breach spans shaded in the danger colour (`LocalChartMarks`; the
    chart's parameters are unchanged).
  - A failing condition shows a danger banner with the reason. A connection that no longer exists stays selected,
    as an option marked missing, with a hint.
  - The duration is in minutes (fractions allowed) and the preview's errors are in their field's units.
  - Number fields that are not numbers are refused in the page, before anything is sent.
- **Destinations:** a list with Send a test / Edit / Delete in the row menu. The form's fields follow the kind, which
  is fixed when editing, and the Slack token field is empty and says so when a token is stored. A delete refused
  because policies use the destination asks again, naming them, unless the dialog was cancelled meanwhile. A Slack
  destination has a **People to tag** panel: a line per person, its name and Slack ID, with Remove, and Add person;
  a save that removes people policies tag asks again, naming those policies ("Save anyway").
- **Policy form:** under each ticked destination, a checkbox per option of that destination, by name only (owner,
  2026-11-23: the policy does not know what an option does). The policy's page lists each destination with the
  options chosen for it: "Ops Slack (Mario, Ops team)".

All texts are in `AlertTexts`, as `messages.alerts`, in English and Italian.
