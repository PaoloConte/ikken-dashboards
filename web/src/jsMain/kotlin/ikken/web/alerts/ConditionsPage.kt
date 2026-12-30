package ikken.web.alerts

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.ConditionDto
import ikken.shared.PolicyDto
import ikken.shared.Role
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.Router
import ikken.web.alertConditionPath
import ikken.web.alertPolicyPath
import ikken.web.includes
import ikken.web.newAlertConditionPath
import ikken.web.pages.LoadedContent
import ikken.web.ui.Badge
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.CellRow
import ikken.web.ui.Column
import ikken.web.ui.DataTable
import ikken.web.ui.EmptyState
import ikken.web.ui.Glyph
import ikken.web.ui.Page
import ikken.web.ui.PageHeader
import ikken.web.ui.BareSwitch
import ikken.web.ui.Text
import ikken.web.ui.TextLink
import ikken.web.ui.TextStyle
import ikken.web.ui.Toasts
import ikken.web.ui.Tone
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Text as HtmlText

private class ConditionsData(val conditions: List<ConditionDto>, val policies: List<PolicyDto>)

/**
 * Alerts → Conditions (contract 09 §8, Q16): every condition, the policy each refers to shown as one of its settings.
 * Every role reads them, editors make them.
 */
@Composable
fun ConditionsPage(role: Role) {
    val messages = LocalMessages.current
    val texts = messages.alerts
    val scope = rememberCoroutineScope()
    val editor = role.includes(Role.EDITOR)
    var data by remember { mutableStateOf<ApiResult<ConditionsData>?>(null) }

    suspend fun load() {
        data = when (val conditions = Api.alertConditions()) {
            is ApiResult.Failure -> conditions
            is ApiResult.Success -> when (val policies = Api.alertPolicies()) {
                is ApiResult.Failure -> policies
                is ApiResult.Success -> ApiResult.Success(ConditionsData(conditions.value, policies.value))
            }
        }
    }
    LaunchedEffect(Unit) { load() }

    Page {
        PageHeader(texts.conditions, texts.conditionsIntro) {
            if (editor) Button(texts.newCondition, ButtonVariant.PRIMARY, Glyph.PLUS) { Router.navigate(newAlertConditionPath()) }
        }
        LoadedContent(data, onRetry = {
            data = null
            scope.launch { load() }
        }) { current ->
            if (current.conditions.isEmpty()) {
                EmptyState(Glyph.CHART, texts.noConditionsTitle, texts.noConditionsText)
            } else {
                ConditionsTable(current.conditions, current.policies.associate { it.id to it.name }, editor)
            }
        }
    }
}

/**
 * [conditions] with the policy each refers to, by [policyNames], their rule and last evaluation; with no [policyNames],
 * no policy column (a policy's own page). Editors open a condition from its name and turn it on or off from its row.
 */
@Composable
internal fun ConditionsTable(conditions: List<ConditionDto>, policyNames: Map<String, String>?, editor: Boolean) {
    val messages = LocalMessages.current
    val texts = messages.alerts
    val formats = LocalFormats.current
    val scope = rememberCoroutineScope()
    // The conditions turned on or off here, as the server answered, over those the page loaded.
    val changed = remember { mutableStateMapOf<String, ConditionDto>() }
    val pending = remember { mutableStateMapOf<String, Boolean>() }
    val rows = conditions.map { changed[it.id] ?: it }
    val nameColumn = Column<ConditionDto>(texts.name) { condition ->
        CellRow {
            if (editor) {
                TextLink(condition.name, alertConditionPath(condition.id)) { Router.navigate(alertConditionPath(condition.id)) }
            } else {
                Text(condition.name)
            }
            // Editors see it in the Enabled column.
            if (!condition.enabled && !editor) Badge(texts.disabled)
            if (condition.failure != null) Badge(texts.failing, Tone.DANGER)
        }
    }
    val policyColumn = Column<ConditionDto>(texts.policy) { condition ->
        TextLink(policyNames?.get(condition.policy) ?: condition.policy, alertPolicyPath(condition.policy)) { Router.navigate(alertPolicyPath(condition.policy)) }
    }
    val evaluationColumn = Column<ConditionDto>(texts.lastEvaluation) { condition ->
        Text(condition.lastEvaluatedAt?.let { formats.dateTime(it) } ?: texts.neverEvaluated, TextStyle.SECONDARY)
        // A failure can be long: it wraps rather than widening the table past its edge.
        condition.failure?.let { failure -> Div({ classes("whitespace-normal", "text-xs", "text-danger") }) { HtmlText(failure.message) } }
    }
    val enabledColumn = Column<ConditionDto>(texts.enabled) { condition ->
        BareSwitch(texts.enabled, condition.enabled) { enabled ->
            if (pending[condition.id] != true) {
                pending[condition.id] = true
                scope.launch {
                    when (val result = Api.setAlertConditionEnabled(condition.id, enabled)) {
                        is ApiResult.Success -> changed[condition.id] = result.value
                        is ApiResult.Failure -> Toasts.show(messages.error(result.kind), Tone.DANGER)
                    }
                    pending.remove(condition.id)
                }
            }
        }
    }
    DataTable(
        columns = listOfNotNull(nameColumn, policyColumn.takeIf { policyNames != null }, evaluationColumn, enabledColumn.takeIf { editor }),
        rows = rows,
        rowKey = { it.id },
    )
}
