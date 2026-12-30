# 0037 — Spans no evaluation judged are judged by the next one

**Status:** accepted (2026-11-27, owner). Specified in contract 09 §3.

## Context
An evaluation judged only the last `duration` before now. With `duration` = `window` = `interval`, each bucket had one
chance: a failed query, a restart or a run drifting past a minute lost it for good. On a production install a
"Webhook error" condition (all three 60 s) opened no issue for a log of 2026-11-26 15:50:03Z that its query matches,
that was in ClickHouse within the second, and that the preview marks. Which of those causes it was is not known: a
single failure left no trace.

## Decision
1. **The condition keeps `evaluated_to`** (V29), the end of the last span judged. Persisted, so a restart or a deploy
   loses nothing.
2. **The next evaluation judges the missed spans first**, oldest first, one query each, as runs on time would have.
3. **An old breach is told like any other**: the issue opens and, if it has ended, closes.
4. **At most 1 hour back.**
5. **Every failed evaluation is logged.** Who is told does not change (ADR 0028).

## Consequences
- After an hour's stop a 1-minute condition makes about 60 queries, one after another, through the connection's queue.
- Notifications of a made-up span are later than the breach; an issue's `opened_at` is when it was opened.
- A span that always fails holds the later ones back until it is more than an hour old.
