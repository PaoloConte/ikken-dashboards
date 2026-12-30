# 10 — Alerts: notifications, HTTP, MCP and UI

**Status:** split out of contract 09 on 2026-11-13 (it had grown past ~300 lines); the text is unchanged. Contract 09
keeps what alerts are and how they are judged: entities, the query, evaluation and the issue state machine. This one
says how they reach people and clients. Question numbers (Q8, Q16…) are contract 09 §9's.

## 1. Notifications (was contract 09 §5)

Every event of contract 09 §4 marked "notified" makes one Notification row per destination of the policy, in state `pending`,
in the **same transaction** as the state change. The sender (`NotificationSender`, started by `main`) sends them
oldest first, every 5 s.
- **Order:** a row waits while an earlier row of the same issue and destination is pending, so threads keep their
  order. A destination's rows of no issue (an evaluation failing, then recovering) are one such thread too. Rows of
  one decision share their time, and their `position` (V22) keeps their order.
- **Failures:** whatever goes wrong with one row costs that row an attempt, never the rows behind it. A root a Slack
  attempt posted is kept on the row even when its thread reply then fails, so the retry rewrites it rather than
  posting another.
- **Retries:** after 30 s, then 2 min, then the row is `failed`; a deleted destination or a missing event fails it at
  once. The issue timeline gets `notification_failed` ("<destination>: <error>"), which notifies nobody. A mail
  server's own words name recipients and hosts, so the timeline says only that it refused; the row and the log keep
  them. A row of no issue, or of a deleted policy, fails in the log only. Retry times are kept in memory, so a
  restart retries at once.
- **Accepted:** two decisions in the same millisecond order by id; a store failure after a send resends it.
- **Crashes:** a restart resends what is still `pending`, so a crash between the send and the mark posts twice
  (ADR 0027).

Content, in English: the event, the conditions' descriptions, the issue's severity, the policy, the breaching
signals with their last value and time (while open), each condition's rule ("> 50 for at least 10 min"; "sum of the last 1 h > 50 …" with a sliding window; prefixed by
its name only when the issue has several), when the issue opened and closed and after how long, and the **issue link**
`IKKEN_PUBLIC_URL/alerts/issues/{id}`. An issue's conditions are its own, those of its `opened` / `signal_breached`
events (a closed issue has no signals left) and those of its signals. Email writes times in UTC
(`2026-10-25 17:52 UTC`). The texts are read when the row is sent, so they
show the issue as it is then. No link closes anything (ADR 0027 §6). Without `IKKEN_PUBLIC_URL` the message says
there is no link. An event of no issue (`evaluation_failing` / `_recovered`) is a message of its own.

**Slack** (`mrkdwn`, unfurling off). A **root** is a top-level section block — a square in the severity's colour
(`:large_red_square:` critical, `:large_orange_square:` warning, `:large_blue_square:` info) and the title in bold,
kept once closed so the message stays the record of an issue (owner, 2026-10-27), then on a line of its own the
**mentions**: the Slack IDs of the destination's options that the issue's policy chose, read when the row is sent
(`<@U…>` for a user, `<!subteam^S…>` for a user group; owner, 2026-11-23) — and one secondary attachment whose
bar is the severity's colour (`#D92D20`, `#F79009`, `#2E90FA`; `#12B76A` once closed) holding: a section per
description; the breaching signals (the first 10, then "…and N more") or, closed, `:white_check_mark:` and how and
after how long it closed (the `closed` thread line starts with it too); a context block with the severity, the policy,
the rules (after "Rule: ": an element starting with `>`, even escaped, is a quote to Slack), the times and the link. Its `text`, which with blocks only notifications show, is "Open, critical:
<title>", followed by the mentions. Only the root tags them, for every issue whatever its severity: Slack notifies a
mention when the message is posted, not when `chat.update` rewrites it, so they are told when the issue opens (and
when a root that is gone is posted anew); thread lines tag nobody (owner, 2026-11-23). Times are Slack date tokens (`{date_short_pretty} {time}`, the reader's zone) with the UTC time as
fallback. Texts longer than Slack's 3000 characters are cut with "…". The link is a mrkdwn link, not a button: a
`url` button still sends an interaction payload, and Ikken has no interactivity endpoint to answer it. Thread lines
and events of no issue are plain `text`; `:x:` begins an `evaluation_failing` line, `:white_check_mark:` an
`evaluation_recovered` and a `closed` one, so that bad and good news tell apart at a glance. The
`evaluation_failing` and `evaluation_recovered` lines give the condition's name in bold and end, on a line of their
own, with a mrkdwn link "Go to condition" to `<IKKEN_PUBLIC_URL>/alerts/conditions/<id>` (none when the condition is
deleted or the URL is not set; owner, 2026-12-17). A name or title in bold is trimmed, and left plain when it holds
a `*`, which mrkdwn cannot escape. `chat.update` sends `blocks` and `attachments` always, empty when there are
none, as Slack keeps the old ones otherwise.
- **`opened`:** `chat.postMessage` of the root (the issue's state). Its `ts` is stored on that row: only rows that
  posted a root keep a `ts`, and the latest one is the root.
- **Every later event:**
  - `chat.update` rewrites the root with the issue as it is now;
  - `chat.postMessage(thread_ts)` posts one line for the event;
  - except `signal_recovered` (Q8), which only rewrites the root. `closed` does both.
- **A root that is gone** (`message_not_found`), or that was never posted, is posted anew, and the event's line goes
  under it.
- **Errors:** Slack's `ok: false` code is the row's error; `429` is `rate_limited`.

**Email.** One message per event, to every recipient, with the subject `[Ikken] <issue title>` for the whole issue.
Each message's `Message-ID` is `<notification id@ikken.alerts>`. Later ones carry `In-Reply-To` / `References`
pointing at the issue's first sent message, so mail clients thread them.

**Send a test** (`POST …/destinations/{id}/test`) posts a fixed message, followed by the Slack IDs of every option
of a Slack destination, and stores nothing. A mail server's refusal
is `502 mail_error`, and Slack's is `502 slack_error`, with Slack's code.

## 2. HTTP API (was contract 09 §6; built in M19; contract 06 §3 lists them)

| Route | Role |
|---|---|
| `GET /api/alerts/destinations` | admin; editors get ids, names, kinds and options' ids and names only (§4) |
| `POST /api/alerts/destinations`, `GET/PUT/DELETE …/{id}` (`PUT` and `DELETE` take `?confirm=true`), `POST …/{id}/test` | admin |
| `GET /api/alerts/policies`, `GET …/{id}` | every role |
| `POST/PUT/DELETE /api/alerts/policies…` | editor+ |
| `GET /api/alerts/conditions` (all, by name), `GET …/{id}`; a policy has no list of conditions (Q16) | every role |
| `POST/PUT/DELETE /api/alerts/conditions…`, `PUT …/{id}/enabled` | editor+ |
| `POST /api/alerts/conditions/preview` | editor+ (it runs SQL the caller wrote, ADR 0012) |
| `GET /api/alerts/conditions/starter?connection=` — the starter query of §4 for that connection's database | editor+ |
| `GET /api/alerts/issues?state=&condition=` (not by policy, Q16), `GET …/{id}` (with its events) | every role |
| `POST /api/alerts/issues/{id}/close` | every role |
| `GET /api/alerts/issues/{id}/rows-queries` — per condition, the queries of its rows (§4 *Show logs*) or a `refusal` | editor+ |

Field errors (contract 06 §5, as built; a definition's paths are under `definition.`):

| Code | Where |
|---|---|
| `blank`, `too_long`, `invalid_value` | definition fields and names; `window_seconds` must be one of the allowed values |
| `out_of_range` | `duration_seconds` (window–86400), `interval_seconds` (30–3600), `delay_seconds` (0–3600) |
| `too_small` | `max_age_seconds` (3600) |
| `too_many` | `group_columns` (10), `email_recipients` (50), `options` (20); param `max` |
| `not_multiple_of` | `duration_seconds`, param `field` = `window_seconds` |
| `range_too_long` | `range` of a preview, param `max_days`; a bad range itself is `time_range.*` (contract 03) |
| `required_when`, `not_allowed_when` | `gap_fill_value` against `gap_fill`; a destination's fields against its `kind` (`options[i].slack_id` for Slack, `options` for email) |
| `column_not_in_result`, `wrong_column_type` | the field naming the column. On save the query runs once as kind `alerts`, over the span an evaluation would judge now; a query error is answered as itself, and bad rows do not stop the save |
| `unknown_policy` | `policy` of a condition: no such policy, also when it is deleted while the save runs |
| `immutable` | a destination's `kind` |
| `invalid_id` | `slack_bot_token`, `slack_channel_id`, `options[i].slack_id` |
| `duplicate_id` | `options[i].slack_id`, `options[i].id`; param `first` |
| `unknown_destination` | `destinations[i]` of a policy |
| `unknown_option` | `options[i].id` of a destination; `options.<destination id>[i]` of a policy |
| `not_a_policy_destination` | `options.<destination id>` of a policy that does not send there |
| `taken` | `name` of a policy or a destination; `options[i].name` |
| `alert_result_shape` | `definition.sql` on preview, with the row-naming message |
| `empty`, `invalid_email` | `email_recipients` (none given), `email_recipients[i]` |

An email destination with no mail server configured and turned on is `409` (`MAIL_NOT_CONFIGURED`).
Deleting a destination that policies use needs `?confirm=true`, like a connection that dashboards use. Without it the
answer is `409`, naming the policies; with it, the destination leaves them. Saving one without options that policies
chose is the same: `409` naming them in `details.alert_policies`, and with `?confirm=true` they lose those options.

## 3. MCP tools (was contract 09 §7; built in M19; contract 05 §3 lists them)

`list_alert_policies` (with the destinations by id, name, kind and options by id and name), `get_alert_policy` (the policy alone),
`create_alert_policy`, `update_alert_policy`, `list_alert_conditions` (all, each naming its policy), `create_alert_condition`,
`update_alert_condition` (which may change its `policy`),
`preview_alert_condition` (a compact answer: per signal the bucket count, min, max and last value, and the breach
spans), `list_issues`, `close_issue`. Editors author, as over HTTP. Destinations are not managed over MCP: their
names are listed so that a policy can name them, and `DestinationService.names` gives editors those three fields
only. The authoring guide has an "Alerts" section.

## 4. UI (was contract 09 §8; built in M19; contract 07 §5c)

Issues (the landing page of Alerts), the issue page with Close, Conditions (all, each showing its policy as a
setting, and New condition; no policy filter, owner 2026-10-22) and the condition editor (its policy a select), Policies and the policy page (its settings only:
a policy holds no conditions, Q16), the issue page linking the conditions that triggered it, and Admin → Alert destinations with "Send a test". Pages, routes and layout are specified in contract 07 §5c.
- **The condition editor's preview:** one series per signal, the threshold line, and the breach spans shaded. The
  range picker is the one dashboards use.
- **Investigate** (owner, 2026-10-27), on the issue page, for editors and admins, per condition of the issue: *Preview
  this issue* opens the condition's editor with the preview run over the issue's range; *Open in Explore* hands its
  SQL to Explore over that range with `{{interval_seconds}}` written as the condition's window, so it buckets as
  evaluations did. The range (`alertInvestigationRange`): from the duration (plus `lookback` − `window`) before `opened_at`, to `closed_at` or
  now, each widened by max(duration, 30 min); never past now, at most the preview's days, keeping the start. Both use
  the condition as it is now (an edit keeps its issues, Q7), which the panel says.
  For a condition with a sliding window, the panel adds that Explore charts the query's buckets before the rollup,
  and that *Preview this issue* shows the values compared with the threshold (owner, 2026-11-13, ADR 0032).
  *Show logs* (owner, 2026-11-06, ADR 0031) opens in Explore the condition's query rewritten as one of its rows —
  its `FROM` and `WHERE` verbatim, `SELECT *` — on a log source's table its key columns and those the condition
  names —, each group value an equality — over the same range: every signal's
  rows from the panel, a signal's own from its row of the breaching signals. A query it cannot rewrite leaves the
  button disabled, the reason beside it. Both Explore buttons run their query on arrival (owner, 2026-11-06).
- **Starter query and hint** (owner, 2026-10-21), because the query buckets by itself (contract 09 §2): an empty editor gets the
  chosen connection's starter (`GET …/conditions/starter`, written with `SqlWriter.timeBucket`; `my_table`, `ts`
  and `avg(value)` are stand-ins, the columns `t` and `value`), replaced on a connection change only while
  untouched. The query panel's description is the hint; a contract 09 §2 failure in the preview shows its row-naming message;
  MCP clients get the same in the authoring guide.
- **A connection that no longer exists** stays selected, as an option marked missing, with a hint.
- **Destinations for editors:** the destination list (`GET /api/alerts/destinations`) answers editors with ids,
  names and kinds only, for the policy form.

## 5. Open questions

Nothing is open. The settled ones are listed in contract 09 §9.
