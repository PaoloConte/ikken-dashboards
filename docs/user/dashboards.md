# Working with dashboards

![A dashboard in the dark theme](../images/dashboard-dark.png)

## Finding dashboards

The home page lists folders (one level, collapsible) and the dashboards without folder and shows, first, your
**favorites** and the dashboards you opened recently. Every user sees every dashboard.

From any page, **Search dashboards** at the top of the sidebar — or `⌘K` on a Mac, `Ctrl+K` on Windows and Linux —
opens a search by title: the dashboards you opened recently until you type, then those whose title contains the text,
the ones starting with it first, and after them the tabs whose name contains it (of dashboards with more than one
tab), shown as "Dashboard › Tab" and opening the dashboard on that tab. The arrow keys and Enter open one, Escape
closes the search.

A star makes a dashboard a favorite, for you alone: "Add to favorites" in the `···` menu of its row on the home page,
the star on its card under Favorites or Recently viewed, or the star next to its title. Favorites are listed by
title and keep their place in their folder too, marked with a star. A dashboard in the trash leaves the list and
comes back if it is restored.

On a dashboard, its title or its folder opens a menu of every dashboard, to move to another without going home: on
the left your favorites, each folder and the dashboards without a folder last; on the right the dashboards of the one
the pointer is on (on a phone, tap it), the one you are reading ticked. It opens on the folder of the dashboard you
are reading. There is no menu while it is the only dashboard.

Editors and administrators also have: "+ Dashboard" and "+ Folder" on the home page; per dashboard, in the `···`
menu next to its title, "Edit YAML", "Version history", "Rename", "Move to folder" and "Delete" (its row's menu on
the home page has the last three); and the **Trash**.

- Only an empty folder can be deleted (dashboards in the trash count as content).
- "Delete" moves a dashboard to the trash: viewers can no longer open it, it keeps its history and an editor can
  "Restore" it. Administrators also have "Delete permanently" in the trash: after a confirmation the dashboard and
  its whole version history are removed for good (HTTP API: `DELETE /api/dashboards/<id>/purge`).
- When your session ends while you are working (it expired, or an administrator ended it), the login brings you back
  to the page you were on. After "Log out" or a password change the next login starts at the home page.

## Viewing

- **Time range** (top right): relative presets from "Last 5 minutes" to "Last 6 months", "Default" (the dashboard's
  own range) and "Set custom" with start and end. Custom ranges you applied are kept under "Recently used" in your
  browser. All times are shown in the time zone of your **Preferences** (default: the browser's); month presets are
  calendar months in that time zone. **Drag across a chart** whose horizontal axis is time to zoom in: the dashboard's
  range becomes what you dragged over, for every panel. The browser's Back button returns to the range before;
  Escape while dragging cancels. Dragging needs a mouse or a pen — on a touch screen a finger scrolls the page.
  Hovering a chart whose horizontal axis is time draws a line at the same moment on the other such charts of the
  tab, where that moment is on their axis.
  A panel can have **its own time range**: a chip after its title shows it (e.g. "24 hours"), the time range
  picker does not change it, and dragging across it does not zoom.
  A panel that follows a filter with a value shows it after its title: a funnel and the value (hover for the
  filter's name and every value), one chip per filter — from three filters, a single chip "3 filters" with the list
  in its tooltip. A filter on "All" or without a value leaves no chip; a multi-value filter with nothing selected
  shows "None"; a `column` filter never has a chip. Below 768 px the chips become one funnel, with the list in its
  tooltip.
- **Filters** (below the tabs): dropdowns — with a search from 8 options, with checkboxes when several values may
  be chosen, and "Clear" to empty the selection — and
  typed inputs, applied on Enter or when leaving the field. A panel that needs a filter without a value says
  "Select <filter>". With a multi-value filter, no selection means **no rows**, not "everything". A dashboard may
  put its filters in a column on the left or on the right instead (an editor chooses it in Dashboard settings); on a
  window narrower than 1024 px they go back above the panels. Filters that belong together can sit in a **group**:
  a box with a coloured border and a header. Once you change one of its filters, the header's reset button puts
  all of the group's filters back to their defaults.
- **Refresh**: the button re-runs the panels of the visible tab and bypasses the result cache. "Auto-refresh"
  (Off, 30 s, 1, 5, 15 minutes, 1 hour) uses the cache (results are reused for 10 seconds unless the administrator set
  `IKKEN_CACHE_TTL_SECONDS`) and pauses while the browser tab is hidden. Relative time ranges move forward with every refresh.
- **Full width** (top right, from 1024 px wide): on by default, the dashboard uses the whole window. Turn it off and
  the tabs, filters and panels are centred in a 1200 px column, which keeps wide tables and charts readable on a
  large monitor. The setting is yours and applies to every dashboard; your browser remembers it.
- **Sharing a view**: tab, time range and filter values are in the address (`?tab=…&last=7d&f.channel=web`). Copy the
  address to give someone the same view; they need an Ikken account.
- **Sharing a panel on Slack**: a panel's menu (…) → **Share link** takes a picture of the panel as you see it and
  gives you a link. Pasted in Slack (or anywhere that shows link previews), the link shows that picture, large
  and on its own (the panel's title is in the picture): a snapshot of that moment, not live data. **Anyone who has the link sees the
  picture, without logging in**; opening the link leads to the dashboard, which asks for a login as usual. A link
  works for a year (an administrator can change this with `IKKEN_SHARE_TTL_DAYS`); after that the picture is deleted
  and previews already posted lose it too. A link cannot be withdrawn before then. Sharing needs Ikken to be reachable
  at an https address (`IKKEN_PUBLIC_URL`); without it the entry is not offered.
- **Events**: on a panel that shows events as marks on a time axis, click a mark to read that event — its row, with
  every column when the panel is tied to a log source. Where several events share a mark you choose from a list of
  their times; drag across the panel to narrow the range and tell them apart. Escape closes the event.
- **A panel's query**: a panel's menu (…) → **View query** shows the SQL as it last ran, with the values of its
  variables written in; **Explore query**, in that dialog, opens it in Explore (for those who may use Explore). The refresh
  button in a panel's header re-runs that panel alone.
- **Copying a panel's picture**: a panel's menu (…) → **Copy image** puts the same picture on the clipboard, to paste
  into a chat, a document or an email. Nothing is uploaded and no link is made. The browser must allow it: Ikken at an
  https address (or `localhost`), in a browser that copies images.
- **Maximizing a panel**: a panel's menu (…) → **Maximize** gives it the whole area of the panels, the header, tabs
  and filters still in sight, so a filter or the time range can still be changed. **Restore size** — the button in
  its header or the entry in its menu — or Escape puts it back. It shows the result it already had, drawn larger; a
  change of tab or edit mode, or a reload of the page, goes back to all the panels.
- Panel states: "No data" (the query returned no rows), "Truncated" (the row limit was reached: only the first
  10,000 rows are used, unless an administrator changed the
  [limit of the connection](connections.md#query-limits)), "Connection not found" (its connection was deleted), and errors. Editors see the database's
  error text; viewers are told to ask an editor.
- Tables are paged; charts have a tooltip and a legend. On a touch screen, keep a finger still on a chart for a
  moment to see the tooltip, slide it across the chart to move along the axis, and lift it to close the tooltip. Click a legend entry (or focus it and press Space or Enter)
  to show that series alone, or Alt-click it (Option-click on a Mac; Alt+Space or Alt+Enter from the keyboard) to hide
  it alone and keep the others; then click others to add or remove them, and with none left — or none hidden — all
  come back. Hovering an entry tells what a click on it does. The chart rescales to the series shown and the tooltip lists only those. The choice is yours alone and is forgotten when the page is reloaded.
- Dates and numbers are written in the language of the interface, in the regional style your browser asks for in
  that language: with English and a British browser (`en-GB`) "19 Sep 2026, 14:30", with an American one
  "Sep 19, 2026, 2:30 PM". A browser set to another language does not change the style.

Theme (light, dark, or following the system), language (English, Italian) and time zone are under your name →
**Preferences**; **About** shows the version.

## Editing a dashboard

Editors and administrators. **Edit** on a dashboard opens edit mode. Everything you change goes to a **draft**, shown
under a "Draft — not saved" bar: nothing changes for anyone else until **Save**, which creates one new version;
**Discard** drops the draft. The [AI chat](ai.md) works on the same draft, so its changes and yours are
saved together. **Undo / Redo** (also Ctrl+Z / Ctrl+Shift+Z, or Cmd on a Mac, outside text fields) step through
the changes of the draft. The draft is checked like a save after every change: problems are listed from the bar,
naming the tab, panel or filter, and Save waits until the errors are gone. "Open in the YAML editor" on the bar
takes the draft there. A draft is not kept across a reload (the browser warns). Before the first change, **Done**
leaves edit mode.

- **Layout.** Drag a panel by the handle in its header, resize it from its bottom-right corner; it snaps to the
  12-column grid and the panels in its way move down. Escape cancels. "Position and size…" in the panel menu sets
  x, y, width and height by number — also the way on screens below 768 px, where panels are stacked and cannot be
  dragged. Moving panels does not run their queries again.
- **Panels.** *Add panel* and a panel's *Edit* open the panel editor: connection, SQL with the schema browser, the
  dashboard's filters with their current values as the variables, **Run**, and the result drawn as the panel will
  draw it. Beside it: title, description, id, position, the panel's own time range (the dashboard's, or a preset
  such as "Last 24 hours"), the bucket size of `{{interval_seconds}}` (automatic, fixed,
  or automatic within limits) and every setting of the view — line / bar (x, y, series, names, stacked, smooth,
  legend, colours per series, axis titles, label rotation, y range, value format; per y column, line or bars, the left
  or the right axis and stacking, and the right axis's own title, range and format), donut, sankey (the steps, the flow
  size, colours per node, format), billboard or gauge (the
  numbers to show, one per row of a column, captions, warning and critical thresholds and their direction, format;
  a billboard's number size; a gauge's shape, scale and colour), events (the time column, the column that gives the
  lanes, an optional log source, colours per lane),
  table (columns, order, labels, alignment, format, page size, the tree level column and the levels open on load) or text (markdown with preview; no query). **Apply** puts the panel into the draft as one undo step.
  The panel menu also has Duplicate, Move to tab and Delete. These entries are in the panel menu outside edit mode
  too; using one turns edit mode on.
- **Tabs.** Add, rename and describe, move left / right, delete (its panels go with it, after a confirmation). With
  one tab the tab bar shows only while editing.
- **Filters** and **Dashboard settings** (title, description, default time range — relative or absolute —,
  auto-refresh, filter bar position, filter chips on the panels) have
  their own dialogs; a filter's form has every field of the [YAML reference](dashboard-yaml.md).
- **Filter groups.** In the Filters dialog, **Add group** makes an empty group with the next free colour. Drag a
  filter by its grip into a group, out of it or between others, and a group by its grip to move it with its filters;
  the arrows and a filter's **Group** field do the same from the keyboard. Deleting a group keeps its filters.

Not there: dragging on touch screens was never tested; the page does not scroll by itself while you drag near its
edge; tabs are reordered with the move actions, not by dragging.

## The YAML editor

![The YAML editor with its live preview](../images/yaml-editor-light.png)

`···` → **Edit YAML** (editors and administrators) opens the document as YAML next to a **live preview** rendered from
the text you are typing — nothing is saved until you press "Save". Below 1024 px the editor and the preview are two
tabs. The format is described in the [Dashboard YAML reference](dashboard-yaml.md).

- **Problems** are listed under the editor while you type: errors (they prevent saving) with the path of the value,
  and warnings (they do not, e.g. a connection no slug or id matches). Clicking a problem moves the cursor to it. YAML syntax
  errors carry line and column.
- The preview shows the last valid document while the text has errors. Its panels run real queries (with the same
  limits and the same cache as the dashboard page).
- **Save** saves at once. After saving, the editor stays open.
- If somebody else (or an assistant through MCP) saved a newer version meanwhile, the save is refused and you choose:
  "Reload version N" (your edits are lost) or "Save over version N".
- Leaving with unsaved changes asks for confirmation.
- Comments in the YAML are not kept ([why](dashboard-yaml.md#rules-of-the-format)).
- A dashboard in the trash cannot be edited; restore it first.

**+ Dashboard** creates a dashboard at once — "New dashboard", with one empty tab — and opens it in edit mode. It
goes in the folder you started from ("New dashboard" in the `···` menu of a folder) if that folder still exists,
otherwise in no folder; it can be renamed and moved afterwards. Its YAML is in its `···` menu, like any other.

After **Save**, in edit mode and in the YAML editor, a message "Saved as version N" appears at the bottom of the page for
10 seconds — the bar on its top edge shows the time left — and stays while you are using it; **×** closes it.

- **What changed** (optional): a note shown in the version history. The ✓ button (or Enter) saves it and closes the
  message; leaving the message saves it too, while **×** drops it.
- **Undo** goes back to the version before: a new version restores it (history is never rewritten), and your changes
  come back unsaved, so you can change them and save again. If somebody saved a newer version meanwhile, Undo is
  refused.

## Version history

`···` → **Version history** (editors and administrators). Every save creates a version: number, author, time, the
optional note, and where it came from — "MCP", "YAML editor", "Explore" (a panel added from Explore), "Restore" or
"API" (also a save from edit mode or of the AI chat's draft).

- Select a version to see its **Changes** against the version before it, a comparison with the current version, or
  its YAML.
- "Open this version" shows the dashboard as it was, read-only.
- "Restore" makes an old version current again by saving a copy of it as a new version; history is never rewritten.
- "Edit description" sets or changes the note of any version, afterwards.
- The latest 200 versions of each dashboard are kept (the administrator can change the number with
  `IKKEN_VERSION_RETENTION`); older ones are removed when new ones are saved.
