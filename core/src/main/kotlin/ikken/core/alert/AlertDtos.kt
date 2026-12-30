package ikken.core.alert

import ikken.shared.ConditionDto
import ikken.shared.ConditionFailureDto
import ikken.shared.DestinationDto
import ikken.shared.DestinationKind
import ikken.shared.EmailDestinationDto
import ikken.shared.IssueDto
import ikken.shared.IssueEventDto
import ikken.shared.IssueSignalDto
import ikken.shared.PolicyDto
import ikken.shared.DestinationOptionDto
import ikken.shared.SlackDestinationDto

// The wire forms of contract 09's entities, the same for `/api` and for MCP.

/** The bot token never leaves the server: only whether one is stored. */
/** The settings of its kind are left out when they are not there: what an editor gets ([DestinationService.names]). */
fun Destination.toDto() = DestinationDto(
    id = id,
    name = name,
    kind = kind,
    email = EmailDestinationDto(emailRecipients).takeIf { kind == DestinationKind.EMAIL && emailRecipients.isNotEmpty() },
    slack = slackChannelId?.let { SlackDestinationDto(it, botTokenSet = slackBotToken != null) }.takeIf { kind == DestinationKind.SLACK },
    options = options.map { DestinationOptionDto(it.id, it.name, it.slackId) },
    createdAt = createdAt,
    updatedAt = updatedAt,
)

fun Policy.toDto() = PolicyDto(id, name, grouping, closeOnRecovery, maxAgeSeconds, destinationIds, options, enabled, createdAt, updatedAt)

fun Condition.toDto() = ConditionDto(
    id = id,
    policy = policyId,
    name = name,
    description = description,
    severity = severity,
    enabled = enabled,
    definition = definition,
    lastEvaluatedAt = lastEvaluatedAt,
    failure = failingSince?.let { ConditionFailureDto(it, failure.orEmpty()) },
    createdAt = createdAt,
    updatedAt = updatedAt,
)

fun Issue.toDto() = IssueDto(
    id = id,
    policy = policyId,
    condition = conditionId,
    signal = signal,
    state = state,
    title = title,
    openedAt = openedAt,
    closedAt = closedAt,
    closeReason = closeReason,
    closedBy = closedBy,
    signals = signals.map { IssueSignalDto(it.conditionId, it.signal, it.lastValue, it.lastAt) },
)

fun IssueEvent.toDto() = IssueEventDto(kind, at, conditionId, signal, value, message)
