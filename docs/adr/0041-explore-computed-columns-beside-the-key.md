# 0041 — Explore reads the line beside computed columns when the whole key is selected

**Status:** accepted (2026-12-17, owner). Specified in contract 08 §3e. Supersedes point 4 of ADR 0030 in part.

## Context
ADR 0030 point 4 declines a result as a source's rows unless every column is a column of the table or a key under
one of its attribute columns. The owner ran, in Explore, a `SELECT timestamp, message, env, status, app, level,
log_id, JSONExtractRaw(toString(attrs.pricing), 'unitPrice') AS unitPrice FROM telemetry.logs …`: the one
computed column made the result *no source*, and a click on a row showed the row's own values instead of the line.
The rule was there for a `GROUP BY`, a join and an alias, which may not be rows of the table at all.

## Decision
1. **A result that carries every column that identifies a row** — the source's instant and the table's declared
   key (ADR 0030 point 5) — **is that source's rows whatever else it carries** (owner: "deve contenere tutta la
   chiave"). Without the whole key, point 4 of ADR 0030 holds as it was.
2. **The panel shows the line's real columns** (owner): a computed column is not carried beside the line read; the
   line replaces the row's own values as before (ADR 0030 point 2).

## Consequences
- The row statement looks a line up by the table's own columns only (`LogSql.row`), so a computed column under a
  name of its own adds no condition and needs no change there.
- A `GROUP BY` over the whole key, or a join that selects it, is now read as rows of the table: the line opened is
  a line of that table with that key, the standard the logs page and ADR 0030 point 5 hold themselves to, and with
  the same limit that a key rarely tells two rows of one instant apart.
- A `GROUP BY` without the whole key still detects nothing, so the panel never asks a grouped result for columns
  that would make no sense in it.
