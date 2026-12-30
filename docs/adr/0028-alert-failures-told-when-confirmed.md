# 0028 — An evaluation failure is told only when the next evaluation fails too

**Status:** accepted (2026-10-26, owner) — refines 0027 §5. Specified in contracts 09 §3–§4 and 04 §5.

## Context
ADR 0027 §5 sent "evaluation failing" on the first failed evaluation, and "evaluated again" when one worked. On the
production install, on the night of 2026-10-25/26, two conditions each failed once with a ClickHouse connection error
that ended after 46 ms and 2 ms, and worked a minute later: four Slack messages, none calling for action. The
client's text ("Query request failed (attempt: 1, duration: 2ms, queryId: …)") did not say why, because Ikken kept
only the outermost message. A failure that fast, cleared at the next run, fits a pooled keep-alive connection the
server or a proxy had already closed; the cause was not kept, so this is not confirmed.

The owner: *"I would not even send a slack alert for the first attempt if a following attempt is successful"*, and
left the details to the implementation (*"do the best"*).

## Decision
1. **A first failure is not told.** It marks the condition failing (shown in Ikken at once) and brings the next
   evaluation forward to 30 s after this one started, the shortest `interval`, so a condition evaluated hourly is
   not an hour late to tell a real outage.
2. **The second failure in a row is told** (`evaluation_failing`, with its message). "Evaluated again" is told only
   after a failure that was told; a failure cleared by the next evaluation tells nobody and leaves no event.
3. **No new column.** A failure is confirmed when the condition's `last_evaluated_at` is later than its
   `failing_since`; the first failure sets both to the same instant.
4. **ClickHouse sends a request once more at once** when it got no answer for a reason of the connection (an
   `IOException` before the response, not a socket timeout, no server error). The client's own retries stay off:
   they would also repeat queries the server refused. Queries are read-only, so a duplicate is harmless.
5. **A connection failure names its cause**: the client's text, then the deepest cause's message.

## Consequences
- A real outage is told about 30 s later than before; a blip shorter than that is told to nobody.
- The resend of 4 covers dashboards and Explore too, not only alerts.
- PostgreSQL connections get no resend: HikariCP validates a pooled connection before handing it out.
  *Not verified on a real failing PostgreSQL.*
