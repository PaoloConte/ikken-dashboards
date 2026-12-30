# 0040 — A `sankey` view, defined by paths

**Status:** accepted (2026-12-15, owner). Specified in contract 02 §5.2d. Extends ADR 0014.

## Context
The owner asked for Sankey charts and for how one is defined by a query. A Sankey is weighted flows between nodes.
Two shapes of result fit SQL: one row per **edge** (`source`, `target`, `value`), where the nodes are the values
themselves, or one row per **path** (`step1, step2, …, value`), where a node is a value at its step.

## Decision
1. **Paths** (owner, over edges and over both): `steps` (two or more columns, left to right) and `value`. It is the
   `GROUP BY` an author or an LLM writes anyway, and a node being a value at its step means the flows cannot loop —
   ECharts does not lay out a Sankey with a cycle, and the edges form would have to drop or refuse the flows that
   close one. A journey of fixed length is written as `step1, step2, step3` columns.
2. **A null ends the path** at the step before, so drop-offs need no made-up node.
3. **In Explore and saved queries** (owner): a `ResultChart`, like the donut.
4. **The tooltip only** (owner): no click action for now.
5. **Horizontal only** (owner): no `orient`.
6. **At most 100 nodes** drawn (Claude's number, as 50 lanes for events), the ones with the most passing through.
7. **Drawn with ECharts' `SankeyChart`**; the node's step is its `depth`, so a column is a step even when no path
   reaches the last ones.

## Consequences
- A graph that is not a sequence of steps (accounts sending to one another) cannot be drawn: it would need the edges
  form, an additive change (`source` / `target` beside `steps`, exactly one of the two).
- Nodes are ordered by ECharts' layout, which moves them to cut crossings: the query's order is not kept exactly.
- One more ECharts module in the bundle.
- A new field error code, `too_few` (params `min`), for fewer than two steps.
