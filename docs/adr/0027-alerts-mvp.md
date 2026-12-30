# 0027 — Alerts MVP: conditions, issues, email and Slack

**Status:** accepted (2026-10-21, owner decisions of that day); §5 refined by 0028 (failures told when confirmed). Specified in contract 09; milestone M19.

## Context
The owner asked for an alerting system like New Relic's. A **condition** runs a query on a schedule and compares it
with a threshold for some time. A breach opens an **issue**. The **policy** the condition belongs to says how issues
are grouped and where they are notified: email and Slack to begin with. An open issue must not notify again for the
same event. Every notification carries a way to close the issue. Slack posts are updated, or replied to in their
thread, rather than posted again. The condition editor shows the query's chart, marked where the condition would
have triggered, over a time range the user picks.

## Decision
1. **Signals.** A condition's query returns a time, a value and optional group columns. Each distinct group is a
   **signal**, evaluated on its own (one per host, for example). A query without group columns has one signal.
2. **Issue grouping is set on the policy:** one issue per policy, one per condition, or **one per condition and
   signal**.
3. **Threshold.** The operators are above, at or above, below, at or below, equal and not equal, against a constant.
   There is one severity, critical. Warning thresholds are not in the MVP.
4. **Duration modes, both of them:** *for at least* N minutes (every bucket in the span breaches) and *at least once
   in* N minutes (any bucket does).
5. **No data** is a choice on each condition: *ignore* (the default), *open an issue*, or *close the issue*. A
   **failing evaluation** (the database unreachable, a timeout, a refused statement) never opens or closes an issue
   by itself. It shows on the condition and sends one "evaluation failing" notification, and one more when the
   evaluation works again.
6. **Closing.** Anyone who can log in can close an issue. Closing is a POST from the issue page in Ikken.
   Notifications link to that page through `IKKEN_PUBLIC_URL` and **never to a URL that closes on GET**: mail
   scanners and Slack's link unfurling fetch links on their own.
7. **Auto-close**, both kinds:
   - **On recovery.** A toggle on the policy: the issue closes when all its signals have been fine for the
     condition's duration.
   - **Maximum age.** The issue is force-closed. If the breach goes on, the next evaluation opens a new one.

   Closing, by hand or automatically, is notified.
8. **Slack goes through a bot token and `chat.postMessage` to a channel ID**, not an incoming webhook, because only
   the API answers with the message's `ts`. The `ts` is kept for each issue and destination. Later events edit that
   root message (`chat.update`) and reply in its thread (`thread_ts`). Slack's interactive buttons are left out: they
   need Slack to reach Ikken over public HTTPS, which a LAN install does not have.
9. **Destinations** (a Slack bot token with a channel, an email recipient list) are administered once, by admins,
   and policies refer to them. A Slack token is a secret, encrypted with the master key like a connection password
   (ADR 0016). Email goes through the SMTP server of ADR 0023.
10. **Roles.** Editors and admins author policies and conditions, in the UI and **over MCP**. Every role can see
    issues and close them.
11. **The editor preview runs the same evaluator** as the scheduler, over the range picked. What the chart marks is
    what would have fired. (As built, contract 09 §3: it evaluates at every window boundary, so with an `interval`
    longer than the window it can mark a breach that falls between two scheduled runs.)
12. **The query buckets.** A condition's SQL groups by `{{interval_seconds}}` (the condition's window) and
    returns one row per bucket and signal, as a dashboard panel does. The server reads the rows and never
    aggregates, so a condition has no aggregation setting: avg, sum or p95 are written in the SQL (owner, Q2 of
    contract 09).
13. **One scheduler per install.** Evaluation runs inside the server process. Two server processes on one internal
    store would evaluate and notify twice. This is named, and not prevented, in the MVP.

## Consequences
- Alert queries are a new kind of query, `alerts`, with their own row limit and timeout, set per connection like
  the others (contract 03 §5).
- A Slack destination needs a Slack app installed in the workspace, with `chat:write`, and the bot invited to the
  channel. The user documentation explains the setup.
- A notification is written down **before** it is sent and marked once it went out, so a restart does not post twice.
  The price: a send cut off by a crash is retried, and Slack may already have shown it once.
- **Not in the MVP:** acknowledging, muting and maintenance windows, warning severity, escalation, webhook and
  PagerDuty destinations, Slack buttons, reminders while an issue stays open, and several server processes sharing
  one scheduler.
