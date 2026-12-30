# 0029 — An MCP client shows its queries in the user's open Explore tabs

**Status:** accepted (2026-11-04; built the same day). Points 1–5 are the owner's decisions of that day, point 6 is
Claude's where the owner left it to it; `T_max` = 50 s (owner, 2026-11-04 — under the 60 s default of the MCP
TypeScript SDK, contract 05 §3b).

## Context
A person who works with Ikken from an MCP client (Claude Desktop, Claude Code, …) sees query results as JSON in the
conversation. They want to see them drawn — the real Explore chart, with its views, filters and "add to dashboard" —
while the model writes the queries. The in-app chat already does this: its `set_query` action puts a query in the
Explore editor and runs it (`ChatEvent.Query`, `ExploreState.take`). An external MCP client has no such path: `/mcp`
is stateless and sends nothing to the browser (contract 05 §1).

Rejected along the way (owner, 2026-11-04):
- **A "connect to Claude" toggle in Explore**, opting a tab in. It says nothing true when no MCP client is set up — the
  tab waits forever — and the connecting happens elsewhere anyway. Poor UX.
- **SSE as the transport.** With every Explore tab holding a stream, HTTP/1.1's six connections per origin (a LAN
  install without TLS) would stall the rest of the app from the seventh tab on.
- **Driving the page through a browser extension** (Claude in Chrome): works today without code, but slow, fragile and
  token-hungry; not a product feature.
- **Charts inside the conversation (MCP Apps)** and **server-side PNGs** are separate questions, not decided here.

## Decision
1. **Every open Explore tab announces itself** to the server, with no button. The server keeps, per user, the list of
   that user's open Explore tabs.
2. **The model picks the tab**: `list_explore_tabs` lists them, `show_in_explore` sends a query to one, which puts it
   in the editor and runs it as the chat's `set_query` does.
3. **With more than one tab open, the model asks the user which one** (owner, 2026-11-04). The tool enforces it:
   without `tab_id` it delivers only when exactly one tab is open, and otherwise answers with the tabs to choose from.
   With none open it answers with the Explore address to open.
4. **Transport: one WebSocket per Explore tab** (`/api/explore/live`), carrying the server's queries to the tab and the
   tab's state and acknowledgements back. WebSockets do not count against the six HTTP/1.1 connections.
5. **The browser runs the query, not the tool**, and the tool waits for what happened: first the tab's `received`
   (at most 5 s), then the end of the run, bounded by the connection's Explore timeout and capped at `T_max` = 50 s
   (contract 05 §3b). The owner found a flat 10 s too short: an Explore query may take up to 600 s.
6. Left to Claude by the owner: a query sent to a reconnecting tab is **not queued**; a tab reports the **first 200
   characters of its SQL**, so the model can tell tabs apart; `time_range` is added to the chat's `set_query` too;
   **one Ikken process** is a stated limit.

## Consequences
- The query the tab runs is an ordinary Explore run: the connection's `explore` limits apply (contract 03 §5), not its
  `mcp` ones, and it is audited as Explore. The tool itself executes nothing.
- The server holds per-user tab state **in memory**: it works for one Ikken process. Several instances behind a load
  balancer would need a relay between them (e.g. PostgreSQL `LISTEN/NOTIFY`); not built.
- A WebSocket authenticated by the session cookie can be opened by any page the browser visits (cross-site WebSocket
  hijacking): the upgrade must check `Origin`, as `/mcp` does.
- A new dependency (Ktor WebSockets) — checked by starting the fat jar, not only by the module tests (`CLAUDE.md`).
- An arriving query is one undoable change of the editor, so it never loses what the person was writing.
