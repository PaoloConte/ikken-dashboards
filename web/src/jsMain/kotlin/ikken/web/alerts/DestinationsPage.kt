package ikken.web.alerts

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.DestinationDto
import ikken.shared.DestinationKind
import ikken.shared.ErrorKind
import ikken.shared.MAX_DESTINATION_OPTIONS
import ikken.shared.SaveDestinationOption
import ikken.shared.SaveDestinationRequest
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.FormErrorBanner
import ikken.web.FormState
import ikken.web.LocalMessages
import ikken.web.failureText
import ikken.web.pages.LoadedContent
import ikken.web.ui.Banner
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.Column
import ikken.web.ui.ConfirmDialog
import ikken.web.ui.DataTable
import ikken.web.ui.EmptyState
import ikken.web.ui.Field
import ikken.web.ui.FormActions
import ikken.web.ui.FieldGroup
import ikken.web.ui.FormColumn
import ikken.web.ui.Glyph
import ikken.web.ui.GroupError
import ikken.web.ui.IconButton
import ikken.web.ui.InputKind
import ikken.web.ui.MenuItem
import ikken.web.ui.MenuSeparator
import ikken.web.ui.Page
import ikken.web.ui.PageHeader
import ikken.web.ui.Panel
import ikken.web.ui.RowMenu
import ikken.web.ui.Select
import ikken.web.ui.SelectOption
import ikken.web.ui.Stack
import ikken.web.ui.SubmitForm
import ikken.web.ui.Text
import ikken.web.ui.TextArea
import ikken.web.ui.TextInput
import ikken.web.ui.TextStyle
import ikken.web.ui.Toasts
import ikken.web.ui.Tone
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Div

/** How many recipients the form looks for errors on. */
private const val MAX_LISTED_ERRORS = 50

/** A person to tag as the form edits it: [id] is the option's, null until it is saved. */
private data class PersonRow(val id: String?, val name: String, val slackId: String)

/** A delete waiting for its confirmation; [policies] are those that send to it, once the server named them. */
private class Deleting(val destination: DestinationDto, val policies: List<String>? = null)

/** Admin → Alert destinations (contract 09 §8): email lists and Slack channels, with "Send a test". */
@Composable
fun DestinationsPage() {
    val messages = LocalMessages.current
    val texts = messages.alerts
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<ApiResult<List<DestinationDto>>?>(null) }
    var editing by remember { mutableStateOf<DestinationDto?>(null) }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Deleting?>(null) }
    var deletingBusy by remember { mutableStateOf(false) }

    suspend fun load() {
        data = Api.alertDestinations()
    }
    LaunchedEffect(Unit) { load() }

    if (creating || editing != null) {
        DestinationForm(editing, onCancel = {
            creating = false
            editing = null
        }) {
            creating = false
            editing = null
            Toasts.show(texts.destinationSaved)
            scope.launch { load() }
        }
    } else Page {
        PageHeader(texts.destinations, texts.destinationsIntro) {
            Button(texts.newDestination, ButtonVariant.PRIMARY, Glyph.PLUS) { creating = true }
        }
        LoadedContent(data, onRetry = {
            data = null
            scope.launch { load() }
        }) { destinations ->
            if (destinations.isEmpty()) {
                EmptyState(Glyph.BELL, texts.noDestinationsTitle, texts.noDestinationsText)
            } else {
                DataTable(
                    columns = listOf(
                        Column(texts.name) { Text(it.name) },
                        Column(texts.kind) { Text(texts.kindName(it.kind)) },
                        Column(texts.sendsTo) { destination ->
                            Text(destination.email?.recipients?.joinToString(", ") ?: destination.slack?.channelId.orEmpty(), TextStyle.MONO)
                        },
                    ),
                    rows = destinations,
                    rowKey = { it.id },
                ) { destination ->
                    RowMenu(messages.actions) {
                        MenuItem(texts.sendTest, Glyph.SEND) {
                            scope.launch {
                                when (val result = Api.testAlertDestination(destination.id)) {
                                    is ApiResult.Success -> Toasts.show(texts.testSent)
                                    // The mail server's or Slack's own words: what the admin needs to fix it.
                                    is ApiResult.Failure -> Toasts.show(result.message ?: messages.failureText(result), Tone.DANGER)
                                }
                            }
                        }
                        MenuItem(messages.edit, Glyph.EDIT) { editing = destination }
                        MenuSeparator()
                        MenuItem(messages.delete, Glyph.TRASH, danger = true) { deleting = Deleting(destination) }
                    }
                }
            }
        }
    }

    deleting?.let { pending ->
        ConfirmDialog(
            title = texts.deleteDestinationTitle(pending.destination.name),
            message = pending.policies?.let(texts::destinationInUse) ?: texts.deleteDestinationText,
            confirmLabel = if (pending.policies == null) messages.delete else texts.deleteAnyway,
            danger = true,
            busy = deletingBusy,
            onConfirm = {
                deletingBusy = true
                scope.launch {
                    when (val result = Api.deleteAlertDestination(pending.destination.id, confirm = pending.policies != null)) {
                        is ApiResult.Success -> {
                            Toasts.show(texts.destinationDeleted)
                            deleting = null
                        }
                        is ApiResult.Failure -> {
                            val policies = result.details?.alertPolicies
                            if (result.kind == ErrorKind.CONFLICT && policies != null) {
                                // Policies send to it: ask once more, naming them, unless the dialog was cancelled meanwhile.
                                if (deleting != null) deleting = Deleting(pending.destination, policies.map { it.name })
                            } else {
                                Toasts.show(messages.error(result.kind), Tone.DANGER)
                                deleting = null
                            }
                        }
                    }
                    deletingBusy = false
                    load()
                }
            },
            onDismiss = { deleting = null },
        )
    }
}

/** The form of a new destination or of [destination]; the fields follow the kind. */
@Composable
private fun DestinationForm(destination: DestinationDto?, onCancel: () -> Unit, onSaved: () -> Unit) {
    val messages = LocalMessages.current
    val texts = messages.alerts
    val scope = rememberCoroutineScope()
    val form = remember {
        FormState(
            "name", "email_recipients", "slack_channel_id", "slack_bot_token", "options",
            *(0 until MAX_LISTED_ERRORS).map { "email_recipients[$it]" }.toTypedArray(),
            *(0 until MAX_DESTINATION_OPTIONS).flatMap { listOf("options[$it].id", "options[$it].name", "options[$it].slack_id") }.toTypedArray(),
        )
    }
    var name by remember { mutableStateOf(destination?.name.orEmpty()) }
    var kind by remember { mutableStateOf(destination?.kind ?: DestinationKind.EMAIL) }
    var recipients by remember { mutableStateOf(destination?.email?.recipients.orEmpty().joinToString("\n")) }
    var channelId by remember { mutableStateOf(destination?.slack?.channelId.orEmpty()) }
    var botToken by remember { mutableStateOf("") }
    var people by remember { mutableStateOf(destination?.options.orEmpty().map { PersonRow(it.id, it.name, it.slackId.orEmpty()) }) }
    val tokenStored = destination?.slack?.botTokenSet == true
    // The policies that tag people this save removes, once the server named them: saving again confirms.
    var removing by remember { mutableStateOf<List<String>?>(null) }

    fun submit(confirm: Boolean) {
        scope.launch {
            val request = when (kind) {
                DestinationKind.EMAIL -> SaveDestinationRequest(name, kind, emailRecipients = recipients.lines().map { it.trim() }.filter { it.isNotEmpty() })
                // An empty token keeps the stored one.
                DestinationKind.SLACK -> SaveDestinationRequest(
                    name, kind, slackChannelId = channelId, slackBotToken = botToken.takeIf { it.isNotBlank() },
                    options = people.map { SaveDestinationOption(it.id, it.name, it.slackId) },
                )
            }
            form.submit(
                { Api.saveAlertDestination(destination?.id, request, confirm) },
                handled = { failure ->
                    val policies = failure.details?.alertPolicies
                    (failure.kind == ErrorKind.CONFLICT && policies != null).also { if (it) removing = policies.orEmpty().map { policy -> policy.name } }
                },
            ) {
                removing = null
                onSaved()
            }
        }
    }

    Page {
        PageHeader(destination?.let { messages.editTitle(it.name) } ?: texts.newDestination)
        SubmitForm({ submit(confirm = false) }) {
            Stack {
                Panel(messages.general) {
                    FormColumn {
                        Field(texts.name, error = form.fieldError("name")) { field ->
                            TextInput(field, name, autocomplete = "off", required = true) { name = it }
                        }
                        Field(texts.kind) { field ->
                            // A saved destination keeps its kind (contract 09 §1).
                            Select(field, kind.name, DestinationKind.entries.map { SelectOption(it.name, texts.kindName(it)) }, disabled = destination != null) { kind = DestinationKind.valueOf(it) }
                        }
                        when (kind) {
                            DestinationKind.EMAIL -> Field(
                                texts.recipients,
                                hint = texts.recipientsHint,
                                // The first refused address answers for the list.
                                error = form.fieldError("email_recipients") ?: recipients.lines().indices.firstNotNullOfOrNull { form.fieldError("email_recipients[$it]") },
                            ) { field ->
                                TextArea(field, recipients, rows = 4, mono = true) { recipients = it }
                            }
                            DestinationKind.SLACK -> {
                                Banner(Tone.NEUTRAL, texts.slackSetupHint)
                                Field(texts.channelId, hint = texts.channelIdHint, error = form.fieldError("slack_channel_id")) { field ->
                                    TextInput(field, channelId, autocomplete = "off", mono = true) { channelId = it }
                                }
                                Field(texts.botToken, hint = texts.botTokenKeptHint.takeIf { tokenStored }, error = form.fieldError("slack_bot_token")) { field ->
                                    TextInput(field, botToken, InputKind.PASSWORD, autocomplete = "off", mono = true) { botToken = it }
                                }
                            }
                        }
                    }
                }
                if (kind == DestinationKind.SLACK) {
                    Panel(texts.mentions, texts.mentionsHint) {
                        PeopleFields(form, people) { change -> people = change(people) }
                    }
                }
                // The one conflict of this form: an email destination with no mail server to send through.
                FormErrorBanner(form, conflict = texts.mailNotConfigured)
                FormActions {
                    Button(if (destination == null) texts.newDestination else messages.save, ButtonVariant.PRIMARY, submit = true, loading = form.submitting, disabled = form.submitting)
                    Button(messages.cancel, ButtonVariant.GHOST, onClick = onCancel)
                }
            }
        }
    }

    removing?.let { policies ->
        ConfirmDialog(
            title = texts.mentions,
            message = texts.optionsInUse(policies),
            confirmLabel = texts.saveAnyway,
            busy = form.submitting,
            onConfirm = { submit(confirm = true) },
            onDismiss = { removing = null },
        )
    }
}

/**
 * A Slack destination's people to tag, its options: a name and a Slack ID on each line. [update] applies a change to
 * the list as it is when the change happens: an input may keep the callback of an earlier composition, so a change
 * built from [people] as composed could undo the one typed just before it (the name lost when the ID is typed).
 */
@Composable
private fun PeopleFields(form: FormState, people: List<PersonRow>, update: ((List<PersonRow>) -> List<PersonRow>) -> Unit) {
    val texts = LocalMessages.current.alerts
    FieldGroup(texts.mentions) {
        people.forEachIndexed { i, person ->
            Div({ classes("grid", "max-w-[560px]", "grid-cols-[minmax(0,1fr)_minmax(0,1fr)_auto]", "items-end", "gap-3") }) {
                // The column names show on the first line only; every line keeps them for screen readers.
                Field(texts.personName, error = form.fieldError("options[$i].name"), labelHidden = i > 0) { field ->
                    TextInput(field, person.name, autocomplete = "off") { name -> update { list -> list.replaced(i, list[i].copy(name = name)) } }
                }
                Field(
                    texts.slackId,
                    error = form.fieldError("options[$i].slack_id") ?: form.fieldError("options[$i].id"),
                    labelHidden = i > 0,
                ) { field ->
                    TextInput(field, person.slackId, autocomplete = "off", mono = true) { id -> update { list -> list.replaced(i, list[i].copy(slackId = id)) } }
                }
                IconButton(Glyph.TRASH, texts.removePerson) { update { list -> list.filterIndexed { j, _ -> j != i } } }
            }
        }
        form.fieldError("options")?.let { GroupError(it) }
        if (people.size < MAX_DESTINATION_OPTIONS) {
            Div({ classes("pt-1") }) {
                Button(texts.addPerson, ButtonVariant.GHOST, Glyph.PLUS) { update { list -> list + PersonRow(null, "", "") } }
            }
        }
    }
}

private fun <T> List<T>.replaced(index: Int, item: T): List<T> = mapIndexed { i, it -> if (i == index) item else it }
