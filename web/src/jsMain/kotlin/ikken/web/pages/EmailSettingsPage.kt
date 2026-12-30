package ikken.web.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.ErrorKind
import ikken.shared.MailProvider
import ikken.shared.MailSecurity
import ikken.shared.MailSettingsDto
import ikken.shared.MailTestResult
import ikken.shared.SaveMailSettingsRequest
import ikken.shared.SendTestMailRequest
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.FormErrorBanner
import ikken.web.FormState
import ikken.web.LocalMessages
import ikken.web.ui.Banner
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.Field
import ikken.web.ui.FieldRow
import ikken.web.ui.FormActions
import ikken.web.ui.FormColumn
import ikken.web.ui.InputKind
import ikken.web.ui.NumberInput
import ikken.web.ui.Page
import ikken.web.ui.PageHeader
import ikken.web.ui.Panel
import ikken.web.ui.Select
import ikken.web.ui.SelectOption
import ikken.web.ui.Stack
import ikken.web.ui.SubmitForm
import ikken.web.ui.Switch
import ikken.web.ui.TextInput
import ikken.web.ui.Toasts
import ikken.web.ui.Tone
import kotlinx.coroutines.launch

/** `/admin/email` (admin): the mail server Ikken sends with (ADR 0023). [adminEmail] is where a test email goes by default. */
@Composable
fun EmailSettingsPage(adminEmail: String) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    var settings by remember { mutableStateOf<ApiResult<MailSettingsDto>?>(null) }
    LaunchedEffect(Unit) { settings = Api.mailSettings() }

    Page {
        PageHeader(messages.emailSettings, messages.emailIntro)
        LoadedContent(settings, onRetry = {
            settings = null
            scope.launch { settings = Api.mailSettings() }
        }) { loaded -> EmailSettingsForm(loaded, adminEmail) { settings = ApiResult.Success(it) } }
    }
}

/** The port mail servers usually listen on for [security]. */
private fun usualPort(security: MailSecurity) = when (security) {
    MailSecurity.NONE -> 25
    MailSecurity.STARTTLS -> 587
    MailSecurity.TLS -> 465
}

private val USUAL_PORTS = MailSecurity.entries.map { usualPort(it).toString() }

@Composable
private fun EmailSettingsForm(saved: MailSettingsDto, adminEmail: String, onSaved: (MailSettingsDto) -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val form = remember { FormState("provider", "host", "port", "security", "username", "password", "from_address", "from_name", "recipient") }
    var provider by remember(saved) { mutableStateOf(saved.provider) }
    var host by remember(saved) { mutableStateOf(saved.host) }
    var port by remember(saved) { mutableStateOf(saved.port.toString()) }
    var security by remember(saved) { mutableStateOf(saved.security) }
    var username by remember(saved) { mutableStateOf(saved.username.orEmpty()) }
    var password by remember(saved) { mutableStateOf("") }
    var fromAddress by remember(saved) { mutableStateOf(saved.fromAddress) }
    var fromName by remember(saved) { mutableStateOf(saved.fromName.orEmpty()) }
    var enabled by remember(saved) { mutableStateOf(saved.enabled) }
    var recipient by remember { mutableStateOf(adminEmail) }
    var testing by remember { mutableStateOf(false) }
    var tested by remember { mutableStateOf<ApiResult<MailTestResult>?>(null) }

    // A port that is not a number is sent as 0, which the server refuses at the field with the range it accepts.
    fun request() = SaveMailSettingsRequest(
        provider, host, port.toIntOrNull() ?: 0, security, username.trim().takeIf { it.isNotEmpty() }, password.takeIf { it.isNotEmpty() },
        fromAddress, fromName.trim().takeIf { it.isNotEmpty() }, enabled,
    )

    fun save() {
        tested = null
        scope.launch {
            form.submit({ Api.saveMailSettings(request()) }) {
                Toasts.show(messages.changesSaved)
                onSaved(it)
            }
        }
    }

    fun sendTest() {
        testing = true
        tested = null
        scope.launch {
            val result = Api.testMail(SendTestMailRequest(request(), recipient.trim().takeIf { it.isNotEmpty() }))
            // A missing host or a malformed address: shown at its field, like a refused save.
            if (result is ApiResult.Failure && result.kind == ErrorKind.VALIDATION) form.submit({ result }) {} else tested = result
            testing = false
        }
    }

    // The stored password belongs to the host and username it was saved for (contract of `PUT /api/admin/email`).
    val storedPasswordApplies = saved.hasPassword && host.trim() == saved.host && username.trim() == saved.username.orEmpty()

    SubmitForm(::save) {
        Stack {
            Panel(messages.emailServerPanel) {
                FormColumn {
                    Field(messages.emailProvider, hint = messages.emailProviderHint, error = form.fieldError("provider")) { field ->
                        Select(field, provider.name, MailProvider.entries.map { SelectOption(it.name, messages.mailProviderName(it)) }) {
                            provider = MailProvider.valueOf(it)
                        }
                    }
                    FieldRow {
                        Field(messages.host, error = form.fieldError("host")) { field ->
                            TextInput(field, host, autocomplete = "off", required = true) { host = it }
                        }
                        Field(messages.port, error = form.fieldError("port")) { field -> NumberInput(field, port) { port = it } }
                    }
                    Field(messages.emailSecurity, error = form.fieldError("security")) { field ->
                        Select(field, security.name, MailSecurity.entries.map { SelectOption(it.name, messages.mailSecurityName(it)) }) { chosen ->
                            val next = MailSecurity.valueOf(chosen)
                            // The usual port follows the security, unless the admin typed a port of their own.
                            if (port in USUAL_PORTS) port = usualPort(next).toString()
                            security = next
                        }
                    }
                    Field(messages.emailUsername, hint = messages.emailUsernameHint, error = form.fieldError("username")) { field ->
                        TextInput(field, username, autocomplete = "off") { username = it }
                    }
                    Field(messages.password, hint = messages.emailPasswordHint, error = form.fieldError("password")) { field ->
                        TextInput(
                            field, password, InputKind.PASSWORD, autocomplete = "new-password",
                            placeholder = messages.emailPasswordStored.takeIf { storedPasswordApplies },
                        ) { password = it }
                    }
                    Field(messages.emailFromAddress, hint = messages.emailFromAddressHint, error = form.fieldError("from_address")) { field ->
                        TextInput(field, fromAddress, InputKind.EMAIL, autocomplete = "off", required = true) { fromAddress = it }
                    }
                    Field(messages.emailFromName, hint = messages.emailFromNameHint, error = form.fieldError("from_name")) { field ->
                        TextInput(field, fromName, autocomplete = "off") { fromName = it }
                    }
                    Field(messages.emailTestRecipient, hint = messages.emailTestHint, error = form.fieldError("recipient")) { field ->
                        TextInput(field, recipient, InputKind.EMAIL, autocomplete = "off") { recipient = it }
                    }
                    FormActions {
                        Button(messages.emailSendTest, loading = testing, disabled = form.submitting) { sendTest() }
                    }
                    when (val got = tested) {
                        null -> {}
                        is ApiResult.Success ->
                            if (got.value.ok) Banner(Tone.SUCCESS, messages.emailTestOk)
                            else Banner(Tone.DANGER, got.value.message.orEmpty(), messages.emailTestFailed)
                        is ApiResult.Failure -> Banner(Tone.DANGER, messages.error(got.kind), messages.emailTestFailed)
                    }
                    Switch(messages.emailEnabled, enabled, hint = messages.emailEnabledHint) { enabled = it }
                }
            }
            FormErrorBanner(form)
            FormActions {
                Button(messages.save, ButtonVariant.PRIMARY, submit = true, loading = form.submitting, disabled = testing)
            }
        }
    }
}
