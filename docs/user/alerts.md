# Alerts

Alerts watch your data and tell people when it goes wrong. A **condition** runs a query on a schedule and compares
its values with a threshold. A breach opens an **issue**. Each condition refers to a **policy**, which decides how
breaches are grouped into issues, when issues close, and which **destinations** (email lists, Slack channels) are told.

Everyone who can log in sees issues and can close them. Editors and administrators make policies and conditions, in
the web app or through [MCP](mcp.md). Only administrators manage destinations.

## Destinations (administrators)

**Admin → Alert destinations → New destination.**

- **Email**: one address per line, at most 50. Messages go through the mail server of **Admin → Email**; an email destination
  cannot be saved while email is not set up or is turned off. An issue's messages share one subject and answer its
  first message, so mail programs show them as one conversation.
- **Slack**: a channel ID and a bot token.
  1. Create a Slack app in your workspace (api.slack.com/apps) and give its bot the **`chat:write`** scope.
  2. Install it in the workspace, and copy the **Bot User OAuth Token** (it starts with `xoxb-`).
  3. Invite the bot to the channel (`/invite @your-app` in the channel).
  4. Copy the **channel ID** from the channel's details (it starts with `C`; one that starts with `G` is
     accepted too). Use the ID, not the name: names change.

  5. Optionally, **People to tag** (**Add person**), at most 20: a name, and a Slack ID — a person's **member ID**
     (from their profile, ⋮ → *Copy member ID*; it starts with `U`, or `W` on Enterprise Grid) or a **user group** ID
     (it starts with `S`). The destination only lists them: each policy that sends here chooses, by name, whom to tag
     (see [Policies](#policies)), so one channel serves every policy. Those chosen are tagged in the issue's message
     when it opens. Rewrites of the message and the lines in its thread tag nobody, so each issue notifies them once.

  Spaces before and after a token or a channel ID are dropped. One with anything else in it — a space inside, or an
  invisible character a copy brought along — is refused when you save, since it could not be sent.

  The token is stored encrypted with the master key and is never shown again; leave the field empty when editing to
  keep it. Each issue is **one message** in the channel. Later events rewrite that message with the issue as it is
  now and add a line in its thread, so a channel does not fill up with one message per change. A signal that recovers
  while its issue stays open only rewrites the message, with no line in the thread. A condition's evaluation failing,
  or working again, is a message of its own.

A destination's kind cannot be changed once saved: make a new destination instead.

**Send a test** (in the row's menu) sends a fixed message — in Slack it tags the people to tag, so you see that their
IDs work — and shows the mail server's or Slack's own error when it
fails: `channel_not_found` and `not_in_channel` are the usual ones.

Deleting a destination that policies send to asks a second time, naming those policies; it is then removed from them.
Removing people that policies tag asks a second time too, naming those policies; they then stop tagging them.

## Policies

**Alerts → Policies → New policy.**

- **Issues**: how breaches are grouped.
  - *One issue per condition and signal*: one per host, for a condition grouped by host. The usual choice.
  - *One issue per condition*: every breaching host of a condition in one issue.
  - *One issue per policy*: everything in one issue.
- **Close an issue when every signal in it has recovered**: on by default. Off, an issue stays open until someone
  closes it or it reaches the maximum age.
- **Maximum age**: an issue older than this is closed (default 24 hours, at least 1 hour). If the breach is still
  going on, a new one opens at the next evaluation. "Never close by age" turns it off.
- **Notifications → Destinations**: who is told when its issues open, change or close. Under a Slack destination
  you tick the people to tag for this policy's issues, among those the destination lists; none ticked tags nobody. Email is not sent when a
  signal recovers while its issue stays open.
- **Enabled**: a disabled policy evaluates none of its conditions.

Changing how a policy groups issues, or disabling it, closes its open issues. A policy that conditions refer to
cannot be deleted: point them at another policy, or delete them, first. Deleting one closes its open issues; past
issues stay in the list.

## Conditions

**Alerts → Conditions → New condition.** Every condition refers to a **policy**, chosen in its form. A policy is a setting of
conditions, not a folder of them: its page shows its settings and, under **Used by**, the conditions that refer to it
(a condition is made and moved in its own form, not there). Choosing another policy later closes the issues the condition has under
the current one; an issue it shares with other conditions (one issue per policy) only loses its signals, and closes
when none are left. Its next breach opens issues under the new one, whose destinations are told.

- **Enabled**: a disabled condition is not evaluated, and disabling it takes it out of its open issues as choosing
  another policy does.
- **Severity**: critical, warning (the default) or info. It colours the Slack message and is shown in emails and on
  the issue page; it does not change who is told. An issue with several conditions shows the most serious.
- **Description**: optional plain text, up to 2,000 characters, shown in every notification and on the issue page:
  what a breach likely means and what to do first ("Possibly the proxy is out of bandwidth").

### The query

A condition's query **returns one row per time bucket and signal**, like a time-series panel:

- a **time column**, the start of the bucket, bucketed with `{{interval_seconds}}`: the **bucket size** chosen
  under the query, 1, 5, 10, 15 or 30 minutes, or 1 hour;
- a **value column**, a number, aggregated in the query (`avg`, `sum`, `count`, `max`, …);
- optional **group columns** (at most 10), such as `host`, whose values name the **signals**. Without them the
  condition has one signal. At most 100 signals per condition.

Filter on `{{from}}` and `{{to}}`: they are the span one evaluation looks at. When you pick a connection, an empty
editor is filled with a starter for that database, its bucket already right, for example on ClickHouse:

```sql
SELECT toStartOfInterval(ts, INTERVAL {{interval_seconds}} SECOND, 'UTC') AS t, avg(value) AS value
FROM my_table
WHERE ts >= {{from}} AND ts < {{to}}
GROUP BY t
ORDER BY t
```

Replace `my_table`, `ts` and `avg(value)`. Buckets are in UTC. A row that does not fit fails the evaluation, and the
error names it: two rows for one bucket and signal, a time that is not on a bucket boundary or outside
`{{from}}`–`{{to}}`, or a null value, time or group column. Saving runs the query once, so a column the condition
names and the result lacks, or a time column that is not a date and time, or a value column that is not a number, is
refused then.

### The rule

- **Fires when the value is** above, at or above, below, at or below, equal to or not equal to the **threshold**.
- **For**: *every bucket of* the duration (it must hold the whole time), or *at least once in* it.
- **Duration**: a whole number of buckets, at most 24 hours.
- **Sliding window** (optional): each bucket then counts as the **sum**, **lowest** or **highest** of the buckets of
  that many minutes up to it. With 1-minute buckets and a 60-minute sliding window, "declines in the last hour" is
  checked every minute, so an alert arrives within a minute or two of the threshold being passed, not when an
  hour-long bucket closes. The sliding window plus the duration, less one bucket, is at most 24 hours. The query stays as it is: the evaluation reads the extra time before `{{from}}` itself.
  Under a sum, a minute with no row adds 0, so a count that stops recovers; a signal with no rows at all is still
  forgotten after 24 hours. There is no average: the average of
  bucket values is not the average of the rows behind them.

### Evaluation

- **Evaluate every**: how often it runs (default 60 s, between 30 s and 1 hour).
- **Delay**: how far behind now an evaluation looks (default 120 s, at most 1 hour), so that data that arrives late
  is there.
- **When a signal has no data**: leave it as it was (default), count it as breaching, or count it as recovered. A
  signal with no data for 24 hours is forgotten whatever you chose, and leaves its issue.
- Changing the query, the group columns, the sliding window or its rollup starts the signals afresh: the old ones leave their issues at the next
  evaluation. A change saved while an evaluation runs makes that evaluation count for nothing.
- **Missed evaluations** are made up: after a failed query, a restart or a late run, the next evaluation also judges,
  oldest first, what the missed ones would have, going back an hour at most. A breach that has ended meanwhile still
  opens its issue and closes it, with both notifications. Editing the definition, or turning the condition or its
  policy off and on, leaves nothing to make up.
- **Missing buckets** of a signal that has data: leave them missing (a gap breaks a "for every bucket" streak), fill
  them with the last value, or fill them with a value. A count that should alert must return 0, not no row, unless
  you fill.

### Preview

**Run preview** runs the condition over the range you pick, as the scheduler would have, and draws each signal with
the threshold and the stretches where it would have fired, over at most 7 days (3 days with 1-minute buckets). It
judges every bucket boundary, so with a long **Evaluate every** it can show a breach the scheduler would step over.
Use it to choose the threshold from the data. A preview runs under the connection's *Explore* limits, not the
*Alerts* ones.

A condition whose connection was deleted shows it as missing in the editor; pick another one.

A condition whose evaluation fails (the database is unreachable, the query times out, a row does not fit) shows the
reason on its page and in the policy's list at once. It is evaluated again 30 seconds later: only if that fails too
are its destinations told, and then told once more when it works again (in Slack a red cross begins the first
message, a green check mark the second). A failure that clears at the next try, such
as a dropped connection, is told to nobody. Its open issues are left as they are meanwhile.

## Issues

**Alerts → Issues** lists open issues first; switch to closed or all. Each names its conditions. An issue's page shows the
signals breaching in it with their last value, and its timeline. **Close issue** closes it for everyone; it does not
mute the condition, so if the breach goes on the next evaluation opens a new issue.

In Slack an issue is **one message**, rewritten as the issue changes, with a reply in its thread for each event but a
signal recovering while the issue stays open. Its
first line is a square in the severity's colour and the issue's title, and stays so once the issue closes. Under it,
beside a bar in the severity's colour (green once closed), come the descriptions, the breaching signals with their
last value, at most 10 and then how many more (or a check mark and how and after how long the issue closed), then the severity, the policy, each
condition's rule, when it opened and closed, and the link. Slack shows the times in each reader's own timezone;
emails write them in UTC.

**Investigate** (editors and administrators) on an issue's page looks at what fired: **Preview this issue** opens the
condition with its preview run over the time of the issue — the series, the threshold and where it breached — and
**Open in Explore** opens its query in Explore over that time, bucketed as the alert buckets, to dig into the rows.
**Show logs** opens in Explore the rows the buckets were counted from: the condition's query with its `FROM` and
`WHERE` as written, the table's columns instead of its aggregates, and the signal's values as filters — so a `level =
'error'` in the condition is still there. The button in Investigate shows every signal's rows — for an issue of one
condition and signal, that signal's only; each row of the breaching signals has its own. When the query cannot be
rewritten — it does not begin with `SELECT` (one that starts with `WITH`, say), combines results with `UNION`,
`INTERSECT` or `EXCEPT`, reads no table or reads from a subquery, or a group column is not in its `SELECT` list — or
its connection is not available, the button is disabled and says why.
When the table is a [log source](logs.md)'s, the rows come newest first with the columns that identify a line and
those the condition uses, and clicking one opens the whole line; any other table shows all its columns. Both
buttons run their query as Explore opens: there is no need to press **Run**.
All of these use the condition as it is now: if it was edited since the issue opened, they may not show what fired.

Every notification links to the issue's page; the Slack messages about an evaluation failing or working again link
to the condition instead. The link uses `IKKEN_PUBLIC_URL` ([configuration](configuration.md));
without it, messages say there is no link. No link closes anything by itself: mail scanners and Slack's previews open
links on their own.

## Limits

- Alerts run inside the Ikken server. Run **one** server process per internal database: two would evaluate and
  notify twice.
- A notification that fails is tried three times (after 30 s and 2 minutes); then the issue's timeline says it
  failed. For email the timeline only says the mail server refused: its own message, which names addresses and
  hosts, is in the server log. A notification to a destination deleted meanwhile fails at once. A failure of an
  "evaluation failing" message is in the log only. Restarting the server while one is on its way can send it twice.
- Alert queries have their own limits per connection (**Admin → Connections**, kind *Alerts*; default 30 s and
  10,000 rows). A result cut by the row limit fails the evaluation rather than alerting on part of the data.
