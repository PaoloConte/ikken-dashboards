package ikken.core.alert

import ikken.core.invitation.escapeHtml
import ikken.shared.ConditionSeverity
import ikken.shared.DurationMode
import ikken.shared.IssueCloseReason
import ikken.shared.IssueEventKind
import ikken.shared.IssueState
import ikken.shared.Rollup
import ikken.shared.SignalKey
import ikken.shared.ThresholdOperator
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.time.Instant
import kotlin.time.toJavaInstant

// The texts of contract 09 §5: what an issue's notifications say, in English. No text closes anything; the issue
// link opens the issue page, where a user who is signed in closes it (ADR 0027 §6).

/** Everything a notification's text is made of, read when it is sent, so the text shows the issue as it is then. */
internal class MessageContext(
    val event: IssueEvent,
    val policy: Policy?,
    val issue: Issue?,
    /** By id: the conditions the event, the issue and its timeline name; a deleted one is absent. */
    val conditions: Map<String, Condition>,
    /** The issue's timeline, oldest first; empty for an event of no issue. */
    val events: List<IssueEvent>,
    /** The display name of the user who closed the issue, when one did. */
    val closedByName: String?,
    /** `IKKEN_PUBLIC_URL`, without its trailing slash; null when it is not set. */
    val publicUrl: String?,
)

internal class EmailText(val subject: String, val text: String, val html: String)

private fun MessageContext.conditionName(id: String?) = id?.let { conditions[it]?.name } ?: "a deleted condition"

private fun MessageContext.policyName() = policy?.name ?: "a deleted policy"

/** A value as people write it: `90`, not `90.0`. */
internal fun formatNumber(value: Double): String = if (value % 1.0 == 0.0 && value.isFinite()) value.toLong().toString() else value.toString()

internal fun operatorSymbol(operator: ThresholdOperator) = when (operator) {
    ThresholdOperator.ABOVE -> ">"
    ThresholdOperator.AT_OR_ABOVE -> ">="
    ThresholdOperator.BELOW -> "<"
    ThresholdOperator.AT_OR_BELOW -> "<="
    ThresholdOperator.EQUAL -> "="
    ThresholdOperator.NOT_EQUAL -> "!="
}

private fun signalText(signal: SignalKey) = if (signal.isEmpty()) "" else " (${describe(signal)})"

/**
 * The conditions that breached in the issue, in the order they joined it: the issue's own, those of its timeline (a
 * closed issue has no signals left) and those of its signals. A deleted one is absent.
 */
private fun MessageContext.issueConditions(issue: Issue): List<Condition> =
    (listOfNotNull(issue.conditionId) +
        events.filter { it.kind == IssueEventKind.OPENED || it.kind == IssueEventKind.SIGNAL_BREACHED }.mapNotNull { it.conditionId } +
        issue.signals.map { it.conditionId }).distinct().mapNotNull { conditions[it] }

/** The most serious severity of the issue's conditions; null when none of them is left. */
private fun MessageContext.severity(issue: Issue): ConditionSeverity? = issueConditions(issue).minByOrNull { it.severity.ordinal }?.severity

internal fun severityName(severity: ConditionSeverity) = when (severity) {
    ConditionSeverity.CRITICAL -> "Critical"
    ConditionSeverity.WARNING -> "Warning"
    ConditionSeverity.INFO -> "Info"
}

/** A length of time as people say it: `10 min`, `2 h 5 min`, `3 d 4 h`; under a minute, `under 1 min`. */
internal fun formatDuration(seconds: Long): String {
    val minutes = seconds / 60
    return when {
        minutes < 1 -> "under 1 min"
        minutes < 60 -> "$minutes min"
        minutes < 24 * 60 -> listOfNotNull("${minutes / 60} h", (minutes % 60).takeIf { it > 0 }?.let { "$it min" }).joinToString(" ")
        else -> listOfNotNull("${minutes / (24 * 60)} d", (minutes / 60 % 24).takeIf { it > 0 }?.let { "$it h" }).joinToString(" ")
    }
}

private val UTC_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC)

/** A time in UTC, to the minute: an email has no reader's zone to show it in. */
internal fun formatUtc(at: Instant): String = UTC_TIME.format(at.toJavaInstant())

/** "> 50 for at least 10 min", "sum of the last 1 h > 50 …" with a sliding window: a condition's rule, as the title (which names the condition) does not say all of it. */
internal fun ruleText(condition: Condition): String {
    val definition = condition.definition
    val duration = formatDuration(definition.durationSeconds.toLong())
    val held = when (definition.mode) {
        DurationMode.FOR_AT_LEAST -> "for at least $duration"
        DurationMode.AT_LEAST_ONCE -> "at least once in $duration"
    }
    // A sliding window says what the compared value is: "sum of the last 1 h > 50 …" (contract 09 §3).
    val rolled = definition.lookbackSeconds?.let { lookback ->
        val name = when (checkNotNull(definition.rollup) { "A sliding window without a rollup; saving refuses it" }) {
            Rollup.SUM -> "sum"
            Rollup.MIN -> "lowest"
            Rollup.MAX -> "highest"
        }
        "$name of the last ${formatDuration(lookback.toLong())} "
    }.orEmpty()
    return "$rolled${operatorSymbol(definition.operator)} ${formatNumber(definition.threshold)} $held"
}

/** One rule a line: with the condition's name only when the issue has more than one. */
private fun MessageContext.rules(issue: Issue): List<String> {
    val all = issueConditions(issue)
    return all.map { if (all.size == 1) ruleText(it) else "${it.name} ${ruleText(it)}" }
}

/** The descriptions of the issue's conditions; each with its condition's name when the issue has more than one. */
private fun MessageContext.descriptions(issue: Issue): List<Pair<String?, String>> {
    val all = issueConditions(issue)
    return all.mapNotNull { condition -> condition.description?.let { (condition.name.takeIf { all.size > 1 }) to it } }
}

/** How long the issue was open, once closed. */
private fun Issue.openFor(): String? = closedAt?.let { formatDuration((it - openedAt).inWholeSeconds) }

/** What closed the issue, and after how long: the closed root's outcome and the line of its `closed` event. */
private fun MessageContext.closedText(issue: Issue?): String {
    val after = issue?.openFor()?.let { " after $it" }.orEmpty()
    return when (issue?.closeReason) {
        IssueCloseReason.USER -> "Closed by ${closedByName ?: "a user"}$after"
        IssueCloseReason.RECOVERY -> "Recovered$after: every signal is fine again"
        IssueCloseReason.MAX_AGE -> "Closed$after, the policy's maximum age; it opens again if the breach goes on"
        IssueCloseReason.NO_DATA -> "Closed$after: no data"
        null -> "Closed$after"
    }
}

/**
 * A breaching signal: "CPU (host=a): 87 at …". [escape] is applied to the names and values it quotes, [time] writes
 * the time and [strong] the value, each for the medium.
 */
private fun MessageContext.signalLine(
    signal: IssueSignal,
    time: (Instant) -> String,
    escape: (String) -> String = { it },
    strong: (String) -> String = { it },
): String {
    val value = signal.lastValue?.let { "${strong(formatNumber(it))} at ${signal.lastAt?.let(time).orEmpty()}" } ?: "no data"
    return "${escape(conditionName(signal.conditionId) + signalText(signal.signal))}: $value"
}

private fun MessageContext.link(issue: Issue): String? = publicUrl?.let { "$it/alerts/issues/${issue.id}" }

private const val NO_LINK = "No link to the issue: IKKEN_PUBLIC_URL is not set."

/** What this one event says, as the first line of an email and the line of a Slack thread. */
internal fun MessageContext.eventLine(): String = when (event.kind) {
    IssueEventKind.OPENED -> "Opened: ${conditionName(event.conditionId)}${event.signal?.let(::signalText).orEmpty()} is breaching" +
        (event.value?.let { " (${formatNumber(it)})" } ?: " (no data)")
    IssueEventKind.SIGNAL_BREACHED -> "Breaching too: ${conditionName(event.conditionId)}${event.signal?.let(::signalText).orEmpty()}" +
        (event.value?.let { " (${formatNumber(it)})" } ?: " (no data)")
    IssueEventKind.SIGNAL_RECOVERED -> "No longer breaching: ${conditionName(event.conditionId)}${event.signal?.let(::signalText).orEmpty()}"
    IssueEventKind.CLOSED -> closedText(issue)
    IssueEventKind.EVALUATION_FAILING -> "The condition ${conditionName(event.conditionId)} of ${policyName()} is failing: ${event.message.orEmpty()}"
    IssueEventKind.EVALUATION_RECOVERED -> "The condition ${conditionName(event.conditionId)} of ${policyName()} is evaluated again"
    IssueEventKind.NOTIFICATION_FAILED -> "A notification could not be sent: ${event.message.orEmpty()}"
}

/** The lines of an email that describe an issue as it is now, times in UTC. */
private fun MessageContext.issueLines(issue: Issue): List<String> = buildList {
    descriptions(issue).forEach { (name, text) -> add(name?.let { "$it: $text" } ?: text) }
    severity(issue)?.let { add("Severity: ${severityName(it)}") }
    add("Policy: ${policyName()}")
    if (issue.state == IssueState.OPEN) {
        if (issue.signals.isEmpty()) add("Breaching: none")
        issue.signals.forEach { add("Breaching: ${signalLine(it, ::formatUtc)}") }
    }
    rules(issue).forEach { add("Rule: $it") }
    add("Opened: ${formatUtc(issue.openedAt)}")
    issue.closedAt?.let { add("Closed: ${formatUtc(it)}, after ${issue.openFor()}") }
}

internal fun MessageContext.email(): EmailText {
    val issue = issue
    if (issue == null) {
        val line = eventLine()
        return EmailText("[Ikken] $line", "$line\n", "<!DOCTYPE html><html><body><p>${escapeHtml(line)}</p></body></html>")
    }
    val lines = listOf(eventLine(), "") + issueLines(issue)
    val link = link(issue)
    val text = (lines + "" + (link?.let { "Go to issue: $it" } ?: NO_LINK)).joinToString("\n") + "\n"
    val html = "<!DOCTYPE html><html><body>" +
        "<p><strong>${escapeHtml(eventLine())}</strong></p>" +
        "<p>${issueLines(issue).joinToString("<br>") { escapeHtml(it) }}</p>" +
        "<p>${link?.let { "<a href=\"${escapeHtml(it)}\">Go to issue</a>" } ?: escapeHtml(NO_LINK)}</p>" +
        "</body></html>"
    // One subject for the whole issue, so that mail clients that thread by subject agree with the headers.
    return EmailText("[Ikken] ${issue.title}", text, html)
}

/** Slack's `mrkdwn` needs `&`, `<` and `>` escaped; nothing else. */
private fun slackEscape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

/**
 * [text] escaped and in bold. Slack mrkdwn has no escape for `*` and draws no bold that starts or ends with a space, so
 * a text with an asterisk is left plain and the spaces around it go: better plain than with stray asterisks.
 */
private fun slackBold(text: String): String {
    val escaped = slackEscape(text.trim())
    return if (escaped.isEmpty() || '*' in escaped) escaped else "*$escaped*"
}

/** A time each reader sees in their own zone and clock (Slack's date formatting), UTC where that cannot be shown. */
private fun slackTime(at: Instant) = "<!date^${at.epochSeconds}^{date_short_pretty} {time}|${formatUtc(at)}>"

/** Slack refuses a text object longer than this. */
private const val SLACK_TEXT_MAX = 3000

/** At most this many breaching signals are listed in a root; the rest are counted. */
private const val SLACK_SIGNALS_LISTED = 10

/** [text] cut to what Slack takes, ending in an ellipsis when cut. */
private fun fit(text: String) = if (text.length <= SLACK_TEXT_MAX) text else text.take(SLACK_TEXT_MAX - 1) + "…"

/** The side bar of a root: the severity's colour while open, green once closed. */
private fun barColor(state: IssueState, severity: ConditionSeverity?) = when {
    state == IssueState.CLOSED -> "#12B76A"
    severity == ConditionSeverity.CRITICAL -> "#D92D20"
    severity == ConditionSeverity.INFO -> "#2E90FA"
    else -> "#F79009"
}

/** The severity's mark before the title, kept once the issue closes: the message stays the record of an issue. */
private fun severityEmoji(severity: ConditionSeverity?) = when (severity) {
    ConditionSeverity.CRITICAL -> ":large_red_square:"
    ConditionSeverity.INFO -> ":large_blue_square:"
    else -> ":large_orange_square:"
}

private const val CLOSED_EMOJI = ":white_check_mark:"

private const val FAILING_EMOJI = ":x:"

/**
 * The root message of an issue: its state now (contract 09 §5), rewritten by every later event. A header block with
 * the severity's mark and the title — the same once closed — then an attachment whose bar is the severity's colour
 * (green once closed): the descriptions, the breaching signals or, with a check mark, how it closed, and the severity,
 * policy, rules, times and link. [SlackMessage.text] is what notifications show. [mentions], the user and
 * user-group IDs of the destination's options its policy chose, follow the title in the header and in [SlackMessage.text]: Slack notifies them when the root is
 * posted, not when it is rewritten (contract 10 §1).
 */
internal fun MessageContext.slackRoot(mentions: List<String>): SlackMessage {
    val issue = issue ?: return slackLine()
    val severity = severity(issue)
    val open = issue.state == IssueState.OPEN
    val stateName = if (open) "Open" else "Closed"
    val tags = slackMentions(mentions)
    val header = "${severityEmoji(severity)} ${slackBold(issue.title)}" + tags?.let { "\n$it" }.orEmpty()
    val details = buildList {
        descriptions(issue).forEach { (name, text) ->
            add(SlackBlock.Section(fit((name?.let { "${slackBold(it)}: " }.orEmpty()) + slackEscape(text))))
        }
        if (open) {
            val listed = issue.signals.take(SLACK_SIGNALS_LISTED).map { signalLine(it, ::slackTime, ::slackEscape) { value -> "*$value*" } }
            val more = (issue.signals.size - SLACK_SIGNALS_LISTED).takeIf { it > 0 }?.let { "…and $it more breaching" }
            add(SlackBlock.Section(fit((listed + listOfNotNull(more)).ifEmpty { listOf("No signal is breaching") }.joinToString("\n"))))
        } else {
            add(SlackBlock.Section(fit("$CLOSED_EMOJI ${slackEscape(closedText(issue))}")))
        }
        val times = if (open) "Opened ${slackTime(issue.openedAt)}"
        else "Opened ${slackTime(issue.openedAt)}, closed ${issue.closedAt?.let(::slackTime).orEmpty()}"
        add(
            SlackBlock.Context(
                listOfNotNull(
                    severity?.let { "*${severityName(it)}*" },
                    "Policy ${slackEscape(policyName())}",
                    // "Rule: " first: an element that starts with `>` (`&gt;` too) is a quote to Slack, which drops it.
                    rules(issue).takeIf { it.isNotEmpty() }?.joinToString(" · ", prefix = "Rule: ") { slackEscape(it) },
                    times,
                    link(issue)?.let { "<$it|Go to issue>" } ?: slackEscape(NO_LINK),
                ).map(::fit),
            ),
        )
    }
    val summary = listOfNotNull(stateName, severity?.let { severityName(it).lowercase() }).joinToString(", ")
    return SlackMessage(
        text = "$summary: ${slackEscape(issue.title)}" + tags?.let { " $it" }.orEmpty(),
        blocks = listOf(SlackBlock.Section(fit(header))),
        attachment = SlackAttachment(barColor(issue.state, severity), details),
    )
}

/** A user ID as `<@U…>`, a user-group ID (`S…`) as `<!subteam^S…>`, space-separated; null when there are none. */
internal fun slackMentions(ids: List<String>): String? =
    ids.takeIf { it.isNotEmpty() }?.joinToString(" ") { if (it.startsWith("S")) "<!subteam^$it>" else "<@$it>" }

/** One line: a thread reply, or an event of no issue. */
internal fun MessageContext.slackLine(): SlackMessage =
    SlackMessage(lineEmoji(event.kind)?.let { "$it " }.orEmpty() + (slackEvaluationLine() ?: slackEscape(eventLine())))

/**
 * A condition's evaluation failing or working again, its name in bold and a link to the condition, as an issue's root
 * links to the issue; no link when the condition is deleted or `IKKEN_PUBLIC_URL` is not set. Null for other events.
 */
private fun MessageContext.slackEvaluationLine(): String? {
    val name = slackBold(conditionName(event.conditionId))
    val line = when (event.kind) {
        IssueEventKind.EVALUATION_FAILING -> "The condition $name of ${slackEscape(policyName())} is failing: ${slackEscape(event.message.orEmpty())}"
        IssueEventKind.EVALUATION_RECOVERED -> "The condition $name of ${slackEscape(policyName())} is evaluated again"
        else -> return null
    }
    val link = event.conditionId?.takeIf { it in conditions }?.let { id -> publicUrl?.let { "$it/alerts/conditions/$id" } }
    return line + link?.let { "\n<$it|Go to condition>" }.orEmpty()
}

/** The mark that says at a glance whether a line is good or bad news; the lines of an open issue's thread have none. */
private fun lineEmoji(kind: IssueEventKind) = when (kind) {
    IssueEventKind.CLOSED, IssueEventKind.EVALUATION_RECOVERED -> CLOSED_EMOJI
    IssueEventKind.EVALUATION_FAILING -> FAILING_EMOJI
    else -> null
}
