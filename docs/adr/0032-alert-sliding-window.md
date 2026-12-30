# 0032 — A sliding window for alert conditions

**Status:** accepted (2026-11-13, owner). Specified in contract 09 §1 and §3.

## Context
A condition's buckets are fixed: on boundaries of `window` since the epoch, and an evaluation judges only buckets
that have closed (contract 09 §2, §3). A condition that counts over an hour therefore needs a 1-hour window, and
its breach is seen only when that hour's bucket closes: up to an hour after the event. The owner's case: declines
per supplier over the last hour, which should alert within minutes of passing the threshold.

Writing the trailing sum in the query itself (a window function over 1-minute buckets, the query reading an hour
before `{{from}}`) works, but every author must get the SQL right, and the evaluator cannot know that a known signal
with no rows has fallen to 0.

## Decision
1. **Two optional fields on a condition**: `lookback_seconds` and `rollup` (`sum`, `min`, `max`). Both absent means
   no sliding window, and nothing changes. `lookback_seconds` is a whole multiple of `window`, more than one window,
   and `lookback − window + duration` is at most 24 h (owner, 2026-11-13): one evaluation reads no more per signal than
   a plain condition may, so a 1-minute window keeps its ~6-signal headroom under the 10 000-row limit rather than
   halving it. `rollup` is required by `lookback_seconds` and refused without it.
2. **The query still buckets by `window`**, as before. The server reads it over `[from − (lookback − window), to)`, so
   `{{from}}` is that much earlier, and each judged bucket's value becomes the rollup of the real buckets from
   `lookback − window` before it up to itself. Everything after (gap fill, modes, duration, no data, recovery) works
   on those rolled buckets unchanged.
3. **Only rollups that are exact from bucket values**: sum, min and max. An average or percentile of buckets is not
   the average or percentile of their rows, so they are left out rather than answered wrongly. An average over the
   lookback is a sum of values divided by a sum of counts: two conditions or a query-side window function.
4. **Under `sum` a bucket with no row adds 0**, so every bucket of the span has a value; and a known signal with no
   row in the read range sums to 0 over all of it and is judged, rather than following `no_data`. A count that has
   fallen silent has fallen to 0. It is still silent: no row of it in the result, so it is forgotten after 24 h like
   a signal with no data, leaving its issue with the `no_data` close reason. Under `min` and `max` a bucket with no
   real bucket in its lookback stays missing, and `gap_fill` and `no_data` decide as before.
5. **Changing `lookback_seconds` or `rollup` drops the signal states**, as other SQL does: the kept buckets a
   `last_value` fill carries in are rollups of the old kind.
6. **Notifications say what is compared**: "sum of the last 1 h > 5 at least once in 1 min".
7. **The investigation range** (preview, Explore, *Show logs* from an issue) widens by `lookback − window`, as a
   bucket now holds the rows of its lookback.

## Consequences
- A 1-minute window with a 1-hour `sum` lookback re-judges "the last hour" every minute: a breach shows within one
  window plus `delay`, instead of up to an hour later.
- The rollup is one pass over the buckets (an exact running sum, a monotonic queue for min and max), so a day's
  lookback over a preview's days stays affordable.
- Each evaluation reads `lookback − window` more rows than the span. With a 1-minute window the span is often one
  bucket, so most of the read is the lookback.
- Under `sum`, the preview draws a signal at 0 from the start of its range, not from its first row.
- The query's `{{from}}` is no longer the start of the judged span. Authors who filter on `{{from}}` and `{{to}}`, as
  told, need no change.
