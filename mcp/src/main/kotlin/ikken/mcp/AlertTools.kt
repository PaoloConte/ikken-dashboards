package ikken.mcp

import ikken.core.alert.ConditionService
import ikken.core.alert.DestinationService
import ikken.core.alert.IssueService
import ikken.core.alert.PolicyService
import ikken.core.alert.toDto
import ikken.core.auth.CoreError
import ikken.core.auth.User
import ikken.shared.FieldErrors
import ikken.shared.PreviewConditionRequest
import ikken.shared.SaveConditionRequest
import ikken.shared.SavePolicyRequest
import ikken.shared.TimeRange
import ikken.shared.ConditionDto
import ikken.shared.IssueDto
import ikken.shared.PolicyDto
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.map

/** The `core` services of alerts that MCP calls (contract 09 §7); destinations are read by name only. */
class McpAlertServices(
    val destinations: DestinationService,
    val policies: PolicyService,
    val conditions: ConditionService,
    val issues: IssueService,
)

/** Time zone of a preview's month ranges: the caller's preference, as for the other tools (contract 03 §4). */
private val User.timezone get() = preferences.timezone ?: "UTC"

private val LAST_24_HOURS = TimeRange.Last("24h")

/**
 * The alert tools of contract 09 §7: every role reads policies and issues and closes issues, editors author policies
 * and conditions. Destinations are not managed here.
 */
internal fun alertTools(alerts: McpAlertServices): List<McpTool<*, *>> = listOf(
    McpTool(
        "list_alert_policies",
        "Lists the alert policies — what to do about breaches: how they are grouped into issues, when issues close, who is told — and the " +
            "destinations (email lists, Slack channels) a policy can send to, by id and name. Conditions refer to a policy by id: list_alert_conditions.",
        NoArguments.serializer(), AlertPolicyList.serializer(),
    ) { user, _ ->
        val policies = alerts.policies.list(user).getOrElse { return@McpTool it }
        // A viewer may read policies but not choose destinations: the list is then empty.
        val destinations = alerts.destinations.names(user).getOrElse { emptyList() }
        Ok(AlertPolicyList(policies.map { it.toDto() }, destinations.map { destination ->
            AlertDestinationSummary(destination.id, destination.name, destination.kind, destination.options.map { AlertDestinationOption(it.id, it.name) })
        }))
    },
    McpTool(
        "get_alert_policy",
        "Returns one alert policy: how breaches become issues, when they close, who is told. A policy is a setting that conditions " +
            "refer to (their `policy`); it holds no conditions: list_alert_conditions lists them. Use it before update_alert_policy, " +
            "which replaces the whole policy.",
        AlertPolicyArguments.serializer(), PolicyDto.serializer(),
    ) { user, input -> alerts.policies.find(user, input.policyId).map { it.toDto() } },
    McpTool(
        "create_alert_policy",
        "Creates an alert policy, then add conditions with create_alert_condition. Choose grouping by how the user wants to be told: per_signal for " +
            "one issue per host (or other group value), per_condition for one per condition, per_policy for one in all. Names are unique.",
        SavePolicyRequest.serializer(), PolicyDto.serializer(),
        audit = { _, created -> listOf("policy_id" to created?.id) },
    ) { user, input -> alerts.policies.create(user, input).map { it.toDto() } },
    McpTool(
        "update_alert_policy",
        "Replaces an alert policy. Changing its grouping, or disabling it, closes its open issues (a breach that goes on opens new ones under the " +
            "new grouping). Send every field: one left out takes its default.",
        UpdateAlertPolicyArguments.serializer(), PolicyDto.serializer(),
        audit = { input, _ -> listOf("policy_id" to input.policyId) },
    ) { user, input -> alerts.policies.update(user, input.policyId, input.policy).map { it.toDto() } },
    McpTool(
        "list_alert_conditions",
        "Lists alert conditions by name, each with its query, threshold, duration, the policy it refers to and whether its evaluation is failing " +
            "(`failure`). Use it before changing a condition: update_alert_condition replaces the whole condition.",
        NoArguments.serializer(), AlertConditionList.serializer(),
    ) { user, _ -> alerts.conditions.list(user).map { list -> AlertConditionList(list.map { it.toDto() }) } },
    McpTool(
        "create_alert_condition",
        "Adds a condition that refers to a policy (`policy`, which says how its breaches become issues and who is told): a query that buckets by itself, a threshold and a duration. Saving runs the query once, so a column it names " +
            "and the result lacks is refused then. Try the definition with preview_alert_condition first. Read the alerts section of " +
            "get_authoring_guide: one row per bucket and signal, bucketed with {{interval_seconds}}.",
        SaveConditionRequest.serializer(), ConditionDto.serializer(),
        audit = { input, created -> listOf("condition_id" to created?.id, "policy_id" to input.policy) },
    ) { user, input -> alerts.conditions.create(user, input).map { it.toDto() } },
    McpTool(
        "update_alert_condition",
        "Replaces a condition. Its open issues stay open and the next evaluation decides under the new definition; disabling it, or pointing " +
            "`policy` at another policy, withdraws it from them. Start from list_alert_conditions and send every field.",
        UpdateAlertConditionArguments.serializer(), ConditionDto.serializer(),
        audit = { input, _ -> listOf("condition_id" to input.conditionId) },
    ) { user, input -> alerts.conditions.update(user, input.conditionId, input.condition).map { it.toDto() } },
    McpTool(
        "preview_alert_condition",
        "Runs a condition definition over a range as the scheduler would have run it, and answers each signal's bucket count, min, max and last " +
            "value, and the spans where it would have been breaching. Use it to choose a threshold and a duration before saving, and to check the " +
            "query's shape: a row that does not fit fails with alert_result_shape naming it.",
        PreviewAlertConditionArguments.serializer(), AlertConditionPreview.serializer(), limited = true,
    ) { user, input ->
        val range = input.timeRange?.let { argument ->
            when {
                argument.last != null && argument.from == null && argument.to == null -> TimeRange.Last(argument.last)
                argument.last == null && argument.from != null && argument.to != null -> TimeRange.Absolute(argument.from, argument.to)
                else -> return@McpTool CoreError.Invalid(listOf(FieldErrors.exactlyOneOf("time_range", listOf("last", "from + to"))))
            }
        } ?: LAST_24_HOURS
        alerts.conditions.preview(user, PreviewConditionRequest(input.definition, range, user.timezone)).map { preview ->
            AlertConditionPreview(
                from = preview.from,
                to = preview.to,
                threshold = preview.threshold,
                signals = preview.signals.map { signal ->
                    val values = signal.points.map { it.value }
                    PreviewSignalSummary(signal.signal, values.size, values.min(), values.max(), values.last())
                },
                breaches = preview.breaches.map { AlertPreviewSpan(it.signal, it.from, it.to) },
            )
        }
    },
    McpTool(
        "list_issues",
        "Lists alert issues, newest first: open ones are breaches someone should look at. Each names its condition, its breaching signals " +
            "(each with its condition) and their last value, and how it closed. Filter by state or condition.",
        ListIssuesArguments.serializer(), IssueList.serializer(),
    ) { user, input -> alerts.issues.list(user, input.state, input.conditionId).map { list -> IssueList(list.map { it.toDto() }) } },
    McpTool(
        "close_issue",
        "Closes an open alert issue, as the user of this token. It does not mute the condition: if the breach goes on, the next evaluation opens a " +
            "new issue. Closing an issue already closed changes nothing.",
        IssueArguments.serializer(), IssueDto.serializer(),
        audit = { input, _ -> listOf("issue_id" to input.issueId) },
    ) { user, input -> alerts.issues.close(user, input.issueId).map { it.toDto() } },
)
