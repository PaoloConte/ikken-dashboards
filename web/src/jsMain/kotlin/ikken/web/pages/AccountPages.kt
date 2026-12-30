package ikken.web.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.ChangePasswordRequest
import ikken.shared.Language
import ikken.shared.MeResponse
import ikken.shared.Preferences
import ikken.shared.Theme
import ikken.web.Api
import ikken.web.FormErrorBanner
import ikken.web.FormState
import ikken.web.LocalMessages
import ikken.web.availableTimezones
import ikken.web.browserLanguage
import ikken.web.browserTimezone
import ikken.web.languageName
import ikken.web.messagesFor
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.Field
import ikken.web.ui.FormActions
import ikken.web.ui.FormColumn
import ikken.web.ui.InputKind
import ikken.web.ui.Page
import ikken.web.ui.PageHeader
import ikken.web.ui.Panel
import ikken.web.ui.Select
import ikken.web.ui.SelectOption
import ikken.web.ui.SubmitForm
import ikken.web.ui.TextInput
import ikken.web.ui.Toasts
import kotlinx.coroutines.launch

/** Value of the "browser default" option: the preference is stored as null. */
private const val BROWSER_DEFAULT = ""

/** Every change is saved at once; the new preferences re-theme and re-translate the app through [onChanged]. */
@Composable
fun PreferencesPage(me: MeResponse, onChanged: (MeResponse) -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val form = remember { FormState("timezone") }
    val preferences = me.preferences
    val timezones = remember { availableTimezones() }

    fun save(changed: Preferences) {
        scope.launch {
            form.submit({ Api.updatePreferences(changed) }) {
                onChanged(it)
                Toasts.show(messagesFor(it.preferences.language).preferencesSaved)
            }
        }
    }

    Page {
        PageHeader(messages.preferences, messages.preferencesIntro)
        FormErrorBanner(form)
        Panel(messages.appearance, messages.appearanceIntro) {
            FormColumn {
                Field(messages.theme) { field ->
                    Select(
                        field,
                        value = (preferences.theme ?: Theme.SYSTEM).name,
                        options = Theme.entries.map { SelectOption(it.name, messages.theme(it)) },
                    ) { save(preferences.copy(theme = Theme.valueOf(it))) }
                }
            }
        }
        Panel(messages.languageAndRegion, messages.languageAndRegionIntro) {
            FormColumn {
                Field(messages.language) { field ->
                    Select(
                        field,
                        value = preferences.language?.name ?: BROWSER_DEFAULT,
                        options = listOf(SelectOption(BROWSER_DEFAULT, messages.browserDefault(languageName(browserLanguage())))) +
                            Language.entries.map { SelectOption(it.name, languageName(it)) },
                    ) { save(preferences.copy(language = Language.entries.find { language -> language.name == it })) }
                }
                Field(messages.timezone, hint = messages.timezoneHint, error = form.fieldError("timezone")) { field ->
                    Select(
                        field,
                        value = preferences.timezone ?: BROWSER_DEFAULT,
                        options = listOf(SelectOption(BROWSER_DEFAULT, messages.browserDefault(browserTimezone()))) +
                            timezones.map { SelectOption(it, it.replace('_', ' ')) },
                    ) { save(preferences.copy(timezone = it.takeIf { zone -> zone != BROWSER_DEFAULT })) }
                }
            }
        }
    }
}

/** A changed password ends every session of the user, this one included: [onPasswordChanged] goes back to login. */
@Composable
fun PasswordPage(onPasswordChanged: () -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val form = remember { FormState("current_password", "new_password") }
    var currentPassword by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }

    Page {
        PageHeader(messages.changePassword, messages.changePasswordIntro)
        Panel(messages.password) {
            SubmitForm({
                scope.launch {
                    form.submit({ Api.changePassword(ChangePasswordRequest(currentPassword, newPassword)) }) {
                        Toasts.show(messages.passwordChanged)
                        onPasswordChanged()
                    }
                }
            }) {
                FormColumn {
                    Field(messages.currentPassword, error = form.fieldError("current_password")) { field ->
                        TextInput(field, currentPassword, InputKind.PASSWORD, autocomplete = "current-password", required = true) {
                            currentPassword = it
                        }
                    }
                    Field(messages.newPassword, hint = messages.passwordHint, error = form.fieldError("new_password")) { field ->
                        TextInput(field, newPassword, InputKind.PASSWORD, autocomplete = "new-password", required = true) {
                            newPassword = it
                        }
                    }
                    FormErrorBanner(form)
                    FormActions {
                        Button(messages.changePassword, ButtonVariant.PRIMARY, submit = true, loading = form.submitting)
                    }
                }
            }
        }
    }
}
