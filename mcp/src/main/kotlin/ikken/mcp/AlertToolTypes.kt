package ikken.mcp

import ikken.shared.ConditionDefinition
import ikken.shared.ConditionDto
import ikken.shared.Description
import ikken.shared.DestinationKind
import ikken.shared.IssueDto
import ikken.shared.IssueState
import ikken.shared.PolicyDto
import ikken.shared.SaveConditionRequest
import ikken.shared.SavePolicyRequest
import ikken.shared.SignalKey
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.time.Instant

// Arguments and results of the alert tools (contract 09 §7). Policies and conditions travel as their `/api` forms.

private const val POLICY_ID = "Alert policy id, from list_alert_policies."
private const val CONDITION_ID = "Alert condition id, from get_alert_policy."

@Serializable
internal data class AlertDestinationSummary(
    val id: String,
    val name: String,
    val kind: DestinationKind,
    @Description("What a policy may choose for this destination, by id, in its options (e.g. the people a Slack destination tags).")
    val options: List<AlertDestinationOption> = emptyList(),
)

@Serializable
internal data class AlertDestinationOption(val id: String, val name: String)

@Serializable
internal data class AlertPolicyList(
    val policies: List<PolicyDto>,
    @Description("Where a policy's issues can be sent: name these ids in a policy's destinations. Destinations are managed by admins in the web app.")
    val destinations: List<AlertDestinationSummary>,
)

@Serializable
internal data class AlertPolicyArguments(@Description(POLICY_ID) @SerialName("policy_id") val policyId: String)

@Serializable
internal data class UpdateAlertPolicyArguments(
    @Description(POLICY_ID) @SerialName("policy_id") val policyId: String,
    @Description("The complete policy: fields left out take their defaults, not their current values.") val policy: SavePolicyRequest,
)

@Serializable
internal data class UpdateAlertConditionArguments(
    @Description(CONDITION_ID) @SerialName("condition_id") val conditionId: String,
    @Description("The complete condition, its policy unchanged: fields left out take their defaults, not their current values.")
    val condition: SaveConditionRequest,
)

@Serializable
internal data class PreviewAlertConditionArguments(
    @Description("The definition to try, saved or not.") val definition: ConditionDefinition,
    @Description("$TIME_RANGE Default: the last 24 hours.") @SerialName("time_range") val timeRange: TimeRangeArgument? = null,
)

/** One signal of a preview, summed up: an LLM needs the shape of the series, not every bucket. */
@Serializable
internal data class PreviewSignalSummary(
    val signal: SignalKey,
    val buckets: Int,
    val min: Double,
    val max: Double,
    @Description("The value of the latest bucket.") val last: Double,
)

@Serializable
internal data class AlertPreviewSpan(val signal: SignalKey, val from: Instant, val to: Instant)

@Serializable
internal data class AlertConditionPreview(
    @Description("The span the query ran over, on bucket boundaries.") val from: Instant,
    val to: Instant,
    val threshold: Double,
    val signals: List<PreviewSignalSummary>,
    @Description("Where the condition would have been breaching, as the scheduler would have judged it. Empty: it would not have fired.")
    val breaches: List<AlertPreviewSpan>,
)

@Serializable
internal data class AlertConditionList(@Description("By name.") val conditions: List<ConditionDto>)

@Serializable
internal data class ListIssuesArguments(
    @Description("open or closed; left out, both.") val state: IssueState? = null,
    @Description("Only the issues of this condition.") @SerialName("condition_id") val conditionId: String? = null,
)

@Serializable
internal data class IssueList(@Description("Newest first.") val issues: List<IssueDto>)

@Serializable
internal data class IssueArguments(@Description("Issue id, from list_issues.") @SerialName("issue_id") val issueId: String)
