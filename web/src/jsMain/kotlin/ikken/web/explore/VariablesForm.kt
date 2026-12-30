package ikken.web.explore

import androidx.compose.runtime.Composable
import ikken.shared.VariableType
import ikken.web.LocalMessages
import ikken.web.ui.Checkbox
import ikken.web.ui.ControlLine
import ikken.web.ui.Field
import ikken.web.ui.InputGroup
import ikken.web.ui.InputKind
import ikken.web.ui.NamedRow
import ikken.web.ui.Select
import ikken.web.ui.SelectOption
import ikken.web.ui.Sized
import ikken.web.ui.TextInput

private const val TYPE_WIDTH_PX = 116
private const val VALUE_WIDTH_PX = 200

/**
 * One row per `{{variable}}` of the query that is not built in: type, list toggle and value. After a run that found
 * a variable without a usable value, those rows say what is wrong.
 *
 * `column` is offered here as it is to a dashboard's filters (`02` §2): its value goes into the statement as a
 * quoted identifier instead of being bound, so `SELECT {{dim}} … GROUP BY {{dim}}` picks the column. A dashboard
 * confines it to a list of names its author wrote, because a viewer picks from it; here the one who picks is the
 * one writing the SQL.
 */
@Composable
fun VariablesForm(state: ExploreState) {
    val messages = LocalMessages.current
    if (state.variableNames.isEmpty()) return
    InputGroup(messages.variables) {
        state.variableNames.forEach { name ->
            val draft = state.draft(name)
            val typeName = draft.type.name.lowercase()
            val error = when {
                draft.text.isBlank() -> messages.variableValueMissing.takeIf { state.variablesChecked }
                draft.value(state.timezone) == null -> messages.variableValueInvalid(typeName, draft.list)
                else -> null
            }
            NamedRow(name) {
                Sized(TYPE_WIDTH_PX) {
                    Field("${messages.variableType}: $name", labelHidden = true) { field ->
                        Select(field, typeName, VariableType.entries.map { it.name.lowercase() }.map { SelectOption(it, it) }) {
                            val picked = VariableType.valueOf(it.uppercase())
                            // A column is one identifier, never a list (`02` §2), so picking it drops the list.
                            state.setDraft(name, state.draft(name).copy(type = picked, list = draft.list && picked != VariableType.COLUMN, text = ""))
                        }
                    }
                }
                ControlLine {
                    Checkbox(messages.variableList, draft.list, disabled = draft.type == VariableType.COLUMN) {
                        state.setDraft(name, state.draft(name).copy(list = it, text = ""))
                    }
                }
                Sized(VALUE_WIDTH_PX, grow = true) {
                    val hint = when {
                        draft.list -> messages.variableListHint
                        draft.type == VariableType.COLUMN -> messages.variableColumnHint
                        else -> null
                    }
                    Field(messages.variableValue(name), hint = hint, error = error, labelHidden = true) { field ->
                        when {
                            draft.type == VariableType.BOOL && !draft.list ->
                                Select(field, draft.text, listOf(SelectOption("", messages.notSet), SelectOption("true", "true"), SelectOption("false", "false"))) {
                                    state.setDraft(name, state.draft(name).copy(text = it))
                                }
                            else -> TextInput(
                                field, draft.text,
                                kind = when (draft.type.takeUnless { draft.list }) {
                                    VariableType.DATE -> InputKind.DATE
                                    VariableType.DATETIME -> InputKind.DATE_TIME
                                    else -> InputKind.TEXT
                                },
                            ) { state.setDraft(name, state.draft(name).copy(text = it)) }
                        }
                    }
                }
            }
        }
    }
}
