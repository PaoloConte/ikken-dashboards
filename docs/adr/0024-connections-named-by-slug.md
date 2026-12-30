# 0024 — Connections are named by a slug, not only by their id

**Status:** accepted (2026-09-20, owner request and answers of that day).

## Context
A document reads `connection: 79265083-9453-4dbe-bdc0-19e5ebb2791b`. Dashboards are written by LLMs, but people read
and edit them in the YAML editor, and a UUID tells them nothing.

## Decision
- A connection has a **slug** beside its id: lowercase letters, digits and hyphens, made at creation from its type
  and name (`clickhouse-acme`), unique among connections, and stored.
- The slug does **not** follow the name: it is made once, so renaming a connection never breaks a document. An
  administrator may change it deliberately; the form warns and says how many documents use it.
- Wherever a connection is named — dashboard documents, saved queries, MCP tool arguments — **both its id and its
  slug are accepted**. Nothing that exists breaks.
- What Ikken writes itself (Explore's "add to dashboard", the panel editor, the MCP authoring guide) uses the slug.
- Documents already written with ids are **not** converted automatically, neither in a pass nor on the next save:
  they are converted deliberately through MCP when their owner wants it (owner decision).

## Consequences
- One resolver in `core`: a reference is looked up by id, then by slug. Both are unique, so a reference means one
  connection or none.
- The slug is part of the documents people write, so changing it is as breaking as renaming a file; the UI says so.
- A missing connection stays a **warning**, not an error (contract 02 §6): a document survives a connection it
  cannot find, whichever way it names it.
