# 09 — Alerts

**Status:** decided 2026-10-21, built in M19 and reviewed twice (2026-10-22). Decided inputs: ADR 0027 and the
owner's answers; the questions of §9 are all settled (for Q10 the owner left the choice to us).

A **condition** says what is wrong: a query, how its rows become buckets, and a threshold held for a time. A
**policy** says what to do about it: how breaches are grouped into issues, how issues close, and who is told. An
**issue** is the thing people see and close.

## 1. Entities

### Destination (admin-managed)
| Field | Rule |
|---|---|
| `id`, `name` | Name unique, at most `MAX_NAME_LENGTH` |
| `kind` | `email` or `slack`; fixed once saved (`immutable`): its pending rows were written for it |
| `email.recipients` | 1 to 50 addresses. Sent through the SMTP server of ADR 0023; with no mail server configured, saving is refused |
| `slack.bot_token` | `xoxb-[A-Za-z0-9-]{1,250}` after trimming, encrypted with the master key (ADR 0016), never returned: reads say only whether it is set |
| `slack.channel_id` | `[CG][A-Z0-9]{1,40}` after trimming: an ID, not a name (names change, and `chat.update` needs the ID) |
| `options` | What a policy may choose for this destination, 0 to 20, each an `id` the server gives (opaque: a save that names an option by `id` keeps it, one without makes a new one) and a `name`, unique. What an option does is the destination's own, and a policy knows only its id and name (owner, 2026-11-23). A **Slack** option is a person to tag: `slack_id`, `[UWS][A-Z0-9]{1,40}` after trimming, unique, a user (`U…`, `W…` on Enterprise Grid) or a user group (`S…`), tagged in an issue's root by the policies that chose it (contract 10 §1). Email has no options. Editors read `id` and `name` only |

"Send a test" posts a fixed message, tagging every option of a Slack destination, and answers Slack's or the mail server's own error.
Saving a destination without options that policies chose needs `?confirm=true`; without it the answer is `409` naming
those policies, and with it they lose those options.

### Policy (editor+)
| Field | Rule |
|---|---|
| `id`, `name` | Name unique |
| `grouping` | `per_policy`, `per_condition`, `per_signal` (one issue per condition and signal) |
| `close_on_recovery` | Boolean, default `true` |
| `max_age` | A duration; the issue is force-closed after it. Default 24 h, minimum 1 h, `null` = never |
| `destinations` | Destination ids; an empty list is allowed (issues still open, nobody is told) |
| `options` | By destination id, the ids of the options chosen for it among that destination's `options`; only destinations in `destinations`. A destination left out has none chosen, so a Slack destination tags nobody for it |
| `enabled` | A disabled policy evaluates none of its conditions |

### Condition (editor+), on its own, referring to one policy (Q16)
| Field | Rule |
|---|---|
| `id`, `name`, `enabled` | |
| `description` | Plain text, at most 2000 characters, stored trimmed; blank = none (`null`). Shown in every notification and on the issue page (owner, 2026-10-26) |
| `severity` | `critical`, `warning` (default), `info`. Shown in notifications and on the pages; it routes nothing. An issue's severity is the most serious of its conditions' (owner, 2026-10-26) |
| `policy` | The id of an existing policy: how its breaches become issues and who is told. Required, changeable (§4) |
| `connection` | Id or slug (ADR 0024) |
| `sql` | Read-only SQL through the unchanged pipeline (contract 03). See §2 for the columns it must return |
| `value_column`, `time_column`, `group_columns` | Names of result columns, each at most `MAX_NAME_LENGTH`; 0 to 10 group columns |
| `window` | Bucket size, bound as `{{interval_seconds}}`; the query buckets by it (§2). Allowed values 1 m, 5 m, 10 m, 15 m, 30 m, 1 h (10 m and 30 m: owner, 2026-10-22) |
| `operator` | `above`, `at_or_above`, `below`, `at_or_below`, `equal`, `not_equal` |
| `threshold` | A number |
| `mode` | `for_at_least` or `at_least_once` |
| `duration` | A whole multiple of `window`, from one window to 24 h |
| `no_data` | `ignore` (default), `open`, `close` |
| `gap_fill` | `none` (default), `last_value`, `static`: what a missing bucket of a signal with data counts as (§3, step 4) |
| `gap_fill_value` | The value of a `static` fill; required by it (`gap_fill_value_required`), refused otherwise |
| `lookback_seconds` | A sliding window (§3, ADR 0032): a whole multiple of `window`, more than one window; `lookback` − `window` + `duration` at most 24 h, what a plain condition may read (owner, 2026-11-13). Absent = none |
| `rollup` | `sum`, `min` or `max`: how the lookback's buckets combine. Required by `lookback_seconds`, refused without it |
| `interval` | How often it is evaluated. Default 1 m, 30 s to 1 h |
| `delay` | How far behind now the evaluated span ends, for data that arrives late. Default 2 m, at most 1 h |

### Issue
`id`, `policy`, `condition` (absent for `per_policy`), `signal` (the group values, for `per_signal`), `state`
(`open` / `closed`), `opened_at`, `closed_at`, `close_reason` (`user`, `recovery`, `max_age`, `no_data`), `closed_by`
(the user, for `user`),
`title` ("<condition> <operator> <threshold>", plus the signal values for `per_signal`), and the **signals** currently
breaching inside it. Each signal has the value and time that last breached; both are absent for a signal that
breaches by having no data (`no_data: open`).

### IssueEvent (append-only timeline)
`opened`, `signal_breached` (a new signal joins an open issue), `signal_recovered`, `closed`, `evaluation_failing`,
`evaluation_recovered`, `notification_failed`. Each has a time, the condition and signal it concerns, and the
values.

### Notification
One row per (issue, destination) and event sent: `status` (`pending`, `sent`, `failed`), the attempt count, the
error, and for Slack the `channel_id` and the **root `ts`**, kept only on a row that posted a root: the issue's root is
that of its latest such row (contract 10 §1).

## 2. What a condition query returns

**The query buckets by itself**, as a dashboard panel does: it groups by `{{interval_seconds}}` (= `window`) and
returns **one row per bucket and signal**. The server reads the rows and never aggregates. How a bucket's rows
become one value (avg, sum, p95…) is the author's SQL.

Every row has the bucket's time (`time_column`, an instant), its value (`value_column`, a number), and zero or more
group columns, whose string values together are the **signal key**. At most 100 signals per condition. Above that
the evaluation fails with a message that names the limit, rather than silently dropping signals.

A row that does not fit this shape **fails the evaluation**, and the message names the row (its signal key and
time). There are four cases:
- two rows for the same bucket and signal;
- a time that is not on a `window` boundary;
- a time outside `[from, to)`;
- a null value.

Also failing, as built (M19): a null time; a time column that is not a `datetime` or a value column that is not a
number; a column the condition names that the result lacks; and a null in a group column (Q11, owner 2026-10-21),
which does not become a signal of its own.

A window boundary is a whole multiple of `window` since the epoch, in UTC. That is where the datasources' own
bucketing (`SqlWriter.timeBucket`, the starter of contract 10 §4) puts a bucket.

Nothing is dropped or snapped, so a query that is wrong says so instead of alerting on part of its data. The failure
follows §4 "evaluation failing".

The query runs as kind `alerts` (new `QueryKind.ALERTS`; defaults 30 s, 10 000 rows), with the
connection's own limits (contract 03 §5). A result cut by the row limit **fails** the evaluation: a partial result
could hide a breach.

The built-ins `{{from}}`, `{{to}}` and `{{interval_seconds}}` are bound per evaluation (§3). `{{timezone}}` is
`UTC`: there is no user behind a scheduled run.

## 3. Evaluation

Every `interval`, for each enabled condition of an enabled policy, over each pending span, oldest first.

**Pending spans** (ADR 0037, owner 2026-11-27). The condition keeps `evaluated_to`, the end of the last span judged.
The current span is that of step 1. Before it come those that runs on time would have judged since `evaluated_to`
and none did (a failed query, a restart, a late run): ends `evaluated_to` + n × step, where step is `interval`
rounded up to whole windows, ending at most 1 hour before the current one. Each runs its own query and goes through
every step below, so a breach that has ended meanwhile opens its issue and closes it, both told. A failure stops
there, leaving that span and the later ones pending. Saving another definition or policy, or turning the condition
or its policy off or on, clears `evaluated_to`.

1. `to` = now − `delay`, truncated down to a multiple of `window`; `from` = `to` − `duration`. Both are bound into
   the query as `{{from}}` and `{{to}}`, with `{{interval_seconds}}` = `window`. With a sliding window `{{from}}` is
   `from` − (`lookback` − `window`), and §2's range check uses that read range.
2. Run the query. A failure → §4 "evaluation failing". Nothing else changes, and issues stay as they are. A first
   failure brings the next evaluation forward to 30 s after this one started (the shortest `interval`), so that it
   is confirmed or cleared soon whatever the condition's `interval` (ADR 0028).
3. Group the rows by signal key. Each row of a signal is one bucket of `[from, to)`.

   **Sliding window** (ADR 0032): each bucket of `[from, to)` becomes the `rollup` of the signal's real buckets from
   `lookback` − `window` before it up to itself. Under `sum` a bucket with no row adds 0, so every bucket of the span
   has a value, and a known signal with no row in the read range is judged at 0 instead of following `no_data`;
   it is still silent for step 5's forgetting, and leaves its issue after 24 h with the `no_data` close reason. Under `min` and `max` a bucket whose lookback has no row stays missing. The steps below see the rolled
   buckets.
4. Each bucket breaches when `value <operator> threshold`. A signal **breaches** under `for_at_least` when every
   bucket of the span exists and breaches, and under `at_least_once` when any bucket does. Under
   `for_at_least` a missing bucket counts as not breaching: a gap breaks the streak. A count that should alert must
   return 0, not nothing, or the condition must fill gaps.

   **Gap filling** (owner, 2026-10-21, as New Relic's) comes before the comparison. It only covers a signal with at
   least one real bucket in the span: a signal with none has no data, and step 5 decides.
   - `none`: the bucket stays missing.
   - `static`: the bucket counts as `gap_fill_value`. Under `at_least_once` a fill above the threshold is a breach
     of its own.
   - `last_value`: the bucket counts as the signal's latest **real** bucket before it. When the gap opens the span,
     that bucket comes from an earlier evaluation. Each evaluation keeps, per signal (`alert_signal_states.recent_buckets`),
     the latest real bucket before its span and the real buckets in it. The next evaluation reads those **before its
     own span** with its result; inside the span the result alone speaks, so a bucket the query no longer returns is
     gone. With nothing kept (a new signal, after a restart of the condition), the gap stays a gap. The preview
     carries values within its own range only.
5. A signal **with no rows** in the span follows `no_data`: `ignore` leaves its state as it was; `open` counts as a
   breach; `close` counts as recovered. The signals an evaluation knows are those its result has and those the last
   one kept. A signal that is neither breaching nor in the result is forgotten, and so is one with no rows for 24 h,
   whatever `no_data` says: it recovers (`no_data` close reason), so a host gone for good does not stay breaching
   forever. Saving a condition with other SQL, group columns, `lookback` or `rollup` drops its signal states: the old signals leave their
   issues at the next evaluation.
6. A signal **recovers** when it was breaching and **no bucket of the span breaches**, in both modes: it has been
   fine for the condition's duration (ADR 0027 §7). Under `for_at_least`, a signal that stops meeting "every bucket"
   but still has breaching buckets has neither breached anew nor recovered: it stays in its issue.
7. Hand the breaching and recovered signals to the issue state machine (§4), **breaches first**, so that a signal
   joining an issue keeps it open while another of its signals recovers in the same evaluation. Only a breach this
   evaluation saw (a breaching verdict, or no data under `open`) opens or joins an issue. A signal breaching only
   because nothing decided otherwise (step 6's partial span, or no data under `ignore`) stays in the issue it is in,
   and opens none after that issue was closed by hand or by `max_age` (found in the M19 review).

Every failed evaluation is logged, the first too, as is a run that catches up.

Evaluations of one condition never overlap. If one is still running when the next is due, the next waits for a tick
after it ends, and the wait is logged. An evaluation that finds its condition edited while it ran records nothing.

**As built (M19, `AlertScheduler`).** It ticks every 5 s, each tick also applying `max_age`; a failed tick is logged
and the next retries. A condition is due `interval` after its last evaluation **started** (after a restart, the
stored `last_evaluated_at`). `main` starts it, the server tests do not. A failure's message is the database's own
where there is one, else a short text ("The query timed out"). A connection failure names its cause after the
client's text (ClickHouse: "Query request failed (attempt: 1, …): The target server failed to respond"). ClickHouse
sends a request that got no answer for a reason of the connection once more at once (contract 04 §5).

**Preview** (`POST /api/alerts/conditions/preview`) takes a condition definition (saved or not) and a range of at
most 7 days, 3 with a 1-minute window (`range_too_long`), so one signal's rows fit the row limit. It answers the
per-signal bucket series, the threshold, and the spans where the condition **would have been breaching**: the same
code as the scheduler, run at **every window boundary** of the range, so a breach between two runs of a long
`interval` still shows (the scheduler may then differ: accepted). A signal is judged from its first row on (under
a `sum` rollup, from the range's start, at 0). Kind:
`explore` limits (it is a person waiting); a cut result fails, as in §2.

## 4. Issue state machine

The **grouping key** of a breach is `(policy)`, `(policy, condition)` or `(policy, condition, signal)`, by the
policy's `grouping`. At most one issue is **open** per key.

| Event | Open issue for the key? | Effect | Notified |
|---|---|---|---|
| Signal breaches | no | Open an issue with this signal | `opened` |
| Signal breaches | yes, signal not in it | Add the signal | `signal_breached` (thread reply, root updated) |
| Signal breaches | yes, signal in it | Update its last value only | nothing |
| Signal recovers | yes | Remove the signal; if none is left and `close_on_recovery`, close (`recovery`) | If the issue stays open: `signal_recovered`, **the Slack root updated only** (contract 10 §1); else `closed` |
| `max_age` passes | yes | Close (`max_age`); a breach still going on opens a new issue on the next evaluation | `closed` |
| A user closes | yes | Close (the user) | `closed` |
| Evaluation fails, first time | — | Mark the condition failing (since now, with the message) | nothing |
| Evaluation fails again | — | Keep the mark, the message updated | the second failure in a row only: `evaluation_failing` (its message), to the policy's destinations |
| Evaluation works again | — | Clear the mark | `evaluation_recovered`, only if `evaluation_failing` was told; else nothing |

A failure the next evaluation does not repeat (a dropped connection, a server restarting) shows on the condition
while it lasts and is told to nobody (ADR 0028). "Told" is read from the condition: a failure is confirmed when its
`last_evaluated_at` is later than its `failing_since`, which the first failure sets to the same instant.

With `close_on_recovery = false` an issue whose signals all recovered stays open, showing none breaching, until a
user closes it or `max_age` does.

A signal that breaches again after its issue was closed opens a **new** issue. Closing by hand does not mute the
condition: the next evaluation whose verdict is a breach opens a new issue.

Editing a condition while an issue is open leaves the issue open, and the next evaluation, under the new
definition, decides. Disabling or deleting a condition closes its issues (`closed_by` = the user) with a `closed`
notification. A `per_policy` issue that also holds other conditions' signals only loses the condition's signals,
and closes only if none are left. Changing a condition's `policy` withdraws it from the old policy's issues the same
way, in the transaction that saves it; the next evaluation opens issues under the new policy (Q16). A policy that
conditions refer to cannot be deleted: `409` names them (`alert_conditions`), to be pointed elsewhere or deleted
first. Deleting one that none refer to closes its open issues (`closed_by` = the user), each with a `closed`
notification (Q12).

Closing an issue that is already closed changes nothing, tells nobody, and answers the issue as it is.

A withdrawn condition's signals leaving a shared `per_policy` issue that stays open are told as `signal_recovered`,
with the message "condition withdrawn": the Slack root is updated, and no email goes out (Q8). Its signal states are
dropped and its failing mark cleared, so enabling it again starts afresh.

Changing a policy's `grouping`, or disabling it, closes its open issues (`closed_by` = the user), each with a
`closed` notification (Q13). After a grouping change, a breach that goes on opens a new issue under the new grouping
at the next evaluation. A rename or any other change closes nothing, and neither does an update refused for its
name.

**As built (M19, `IssueService`).** Every decision is taken in one store transaction (`AlertStore.change`). That
transaction reads the policy, its destinations, conditions, open issues and signal states, then writes the issues,
events, notification rows and signal states the decision makes. A user's close and an evaluation therefore never
interleave, and every notification row is written with its event (contract 10 §1). Grouping keys are `policy:<id>`,
`condition:<id>` and `signal:<condition id>:<signal as sorted JSON>`.

## 5–8. Notifications, HTTP API, MCP tools, UI

Moved to contract 10 on 2026-11-13: §5 is its §1, §6 its §2, §7 its §3, §8 its §4. References to "contract 09 §5–§8"
in code and older notes mean those.

## 9. Open questions

Nothing is open. Settled and folded into the text above: Q1–Q11 (2026-10-21: the §1 defaults, bucketing by the
query, 100 signals, email threading, condition edits Q7, the Slack-only recovery line Q8, bad rows failing Q9/Q11,
the Q10 defaults picked by us); Q12–Q13 (closing rules of §4, each written in one transaction); Q14 (the §1 maxima
and the preview range); Q15 (a connection that conditions query is deleted only with `?confirm=true`, and `409` and
`GET …/usage` list them as `alert_conditions`); Q16 (owner, 2026-10-22 and 27: conditions refer to a policy, §1 and §4; a policy holds
no conditions, contract 10 §2–§4); gap
filling; the sliding window (owner, 2026-11-13, ADR 0032); and the fixes of the two M19 reviews (2026-10-22: Slack
patterns, preview audit, signal expiry, the preview's per-window evaluation, hidden mail errors, the new caps).
