# 0025 — Logs exploration, open to viewers, raw SQL condition included

**Status:** accepted (2026-09-20, owner decisions of that day) — amends 0012 for the logs page only.

## Context
A HyperDX-like **logs exploration** page. An administrator declares a log table as a *source*; anyone looking at
logs picks one, picks columns, and narrows the rows with a Lucene-style query that the server turns into SQL, plus a
raw SQL `WHERE` condition as the escape hatch. ADR 0012 put arbitrary read-only SQL behind the editor role, because
running it against any connection is a security boundary.

## Decision
1. A new admin-managed **Source** entity describes one log table (contract 01 §2, 08 §1). `data_type` is stored;
   `log` is its only value for now.
2. The logs page is open to **viewers**, and so is the **raw SQL condition** it can carry. This supersedes ADR 0012's
   rule for this page only; Explore stays editor+.
3. Viewers gain one scoped introspection route, `GET /api/sources/{id}/columns`, for the tables administrators
   exposed. It is what the column picker and the row detail are built from.
4. Database error messages are shown to **every** role on the log endpoints.
5. A log search is audited **with the text** of its query and its condition, amending contract 01 §4, which records
   ad-hoc SQL as a hash only.
6. A row is identified by the **table's own key** — the columns introspection reports as `primary_key`,
   `sorting_key` or `partition_key`, plus the source's instant — not by a configured id column (owner, from how
   HyperDX reads `system.tables`). Those columns are added to the list's select, and the detail then matches on
   **every value the line showed**, key columns first so the database prunes before it compares the rest.

## Consequences
- A `WHERE` fragment is a full SQL boolean expression and admits correlated subqueries:
  `EXISTS (SELECT 1 FROM users WHERE password_hash LIKE 'a%')`. A viewer can therefore **blind-extract, one bit per
  query, anything the connection's database user can read** — not only the source's table, and not only tables an
  administrator exposed. This is a deliberate, accepted trade.
- The security boundary is now **only** the database user's grants. Contract 03 §5 already says the per-query guards
  are defence in depth for an over-privileged user; with this decision that sentence carries the whole weight.
  Operators must give each connection a least-privilege read-only user, the ADR 0019 warning matters more rather than
  less, and the user documentation says so where sources are described.
- The statement gate, the read-only transaction, the timeout and the row limit all still apply: a generated
  statement runs through the same pipeline as any other query (contract 03 §1).
- Hiding the database's own message from a viewer would protect nothing here — they can already list the source's
  columns and run subqueries — and would make the condition unusable, so it is shown.
- Auditing the text means a query a person typed is written to the log. Secrets and connection passwords still never
  are.
- **Not mitigated:** log searches are not rate-limited, so a binary-search extraction runs at roughly one query a
  second. Named as a known gap; a per-user throttle, as login already has, is the candidate follow-up.
- A log table's key is rarely unique, so the row detail reads the first row matching what the line showed. Two rows
  agreeing on every value shown — the key columns and the instant included — are alike enough that either answers.
