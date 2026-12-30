# M19 — Alerts MVP — built and reviewed twice (2026-10-22); the owner's look, real Slack and SMTP to come

ADR 0027 and contract 09 (new). Contracts 01, 03, 05, 06 and 07 change with the code, and so do the user
docs (`docs/user/alerts.md`, new). Every question of contract 09 §9 was settled on 2026-10-21, so the milestone
can start.

Owner's ask (2026-10-21): New Relic-like alerts. Policies notify by email and Slack. Open issues are tracked so one
event fires once, grouped per policy or per condition (and, from the owner's answers, per condition and signal).
Notifications link to closing the issue, and issues can also close automatically. Slack's `ts` is kept to update the
post or reply in its thread. Conditions have a query, a window aggregation, an operator against an amount, and a
duration. The editor charts the query with where it would trigger, over a range the user picks.

## Steps
1. **shared**: DTOs for destinations, policies, conditions, issues and events. `QueryKind.ALERTS` (the connection
   form's query-limits panel gets its row from the enum).
2. **store-sql**: migration V20 in both dialects: destinations, policies, policy_destinations, conditions,
   condition_state (failing flag, last run, per-signal state), issues, issue_signals, issue_events, notifications.
3. **core/alert**:
   - `ConditionEvaluator`, pure: rows → per-signal buckets → verdicts, and the preview's breach spans.
   - `IssueService`: contract 09 §4, with the state change and its pending Notification rows written in one
     transaction.
   - `AlertScheduler`: runs conditions through `QueryService.run` as `QueryKind.ALERTS`.
   - `NotificationSender` with an email sender (on `MailService`) and a Slack sender (`chat.postMessage`,
     `chat.update`).
4. **server**: the routes of contract 09 §6. Start the scheduler and the sender loop in `Services.kt`.
5. **mcp**: the tools of contract 09 §7, and an alerts section in the authoring guide.
6. **web**: Issues, the issue page, Policies, the condition editor with the preview chart, its starter query and
   hint (contract 09 §8, from `SqlWriter.timeBucket` through the server), and Admin → Alert
   destinations.
7. **docs/user/alerts.md**: the Slack app setup (`chat:write`, inviting the bot, finding the channel ID).

## As built (2026-10-21, reviews 2026-10-21 and 2026-10-22)
- **shared** `Alerts.kt`: the DTOs of contract 09:
  - destinations (the Slack token as `bot_token_set` only), policies, and conditions (`ConditionDefinition`, the
    durations in seconds);
  - issues, signals and events, and the preview's request and answer.

  `QueryKind.ALERTS` (30 s, 10 000 rows) is labelled "Alerts" / "Avvisi", so the connection form's limits panel has
  its row.
- **store-sql** V20 in both dialects and the matching Exposed tables, `alert_*`, also added to `allTables`, so the
  SQLite → PostgreSQL import copies them:
  - destinations, policies, policy_destinations and conditions;
  - signal_states, what `no_data: ignore` keeps;
  - issues, issue_signals, issue_events and notifications.

  A signal's issue value is nullable, for a breach by no data. No store code reads or writes these tables yet.
- **core** `alert/ConditionEvaluator.kt`, pure:
  - `evaluationSpan`, and `readSignals` (contract 09 §2, every bad row failing and named);
  - `verdict` and `verdicts` (§3: `Breaching` / `Fine` / `Undecided` / `NoData`), and `isBreachingAfter`, the state
    step that the scheduler and the preview share;
  - `breachSpans`, the preview's shading, and `previewSpan`.
- Green:
  - `core` (all; `ConditionEvaluatorTest`, 15 cases, among them the preview agreeing with a scheduler loop over the
    same rows);
  - `shared` (JVM and JS), `mcp`, `:web:compileKotlinJs`;
  - `store-sql` on SQLite (`flywayAndExposedTablesAreInSync` included);
  - `server`, save its Docker-backed suites (the real-database ones and `PostgresStoreTest`).
- **Not run** at first: `store-sql` on PostgreSQL, `SqliteImportTest` and `server`'s Docker-backed suites. They have
  run green since (below). `e2e` has not.
- Q11 (owner): a null in a group column fails the evaluation, as built.
- **Gap filling** (owner, after the first slice): `gap_fill` (`none` / `last_value` / `static`) and
  `gap_fill_value` on the condition, with migration V21 (the two columns and
  `alert_signal_states.recent_buckets`). In the evaluator, `filledBuckets` fills a span and `recentBuckets` is what
  the scheduler keeps per signal for the next evaluation. The verdict judges filled buckets; a signal with no real
  bucket in the span is not filled. 20 evaluator cases are green, among them a scheduler loop that keeps recent
  buckets agreeing with the preview; `store-sql` on SQLite is green with V21.
- **Store and issue state machine** (2026-10-21):
  - `core/alert/Models.kt`: the entities and the `AlertStore` port, with `change(policyId) { state -> changes }`,
    one transaction around each decision;
  - `store-sql` `SqlAlertStore`, and `Store.alerts`;
  - `core/alert/IssueService`: `recordEvaluation` (the §4 table, gap-fill buckets kept per signal), `expireIssues`
    (`max_age`), and `close` (any role, audited `alert_issue_closed`);
  - new actions `VIEW_ALERTS`, `CLOSE_ISSUES`, `MANAGE_ALERTS` and `MANAGE_ALERT_DESTINATIONS` (contract 01 §3).

  Found on the way: kept buckets inside the new span were counted as data, so a host that went silent still looked
  alive. Now only kept buckets before the span count.
  Green:
  - `core` (all; `IssueServiceTest` 13 cases, `ConditionEvaluatorTest` 20);
  - `store-sql` on **both** SQLite and PostgreSQL (81, `SqlAlertStoreTest` and `SqliteImportTest` included; Docker
    is reachable through Testcontainers here after all);
  - `server` (82), `mcp` (46).
- Q12 (owner): a disabled or deleted condition's signals leave a shared `per_policy` issue, which closes only if
  empty; deleting a policy closes its open issues first. Both are for the condition and policy services.
- **Services and scheduler** (2026-10-21):
  - `DestinationService` (admins; Slack token encrypted, kept when not given again; email needs mail configured;
    deleting one that policies use needs `confirm`);
  - `PolicyService` (editors write, every role reads; deleting closes open issues first, Q12);
  - `ConditionService` (definition rules, the column check that runs the query once on save, disable and delete
    withdraw the condition from its issues, Q7/Q12, and the preview);
  - `IssueService.withdrawCondition`, and the closing of a policy's issues inside `savePolicy` / `deletePolicy`;
  - `QueryService.runCondition` (the window as `{{interval_seconds}}`, UTC, the guards of the kind, no cache);
  - `AlertScheduler` (5 s ticks, due from the last start, no overlap, `max_age` each tick), started by `main`;
  - `Services.alerts`;
  - new field error codes `not_multiple_of`, `unknown_destination`, `unknown_policy` and `alert_result_shape`, and
    `CoreError.DestinationInUse`.

  Green:
  - `core` (all; `AlertServicesTest` 13);
  - `store-sql` 81 on SQLite and PostgreSQL;
  - `server` 82, `mcp` 46, `shared`.

  The fat jar started on an empty SQLite store: V1–V21 applied, `/api/info` answered, and the scheduler ticked with
  nothing logged. A condition was not evaluated there, there being none.
- Q13 (owner): a grouping change or disabling a policy closes its open issues, closed by the user; built in
  `PolicyService.update`, which checks the name first so that a refused rename closes nothing. `AlertServicesTest`
  14 cases.
- **Senders** (2026-10-21):
  - `NotificationSender`: pending rows oldest first, in order per issue and destination, 3 attempts, then `failed`
    and `notification_failed`;
  - the Slack root with its `ts`, `chat.update` and thread replies, and a lost root posted again;
  - email threaded by `Message-ID` and `In-Reply-To`;
  - `AlertMessages.kt`, the texts;
  - `SlackClient` port, with `server` `HttpSlackClient` on the JDK `HttpClient`, so no new dependency;
  - `MailMessage` to several recipients, with optional `messageId` / `inReplyTo`, which `SmtpMailSender` keeps over
    Jakarta Mail's own;
  - `DestinationService.test` ("Send a test") and `CoreError.SlackFailed` (502 `slack_error`); `main` starts the
    sender.

  Green:
  - `core` 308 (`NotificationSenderTest` 7);
  - `store-sql` 81 on both databases;
  - `mail-smtp` 11 (recipients and threading headers against GreenMail);
  - `server` 86 (`HttpSlackClientTest` 4, against a local HTTP server), `mcp` 46.

  The fat jar boots with both loops running and nothing logged. **Not tried:** a real Slack workspace and a real
  SMTP server.
- **HTTP routes** (2026-10-21): `server` `AlertRoutes.kt`, every route of contract 09 §6. The `Destination`,
  `Policy`, `Condition`, `Issue` and `IssueEvent` DTOs are mapped there, the bot token reduced to `bot_token_set`.
  Also built:
  - `GET …/conditions/starter?connection=` (`ConditionService.starter`, the datasource's `timeBucket`);
  - `DestinationService.find`, and `IssueService.list` / `details`;
  - `details.alert_policies` on the destination-in-use `409`;
  - `?state=` checked (`invalid_value`).

  Test support: `start` / `world` hand back the `Services` and take a fake Slack, and the fake datasource answers
  `alert_cpu` as a condition query.

  Green: `server` `AlertsTest` 5 (roles, the hidden token, confirm on delete, field errors over HTTP, the starter, the
  preview, a scheduler tick opening an issue that a viewer lists, reads and closes, and the sender posting and then
  updating). Contract 06 §3 lists the routes.
- **MCP tools** (2026-10-21): the nine tools of contract 09 §7 (`mcp` `AlertTools.kt`, `AlertToolTypes.kt`), on
  `McpServices.alerts`.
  - **Arguments:** policies and conditions travel as their `/api` request and DTO forms. `@Description`s are now on
    `SavePolicyRequest`, `SaveConditionRequest` and `ConditionDefinition`, for the LLM.
  - **The preview** answers per signal its count, min, max and last value, not every bucket.
  - **DTO mapping** moved from `server` to `core/alert/AlertDtos.kt`, so both use it.
  - **The authoring guide's "Alerts" section** takes its facts from the code: the windows, the signal limit, the
    minimum interval, the default delay.
  - **`docs/user/mcp.md`** lists the tools.
  - **Contract 05 §3** has an "Alerts" table.

  Green: `mcp` 48 (`McpAlertsTest` 2: author, preview, a tick that opens an issue, close, audit lines, field errors
  and the row-naming shape error over MCP; the protocol test's tool list; the guide's facts; the user docs' tool
  table).
- **Pages** (2026-10-21), contract 07 §5c:
  - `web/alerts`: `IssuePages.kt` (Issues, the issue page with Close), `PolicyPages.kt` (Policies, the policy page,
    the form), `ConditionEditorPage.kt` (the form, the starter, the preview chart), `DestinationsPage.kt`
    (Admin → Alert destinations, Send a test, delete confirmed twice when used);
  - `AlertTexts` (English, Italian) as `messages.alerts`;
  - the routes `/alerts`, `/alerts/policies`, `/alerts/issues/{id}`, `/alerts/policies/{id}`,
    `/alerts/conditions/{id}`, `/alerts/conditions/new?policy=` and `/admin/alert-destinations`, with an Alerts
    navigation section and a bell glyph;
  - `LocalChartMarks`: the threshold line and breach shading, `Chart`'s parameters unchanged.

  Server: `GET /api/alerts/destinations` gives editors ids, names and kinds, for the policy form. User docs:
  `docs/user/alerts.md` (with the Slack app setup), the index, and the connections page's limits table.

  Green: `e2e` `AlertsTest` 3, on the fat jar.
  - An editor makes a policy and a condition: the starter is filled in, and the preview says "would have fired once"
    and draws the chart. The **server's own scheduler** then opens the issue, and a viewer closes it ("Closed by
    you").
  - An admin's Slack destination never shows its token, and its delete is confirmed twice when a policy uses it.
  - A viewer writes nothing.

  Found on the way:
  - The preview chart had no height: its wrapper must be a flex column.
  - The Issues list does not refresh itself, so the test waits on the API for the scheduler's issue before opening
    the page.

  **The whole `e2e` suite** (151) ran for the first time in M19. 146 passed. Of the 5 failures:
  - `LogsTest` back/forward and `YamlEditorTest`'s preview passed on a rerun;
  - `PanelWorkbenchTest`'s "database error…" case is the failure STATUS recorded on 2026-09-24;
  - `ChartsTest`'s 390 px ticks case and its shared crosshair case fail the same way on the last commit, without
    this slice, in a separate worktree, so they are not M19's.

  None of these was investigated. `ConnectionsAdminTest`, with the new "Alerts" limits row, passed.
- **Review and fixes** (2026-10-21). Four parallel reviews (evaluation logic, storage and senders, authorization and
  API, pages). The owner answered the two questions they raised: caps as proposed (Q14), and a connection that
  conditions use is deleted only when confirmed (Q15).
  - **High:**
    - A Slack token with a character a header cannot carry stopped every notification and logged the token. Now the
      client returns an error that does not quote it, the sender catches per row, and saving checks the token's and
      the channel's shape.
    - Conditions had no upper bounds (an out-of-memory loop); the preview had no range limit. Both now have bounds
      (Q14), and the preview slices sorted buckets per evaluation.
  - **Medium:**
    - Only a breach seen now opens or joins an issue, and breaches are handled before recoveries.
    - A policy's save or delete, and a condition's disable or delete, are each written in one `change` transaction
      with the closing they cause. The store gained `savedPolicy`, `deletePolicy`, `savedConditions` and
      `deletedConditions`.
    - A condition's save no longer writes its evaluation fields.
    - V22 adds `position` to events and notifications, to keep one decision's order.
    - A Slack root posted by a failed attempt is kept; rows of no issue keep their order.
    - Q15: `ConnectionService` lists alert conditions.
    - Pages: the connection select keeps a slug; the policy error is shown; duration and maximum-age errors are in
      minutes and hours; maximum age keeps fractions; the starter no longer overwrites typed SQL; confirm dialogs are
      busy while they work; the preview's errors name their field; "1 minute".
  - **Low:** the boundary check down to sub-milliseconds; non-scalar group values; preview SQL audited
    (`alert_preview`).
  - New tests: `IssueServiceTest` +2, `NotificationSenderTest` +3, `AlertServicesTest` +3, `ConditionEvaluatorTest`
    +1, `SqlAlertStoreTest` +3 (both databases), `HttpSlackClientTest` +1.
  - **Left as they are** (low):
    - preview and scheduler can differ for a signal the scheduler has forgotten (narrowed in the second review);
    - a definition edited during an evaluation is judged once under the new definition (fixed in the second review);
    - name races can answer 500;
    - an email destination cannot be edited while mail is off;
    - issue signals have no order in SQL.
- **Second review and fixes** (2026-10-22; owner: *"please do another round of checks"*, then *"Fix everything as
  proposed"*). Four parallel reviews again (evaluation, storage and senders, API and validation, pages and docs).
  - **Medium:**
    - A signal with no data stayed breaching, and its issue open, for ever under `no_data: ignore`. Now a signal
      silent for 24 h (`SIGNAL_FORGOTTEN_AFTER`) is forgotten and recovers (`no_data`), and new SQL or group columns
      drop the condition's signal states; signals of an open issue the condition no longer knows leave it.
    - The preview evaluated once per `interval` and could step over a breach; it could also ask for more rows than
      its limit. Now it evaluates at every window boundary, judges a signal only from its first row (no
      `no_data: open` shading before it), walks the real buckets once per evaluation (`verdict` over a sorted map),
      and spans at most 3 days with 1-minute windows (`maxAlertPreviewDays`).
    - An evaluation that ran under a definition edited meanwhile now records nothing (`recordEvaluation(evaluated)`).
    - The issue timeline showed the SMTP server's own text (recipients, hosts): it now says the server refused; the row
      and the log keep the text. A deleted destination or a missing event fails the row at once. A Slack root posted
      before a throw is kept (saved at once, re-read in the catch).
  - **Low:** disabling a condition clears its failing mark; a destination's kind is fixed (`immutable`, the select
    disabled when editing); at most 10 group columns and 50 recipients (`too_many`), column names at most
    `MAX_NAME_LENGTH`; a policy links only destinations that still exist. Pages: a Cancel during a busy delete no
    longer reopens the dialog; `ChartMarks` is a data class; a missing connection shows as such with a hint; a
    fractional duration is read; maximum age shows up to 4 decimals; preview errors are in their field's units and
    `time_range.*` is labelled.
  - **Docs:** contract 09 (error table, bounds, `close_reason`, the destination list for editors, the preview, the
    root `ts`, the wait for a running evaluation, notification failures), 01 (V22), 03 and `connections.md` (the
    `alerts` kind on save), 05 and the authoring guide (maxima, the preview's range and the concurrency cap), 06 (usage
    lists alert conditions), ADR 0027 §11 (as built), `docs/user/alerts.md`.
  - **Accepted, documented:** a failed notification of no issue, or of a deleted policy, is in the log only; two
    decisions in the same millisecond order by id; a store failure after a send resends it; with `interval` longer
    than the window the preview can show a breach the scheduler steps over.
  - New tests: `IssueServiceTest` +4, `ConditionEvaluatorTest` +3 (one comparing the linear verdict with
    `filledBuckets` on 500 random cases), `NotificationSenderTest` +2 (and one made stricter), `AlertServicesTest` +1
    (and two extended), `SqlAlertStoreTest` +1 (both databases).
- **Conditions on their own** (owner, 2026-10-22, contract 09 Q16): a condition refers to a required policy it may
  change (withdrawn from the old policy's issues in the saving transaction); a policy that conditions refer to is not
  deleted (`409`); Alerts → Conditions, `GET /api/alerts/conditions`, MCP `list_alert_conditions`; no filter by policy, which is one of a
  condition's settings (owner, after 0.3.1). Green end to
  end once Docker was started: `e2e` `AlertsTest` 3, `store-sql` 89, `server` 92.
- **Next:** the owner's look at the pages, and trying a real Slack workspace and SMTP server.

## Acceptance
- `core`:
  - the evaluator under both modes, every operator, each `no_data` choice, several signals, the recovery rule,
    each malformed row of contract 09 §2 failing the evaluation with the row named;
  - the state machine under each grouping, with recovery, `max_age`, a manual close, dedup across ticks, and
    failing and recovering evaluations;
  - the preview's spans agreeing with what the scheduler would have opened on the same rows.
- `store-sql` in both dialects. `server` routes against a fake Slack API (post, update, thread reply,
  `message_not_found`, a recovered signal updating the root only) and the test mail sink (the threading headers).
- `mcp` tool tests.
- `e2e` (builds the fat jar):
  - create a destination, a policy and a condition;
  - the preview shades the breach;
  - a breach on the test database opens an issue;
  - Close on the issue page closes it;
  - picking a connection in an empty condition editor fills the starter, and its preview runs unchanged against the
    test table once the stand-ins are replaced.
- By hand: a real Slack workspace (root post, update, thread reply on close) and real SMTP on the LAN instance;
  starting the fat jar, for any new HTTP client dependency.
