package ikken.web.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.CreateInvitationRequest
import ikken.shared.CreateUserRequest
import ikken.shared.CreatedInvitationResponse
import ikken.shared.ErrorKind
import ikken.shared.InvitationDto
import ikken.shared.Language
import ikken.shared.MeResponse
import ikken.shared.ResetPasswordRequest
import ikken.shared.Role
import ikken.shared.TokenDto
import ikken.shared.UpdateUserRequest
import ikken.shared.UserDto
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.FormErrorBanner
import ikken.web.FormState
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.browserLanguage
import ikken.web.languageName
import ikken.web.ui.Badge
import ikken.web.ui.Banner
import ikken.web.ui.Button
import ikken.web.ui.CellRow
import ikken.web.ui.ButtonVariant
import ikken.web.ui.Column
import ikken.web.ui.ConfirmDialog
import ikken.web.ui.CopyableCode
import ikken.web.ui.DataTable
import ikken.web.ui.Dialog
import ikken.web.ui.Field
import ikken.web.ui.FieldControl
import ikken.web.ui.FormDialog
import ikken.web.ui.Glyph
import ikken.web.ui.InputKind
import ikken.web.ui.MenuItem
import ikken.web.ui.MenuSeparator
import ikken.web.ui.Page
import ikken.web.ui.PageHeader
import ikken.web.ui.RowMenu
import ikken.web.ui.SectionTitle
import ikken.web.ui.Select
import ikken.web.ui.SelectOption
import ikken.web.ui.Stack
import ikken.web.ui.Switch
import ikken.web.ui.Text
import ikken.web.ui.TextInput
import ikken.web.ui.TextStyle
import ikken.web.ui.Toasts
import ikken.web.ui.Tone
import kotlinx.coroutines.launch

private sealed interface UserDialog {
    data object Create : UserDialog
    data class Edit(val user: UserDto) : UserDialog
    data class ResetPassword(val user: UserDto) : UserDialog
    data class Tokens(val user: UserDto) : UserDialog
    data class LogOutEverywhere(val user: UserDto) : UserDialog
    data object Invite : UserDialog

    /** What creating or renewing an invitation answered: the only time its link is known. */
    data class Invited(val created: CreatedInvitationResponse) : UserDialog
    data class RenewInvitation(val invitation: InvitationDto) : UserDialog
    data class DeleteInvitation(val invitation: InvitationDto) : UserDialog
}

/** [me] is the administrator: their row is marked, and an invitation is proposed in their language. */
@Composable
fun UsersPage(me: MeResponse) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    val scope = rememberCoroutineScope()
    val currentUserId = me.user.id
    var users by remember { mutableStateOf<ApiResult<List<UserDto>>?>(null) }
    // The list of users is the page; invitations that cannot be loaded leave their section out.
    var invitations by remember { mutableStateOf(emptyList<InvitationDto>()) }
    var dialog by remember { mutableStateOf<UserDialog?>(null) }
    // With an identity provider someone can be registered without a password (ADR 0035).
    var passwordOptional by remember { mutableStateOf(false) }
    val close = { dialog = null }

    suspend fun load() {
        (Api.invitations() as? ApiResult.Success)?.let { invitations = it.value }
        users = Api.users()
    }
    LaunchedEffect(Unit) {
        passwordOptional = (Api.productInfo() as? ApiResult.Success)?.value?.ssoDisplayName != null
        load()
    }

    fun saved(toast: String) {
        dialog = null
        Toasts.show(toast)
        scope.launch { load() }
    }

    Page {
        PageHeader(messages.users, messages.usersIntro) {
            Button(messages.inviteUser, icon = Glyph.MAIL) { dialog = UserDialog.Invite }
            Button(messages.newUser, ButtonVariant.PRIMARY, Glyph.PLUS) { dialog = UserDialog.Create }
        }
        LoadedContent(users, onRetry = {
            users = null
            scope.launch { load() }
        }) { current ->
            if (invitations.isNotEmpty()) {
                InvitationsSection(
                    invitations,
                    onRenew = { dialog = UserDialog.RenewInvitation(it) },
                    onDelete = { dialog = UserDialog.DeleteInvitation(it) },
                )
            }
            // Titled only next to the invitations: alone, the table is what the page header names.
            Stack {
                if (invitations.isNotEmpty()) SectionTitle(messages.users)
                DataTable(
                    columns = listOf(
                        Column(messages.displayName) { user ->
                            CellRow {
                                Text(user.displayName)
                                if (user.id == currentUserId) Badge(messages.you)
                                if (user.ssoLinked) Badge(messages.ssoLinked)
                            }
                        },
                        Column(messages.email) { Text(it.email, TextStyle.SECONDARY) },
                        Column(messages.role) { Text(messages.role(it.role), TextStyle.SECONDARY) },
                        Column(messages.status) {
                            if (it.disabled) Badge(messages.disabled) else Badge(messages.active, Tone.SUCCESS)
                        },
                        Column(messages.created) { Text(formats.date(it.createdAt), TextStyle.SECONDARY) },
                    ),
                    rows = current,
                    rowKey = { it.id },
                ) { user ->
                    RowMenu(messages.actions) {
                        MenuItem(messages.edit, Glyph.EDIT) { dialog = UserDialog.Edit(user) }
                        MenuItem(messages.resetPassword, Glyph.LOCK) { dialog = UserDialog.ResetPassword(user) }
                        MenuItem(messages.apiTokens, Glyph.KEY) { dialog = UserDialog.Tokens(user) }
                        MenuSeparator()
                        MenuItem(messages.logOutEverywhere, Glyph.LOG_OUT, danger = true) { dialog = UserDialog.LogOutEverywhere(user) }
                    }
                }
            }
        }
    }

    when (val open = dialog) {
        null -> {}
        UserDialog.Create -> CreateUserDialog(passwordOptional, onCreated = { saved(messages.userCreated) }, onDismiss = close)
        is UserDialog.Edit -> EditUserDialog(open.user, onSaved = { saved(messages.changesSaved) }, onDismiss = close)
        is UserDialog.ResetPassword -> ResetPasswordDialog(open.user, onReset = { saved(messages.passwordReset) }, onDismiss = close)
        is UserDialog.Tokens -> UserTokensDialog(open.user, close)
        is UserDialog.LogOutEverywhere -> ConfirmAction(
            title = messages.logOutEverywhereTitle(open.user.displayName),
            message = messages.logOutEverywhereText,
            confirmLabel = messages.logOutEverywhere,
            done = messages.loggedOutEverywhere,
            action = { Api.logoutEverywhere(open.user.id) },
            onFinished = { close() },
            onDismiss = close,
        )
        UserDialog.Invite -> InviteUserDialog(
            me.preferences.language ?: browserLanguage(),
            onInvited = {
                dialog = UserDialog.Invited(it)
                scope.launch { load() }
            },
            onDismiss = close,
        )
        is UserDialog.Invited -> InvitedDialog(open.created, close)
        is UserDialog.RenewInvitation -> RenewInvitationDialog(
            open.invitation,
            onFinished = { renewed ->
                dialog = renewed?.let { UserDialog.Invited(it) }
                scope.launch { load() }
            },
            onDismiss = close,
        )
        is UserDialog.DeleteInvitation -> ConfirmAction(
            title = messages.deleteInvitationTitle(open.invitation.email),
            message = messages.deleteInvitationText,
            confirmLabel = messages.delete,
            done = messages.invitationDeleted,
            action = { Api.deleteInvitation(open.invitation.id) },
            onFinished = {
                load()
                close()
            },
            onDismiss = close,
        )
    }
}

/** Invitations nobody accepted yet, the expired ones included: an admin sends a new invite or deletes them (ADR 0023). */
@Composable
private fun InvitationsSection(invitations: List<InvitationDto>, onRenew: (InvitationDto) -> Unit, onDelete: (InvitationDto) -> Unit) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    Stack {
        SectionTitle(messages.invitations)
        DataTable(
            columns = listOf(
                Column(messages.email) { Text(it.email) },
                Column(messages.displayName) { Text(it.displayName, TextStyle.SECONDARY) },
                Column(messages.role) { Text(messages.role(it.role), TextStyle.SECONDARY) },
                Column(messages.invitedBy) { Text(it.invitedByName, TextStyle.SECONDARY) },
                Column(messages.expires) {
                    if (it.expired) Badge(messages.expired, Tone.DANGER) else Text(formats.dateTime(it.expiresAt), TextStyle.SECONDARY)
                },
                Column(messages.invitationEmail) { Text(if (it.emailSent) messages.invitationEmailSent else messages.invitationEmailNotSent, TextStyle.SECONDARY) },
            ),
            rows = invitations,
            rowKey = { it.id },
        ) { invitation ->
            RowMenu(messages.actions) {
                MenuItem(messages.newInvite, Glyph.MAIL) { onRenew(invitation) }
                MenuSeparator()
                MenuItem(messages.delete, Glyph.TRASH, danger = true) { onDelete(invitation) }
            }
        }
    }
}

@Composable
private fun InviteUserDialog(adminLanguage: Language, onInvited: (CreatedInvitationResponse) -> Unit, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val form = remember { FormState("email", "display_name") }
    var email by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var role by remember { mutableStateOf(Role.VIEWER) }
    var language by remember { mutableStateOf(adminLanguage) }
    // The only conflict of an invitation is an email that already belongs to a user: said where the email is typed.
    val emailTaken = form.errorKind == ErrorKind.CONFLICT

    FormDialog(
        title = messages.inviteUser,
        submitLabel = messages.sendInvitation,
        submitting = form.submitting,
        onSubmit = { scope.launch { form.submit({ Api.invite(CreateInvitationRequest(email, displayName, role, language)) }, onInvited) } },
        onDismiss = onDismiss,
    ) {
        Text(messages.inviteUserText, TextStyle.SECONDARY)
        Field(messages.email, error = form.fieldError("email") ?: messages.emailTaken.takeIf { emailTaken }) { field ->
            TextInput(field, email, InputKind.EMAIL, autocomplete = "off", required = true) { email = it }
        }
        Field(messages.displayName, error = form.fieldError("display_name")) { field ->
            TextInput(field, displayName, autocomplete = "off", required = true) { displayName = it }
        }
        Field(messages.role, hint = messages.roleHint) { field -> RoleSelect(field, role) { role = it } }
        Field(messages.language, hint = messages.invitationLanguageHint) { field ->
            Select(field, language.name, Language.entries.map { SelectOption(it.name, languageName(it)) }) { language = Language.valueOf(it) }
        }
        if (!emailTaken) FormErrorBanner(form)
    }
}

/** Whether the email went out, and always the link: shown this once (ADR 0023). */
@Composable
private fun InvitedDialog(created: CreatedInvitationResponse, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    val emailError = created.emailError
    Dialog(messages.invitationCreatedTitle, messages.done, onDismiss, wide = true) {
        Stack {
            when {
                created.emailSent -> Banner(Tone.SUCCESS, messages.invitationSentTo(created.invitation.email))
                emailError != null -> Banner(Tone.DANGER, emailError, messages.invitationEmailFailed)
                else -> Banner(Tone.NEUTRAL, messages.invitationEmailNotConfigured)
            }
            CopyableCode(created.link, messages.invitationLink)
            Text(messages.invitationLinkNote, TextStyle.SECONDARY)
        }
    }
}

/** Confirms, then asks for a new link: [onFinished] gets what was answered, or null after a failure (shown as a toast). */
@Composable
private fun RenewInvitationDialog(invitation: InvitationDto, onFinished: (CreatedInvitationResponse?) -> Unit, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    ConfirmDialog(
        title = messages.newInviteTitle(invitation.email),
        message = messages.newInviteText,
        confirmLabel = messages.newInvite,
        busy = busy,
        onConfirm = {
            busy = true
            scope.launch {
                when (val result = Api.renewInvitation(invitation.id)) {
                    is ApiResult.Success -> onFinished(result.value)
                    is ApiResult.Failure -> {
                        Toasts.show(messages.error(result.kind), Tone.DANGER)
                        onFinished(null)
                    }
                }
            }
        },
        onDismiss = onDismiss,
    )
}

@Composable
private fun RoleSelect(field: FieldControl, role: Role, onChange: (Role) -> Unit) {
    val messages = LocalMessages.current
    Select(field, role.name, Role.entries.reversed().map { SelectOption(it.name, messages.role(it)) }) { onChange(Role.valueOf(it)) }
}

@Composable
private fun CreateUserDialog(passwordOptional: Boolean, onCreated: (UserDto) -> Unit, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val form = remember { FormState("email", "display_name", "password") }
    var email by remember { mutableStateOf("") }
    var displayName by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var role by remember { mutableStateOf(Role.VIEWER) }

    FormDialog(
        title = messages.newUser,
        submitLabel = messages.createUser,
        submitting = form.submitting,
        onSubmit = {
            val sentPassword = password.takeUnless { passwordOptional && it.isEmpty() }
            scope.launch { form.submit({ Api.createUser(CreateUserRequest(email, displayName, sentPassword, role)) }, onCreated) }
        },
        onDismiss = onDismiss,
    ) {
        Field(messages.email, error = form.fieldError("email")) { field ->
            TextInput(field, email, InputKind.EMAIL, autocomplete = "off", required = true) { email = it }
        }
        Field(messages.displayName, error = form.fieldError("display_name")) { field ->
            TextInput(field, displayName, autocomplete = "off", required = true) { displayName = it }
        }
        val passwordHint = if (passwordOptional) messages.passwordOptionalHint else messages.passwordHint
        Field(messages.password, hint = passwordHint, error = form.fieldError("password")) { field ->
            TextInput(field, password, InputKind.PASSWORD, autocomplete = "new-password", required = !passwordOptional) { password = it }
        }
        Field(messages.role, hint = messages.roleHint) { field -> RoleSelect(field, role) { role = it } }
        FormErrorBanner(form, conflict = messages.emailTaken)
    }
}

@Composable
private fun EditUserDialog(user: UserDto, onSaved: (UserDto) -> Unit, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val form = remember { FormState("display_name") }
    var displayName by remember { mutableStateOf(user.displayName) }
    var role by remember { mutableStateOf(user.role) }
    var disabled by remember { mutableStateOf(user.disabled) }

    FormDialog(
        title = messages.editTitle(user.displayName),
        submitLabel = messages.save,
        submitting = form.submitting,
        onSubmit = { scope.launch { form.submit({ Api.updateUser(user.id, UpdateUserRequest(displayName, role, disabled)) }, onSaved) } },
        onDismiss = onDismiss,
    ) {
        Text(user.email, TextStyle.SECONDARY)
        Field(messages.displayName, error = form.fieldError("display_name")) { field ->
            TextInput(field, displayName, autocomplete = "off", required = true) { displayName = it }
        }
        Field(messages.role, hint = messages.roleHint) { field -> RoleSelect(field, role) { role = it } }
        Switch(messages.accountEnabled, checked = !disabled, hint = messages.accountEnabledHint) { disabled = !it }
        FormErrorBanner(form, conflict = messages.lastAdmin)
    }
}

@Composable
private fun ResetPasswordDialog(user: UserDto, onReset: (Unit) -> Unit, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val form = remember { FormState("password") }
    var password by remember { mutableStateOf("") }

    FormDialog(
        title = messages.resetPasswordTitle(user.displayName),
        submitLabel = messages.resetPassword,
        submitting = form.submitting,
        onSubmit = { scope.launch { form.submit({ Api.resetPassword(user.id, ResetPasswordRequest(password)) }, onReset) } },
        onDismiss = onDismiss,
    ) {
        Text(messages.resetPasswordText, TextStyle.SECONDARY)
        Field(messages.newPassword, hint = messages.passwordHint, error = form.fieldError("password")) { field ->
            TextInput(field, password, InputKind.PASSWORD, autocomplete = "new-password", required = true) { password = it }
        }
        FormErrorBanner(form)
    }
}

@Composable
private fun UserTokensDialog(user: UserDto, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    var tokens by remember { mutableStateOf<ApiResult<List<TokenDto>>?>(null) }
    var revoking by remember { mutableStateOf<TokenDto?>(null) }

    suspend fun load() {
        tokens = Api.userTokens(user.id)
    }
    LaunchedEffect(Unit) { load() }

    Dialog(messages.userTokensTitle(user.displayName), messages.close, onDismiss, wide = true) {
        LoadedContent(tokens, onRetry = {
            tokens = null
            scope.launch { load() }
        }) { current ->
            if (current.isEmpty()) Text(messages.noUserTokens, TextStyle.SECONDARY) else TokenTable(current, full = false) { revoking = it }
        }
        ConnectedApps(user.id)
    }
    revoking?.let { token ->
        RevokeTokenDialog(
            token,
            revoke = { Api.revokeUserToken(user.id, token.id) },
            onFinished = {
                load()
                revoking = null
            },
            onDismiss = { revoking = null },
        )
    }
}
