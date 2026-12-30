package ikken.web.alerts

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.DEFAULT_ISSUE_MAX_AGE_SECONDS
import ikken.shared.ConditionDto
import ikken.shared.DestinationDto
import ikken.shared.FieldErrorCode
import ikken.shared.IssueGrouping
import ikken.shared.PolicyDto
import ikken.shared.Role
import ikken.shared.SavePolicyRequest
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.FormErrorBanner
import ikken.web.FormState
import ikken.web.LocalMessages
import ikken.web.fieldErrorText
import ikken.web.Route
import ikken.web.Router
import ikken.web.alertPolicyPath
import ikken.web.includes
import ikken.web.pages.LoadedContent
import ikken.web.ui.Badge
import ikken.web.ui.Banner
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.CellRow
import ikken.web.ui.Checkbox
import ikken.web.ui.GroupError
import ikken.web.ui.Column
import ikken.web.ui.ConfirmDialog
import ikken.web.ui.DataTable
import ikken.web.ui.EmptyState
import ikken.web.ui.Field
import ikken.web.ui.FieldGroup
import ikken.web.ui.FormActions
import ikken.web.ui.FormColumn
import ikken.web.ui.Glyph
import ikken.web.ui.NumberInput
import ikken.web.ui.Page
import ikken.web.ui.PageHeader
import ikken.web.ui.SectionTitle
import ikken.web.ui.Panel
import ikken.web.ui.Row
import ikken.web.ui.Select
import ikken.web.ui.SelectOption
import ikken.web.ui.Stack
import ikken.web.ui.SubmitForm
import ikken.web.ui.Switch
import ikken.web.ui.Text
import ikken.web.ui.TextInput
import ikken.web.ui.TextLink
import ikken.web.ui.TextStyle
import ikken.web.ui.Toasts
import ikken.web.ui.Tone
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Div
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private const val HOUR_SECONDS = 3600

/** How many entries of a list the form looks for errors on. */
private const val MAX_LISTED_ERRORS = 50

/** [seconds] in hours as people write them: `24`, `1.5`. */
/** [seconds] in hours, to at most 4 decimals with trailing zeros dropped (90 s → "0.025"). */
private fun hours(seconds: Int): String {
    val tenThousandths = (seconds.toDouble() * 10_000 / HOUR_SECONDS).roundToLong()
    val decimals = (tenThousandths % 10_000).toString().padStart(4, '0').trimEnd('0')
    return (tenThousandths / 10_000).toString() + if (decimals.isEmpty()) "" else ".$decimals"
}

/** Alerts → Policies (contract 09 §8): every role reads them, editors make them. */
@Composable
fun PoliciesPage(role: Role) {
    val messages = LocalMessages.current
    val texts = messages.alerts
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<ApiResult<List<PolicyDto>>?>(null) }
    var creating by remember { mutableStateOf(false) }
    val editor = role.includes(Role.EDITOR)

    suspend fun load() {
        data = Api.alertPolicies()
    }
    LaunchedEffect(Unit) { load() }

    if (creating) {
        PolicyForm(null, onCancel = { creating = false }) { saved ->
            Toasts.show(texts.policySaved)
            Router.navigate(alertPolicyPath(saved.id))
        }
    } else Page {
        PageHeader(texts.policies, texts.policiesIntro) {
            if (editor) Button(texts.newPolicy, ButtonVariant.PRIMARY, Glyph.PLUS) { creating = true }
        }
        LoadedContent(data, onRetry = {
            data = null
            scope.launch { load() }
        }) { policies ->
            if (policies.isEmpty()) {
                EmptyState(Glyph.BELL, texts.noPoliciesTitle, texts.noPoliciesText)
            } else {
                DataTable(
                    columns = listOf(
                        Column(texts.name) { policy ->
                            CellRow {
                                TextLink(policy.name, alertPolicyPath(policy.id)) { Router.navigate(alertPolicyPath(policy.id)) }
                                if (!policy.enabled) Badge(texts.disabled)
                            }
                        },
                        Column(texts.grouping) { Text(texts.groupingName(it.grouping)) },
                        Column(texts.policyDestinations) { Text(it.destinations.size.toString()) },
                    ),
                    rows = policies,
                    rowKey = { it.id },
                )
            }
        }
    }
}

private class PolicyData(val policy: PolicyDto, val destinations: List<DestinationDto>, val conditions: List<ConditionDto>)

/** One policy: what it does and where it sends. Conditions refer to it; it does not hold them (contract 09 Q16). */
@Composable
fun PolicyPage(policyId: String, role: Role) {
    val messages = LocalMessages.current
    val texts = messages.alerts
    val scope = rememberCoroutineScope()
    val editor = role.includes(Role.EDITOR)
    var data by remember(policyId) { mutableStateOf<ApiResult<PolicyData>?>(null) }
    var editing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var deletingBusy by remember { mutableStateOf(false) }

    suspend fun load() {
        data = when (val policy = Api.alertPolicy(policyId)) {
            is ApiResult.Failure -> policy
            // Every role reads conditions; the ones that refer to this policy are its "Used by".
            is ApiResult.Success -> when (val conditions = Api.alertConditions()) {
                is ApiResult.Failure -> conditions
                // A viewer may not read destinations: the policy then names how many it sends to.
                is ApiResult.Success -> ApiResult.Success(
                    PolicyData(
                        policy.value,
                        (Api.alertDestinations().takeIf { editor } as? ApiResult.Success)?.value.orEmpty(),
                        conditions.value.filter { it.policy == policyId },
                    ),
                )
            }
        }
    }
    LaunchedEffect(policyId) { load() }

    val loaded = (data as? ApiResult.Success)?.value
    if (editing && loaded != null) {
        PolicyForm(loaded.policy, onCancel = { editing = false }) {
            editing = false
            Toasts.show(texts.policySaved)
            scope.launch { load() }
        }
    } else Page {
        LoadedContent(data, onRetry = {
            data = null
            scope.launch { load() }
        }) { current ->
            val policy = current.policy
            PageHeader(policy.name) {
                Button(texts.policies, ButtonVariant.GHOST) { Router.navigate(Route.ALERT_POLICIES.path) }
                if (editor) {
                    Button(messages.edit, ButtonVariant.SECONDARY, Glyph.EDIT) { editing = true }
                    Button(messages.delete, ButtonVariant.GHOST, Glyph.TRASH) { deleting = true }
                }
            }
            Stack {
                Row {
                    Badge(if (policy.enabled) texts.enabled else texts.disabled, if (policy.enabled) Tone.SUCCESS else Tone.NEUTRAL)
                    Text(texts.groupingName(policy.grouping), TextStyle.SECONDARY)
                    if (policy.closeOnRecovery) Text(texts.closeOnRecovery, TextStyle.SECONDARY)
                    Text(policy.maxAgeSeconds?.let { "${texts.maxAgeHours}: ${hours(it)}" } ?: texts.neverForceClose, TextStyle.SECONDARY)
                }
                // Each destination with the options the policy chose for it: "Ops (Mario, Luigi)".
                val names = current.destinations.filter { it.id in policy.destinations }.map { destination ->
                    val chosen = policy.options[destination.id].orEmpty()
                    val options = destination.options.filter { it.id in chosen }.map { it.name }
                    destination.name + options.takeIf { it.isNotEmpty() }?.joinToString(", ", " (", ")").orEmpty()
                }
                Text("${texts.policyDestinations}: ${names.ifEmpty { listOf(policy.destinations.size.toString()) }.joinToString(", ")}", TextStyle.SECONDARY)
                SectionTitle(texts.usedBy)
                if (current.conditions.isEmpty()) Text(texts.policyUnused, TextStyle.SECONDARY)
                else ConditionsTable(current.conditions, policyNames = null, editor = editor)
            }
        }
    }

    if (deleting && loaded != null) {
        ConfirmDialog(
            title = texts.deletePolicyTitle(loaded.policy.name),
            message = texts.deletePolicyText,
            confirmLabel = messages.delete,
            danger = true,
            busy = deletingBusy,
            onConfirm = {
                deletingBusy = true
                scope.launch {
                    when (val result = Api.deleteAlertPolicy(loaded.policy.id)) {
                        is ApiResult.Success -> {
                            Toasts.show(texts.policyDeleted)
                            Router.navigate(Route.ALERT_POLICIES.path)
                        }
                        // Conditions that refer to it keep it (Q16): the refusal names them.
                        is ApiResult.Failure -> Toasts.show(
                            result.details?.alertConditions?.let { used -> texts.policyInUse(used.map { it.name }) } ?: messages.error(result.kind),
                            Tone.DANGER,
                        )
                    }
                    deleting = false
                    deletingBusy = false
                }
            },
            onDismiss = { deleting = false },
        )
    }
}

/** The form of a new policy or of [policy]; the destinations to choose from are loaded with it. */
@Composable
private fun PolicyForm(policy: PolicyDto?, onCancel: () -> Unit, onSaved: (PolicyDto) -> Unit) {
    val messages = LocalMessages.current
    val texts = messages.alerts
    val scope = rememberCoroutineScope()
    val form = remember { FormState("name", "grouping", "max_age_seconds", *(0 until MAX_LISTED_ERRORS).map { "destinations[$it]" }.toTypedArray()) }
    var name by remember { mutableStateOf(policy?.name.orEmpty()) }
    var grouping by remember { mutableStateOf(policy?.grouping ?: IssueGrouping.PER_SIGNAL) }
    var closeOnRecovery by remember { mutableStateOf(policy?.closeOnRecovery ?: true) }
    var neverByAge by remember { mutableStateOf(policy != null && policy.maxAgeSeconds == null) }
    var maxAgeHours by remember { mutableStateOf(hours(policy?.maxAgeSeconds ?: DEFAULT_ISSUE_MAX_AGE_SECONDS)) }
    var destinations by remember { mutableStateOf(policy?.destinations.orEmpty().toSet()) }
    // By destination id, the options chosen for it; kept while a destination is unticked, sent only for those ticked.
    var options by remember { mutableStateOf(policy?.options.orEmpty().mapValues { it.value.toSet() }) }
    var enabled by remember { mutableStateOf(policy?.enabled ?: true) }
    var available by remember { mutableStateOf<List<DestinationDto>?>(null) }
    LaunchedEffect(Unit) { available = (Api.alertDestinations() as? ApiResult.Success)?.value.orEmpty() }

    fun submit() {
        scope.launch {
            val request = SavePolicyRequest(
                name = name,
                grouping = grouping,
                closeOnRecovery = closeOnRecovery,
                // Hours as typed, fractions kept (5400 s is 1.5); a value that is not a number is sent as 0, which the
                // server refuses on the field.
                maxAgeSeconds = if (neverByAge) null else ((maxAgeHours.trim().toDoubleOrNull() ?: 0.0) * HOUR_SECONDS).roundToInt(),
                destinations = destinations.toList(),
                options = options.filterKeys { it in destinations }.mapValues { it.value.toList() }.filterValues { it.isNotEmpty() },
                enabled = enabled,
            )
            form.submit({ Api.saveAlertPolicy(policy?.id, request) }, onSaved)
        }
    }

    Page {
        PageHeader(policy?.let { messages.editTitle(it.name) } ?: texts.newPolicy)
        SubmitForm(::submit) {
            Stack {
                Panel(messages.general) {
                    FormColumn {
                        Field(texts.name, error = form.fieldError("name")) { field ->
                            TextInput(field, name, autocomplete = "off", required = true) { name = it }
                        }
                        Field(
                            texts.grouping,
                            hint = if (policy == null) texts.groupingHint else "${texts.groupingHint} ${texts.groupingChangeHint}",
                            error = form.fieldError("grouping"),
                        ) { field ->
                            Select(field, grouping.name, IssueGrouping.entries.map { SelectOption(it.name, texts.groupingName(it)) }) {
                                grouping = IssueGrouping.valueOf(it)
                            }
                        }
                        Switch(texts.closeOnRecovery, closeOnRecovery, texts.closeOnRecoveryHint) { closeOnRecovery = it }
                        Switch(texts.neverForceClose, neverByAge) { neverByAge = it }
                        if (!neverByAge) {
                            // The server's bound is in seconds; the field is in hours.
                            val maxAgeError = form.error("max_age_seconds")?.let { if (it.code == FieldErrorCode.TOO_SMALL) texts.maxAgeTooSmall else messages.fieldErrorText(it) }
                            Field(texts.maxAgeHours, hint = texts.maxAgeHint, error = maxAgeError) { field ->
                                NumberInput(field, maxAgeHours) { maxAgeHours = it }
                            }
                        }
                        Switch(texts.enabled, enabled) { enabled = it }
                    }
                }
                Panel(texts.policyNotifications, texts.policyNotificationsHint) {
                    // The first destination the server refused answers for the list.
                    destinations.indices.firstNotNullOfOrNull { form.fieldError("destinations[$it]") }?.let { Banner(Tone.DANGER, it) }
                    FieldGroup(texts.policyDestinations) {
                        val choices = available
                        when {
                            choices == null -> Text(messages.loading, TextStyle.SECONDARY)
                            choices.isEmpty() -> Text(texts.noDestinationsToChoose, TextStyle.SECONDARY)
                            else -> choices.forEach { destination ->
                                Checkbox("${destination.name} (${texts.kindName(destination.kind)})", destination.id in destinations) { checked ->
                                    destinations = if (checked) destinations + destination.id else destinations - destination.id
                                }
                                // Its options, by name only: what one does is the destination's own (people a Slack
                                // destination tags). The first one the server refused answers for them.
                                if (destination.id in destinations && destination.options.isNotEmpty()) {
                                    val chosen = options[destination.id].orEmpty()
                                    Div({ classes("flex", "flex-col", "gap-1.5", "pl-6") }) {
                                        destination.options.forEach { option ->
                                            Checkbox(option.name, option.id in chosen) { checked ->
                                                // The choices as they are now, not as composed: a checkbox may keep an older callback.
                                                val current = options[destination.id].orEmpty()
                                                options = options + (destination.id to if (checked) current + option.id else current - option.id)
                                            }
                                        }
                                        chosen.indices.firstNotNullOfOrNull { form.fieldError("options.${destination.id}[$it]") }?.let { GroupError(it) }
                                    }
                                }
                            }
                        }
                    }
                }
                FormErrorBanner(form)
                FormActions {
                    Button(if (policy == null) texts.newPolicy else messages.save, ButtonVariant.PRIMARY, submit = true, loading = form.submitting, disabled = form.submitting)
                    Button(messages.cancel, ButtonVariant.GHOST, onClick = onCancel)
                }
            }
        }
    }
}
