package ikken.web.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.ApiErrorDetails
import ikken.shared.ConnectionDto
import ikken.shared.ConnectionReport
import ikken.shared.ConnectionSettings
import ikken.shared.ConnectionTypeDto
import ikken.shared.ConnectionUsageDto
import ikken.shared.ConnectionWarnings
import ikken.shared.DEFAULT_MAX_CONCURRENT_QUERIES
import ikken.shared.ErrorKind
import ikken.shared.MAX_CONCURRENT_QUERIES_LIMIT
import ikken.shared.MAX_MCP_ROW_LIMIT
import ikken.shared.MAX_QUERY_TIMEOUT_SECONDS
import ikken.shared.MAX_ROW_LIMIT
import ikken.shared.QueryKind
import ikken.shared.QueryLimit
import ikken.shared.SaveConnectionRequest
import ikken.shared.TestConnectionRequest
import ikken.shared.TlsSettings
import ikken.shared.TlsVerify
import ikken.shared.connectionSlug
import ikken.shared.hasWarnings
import ikken.shared.key
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.FormErrorBanner
import ikken.web.FormState
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.Router
import ikken.web.connectionTypeName
import ikken.web.dashboardPath
import ikken.web.rememberAddressedForm
import ikken.web.ui.Banner
import ikken.web.ui.Button
import ikken.web.ui.CellRow
import ikken.web.ui.ButtonVariant
import ikken.web.ui.Column
import ikken.web.ui.ConfirmDialog
import ikken.web.ui.CopyableCode
import ikken.web.ui.DataTable
import ikken.web.ui.EmptyState
import ikken.web.ui.Field
import ikken.web.ui.FieldRow
import ikken.web.ui.FormActions
import ikken.web.ui.FormColumn
import ikken.web.ui.Glyph
import ikken.web.ui.InputKind
import ikken.web.ui.LinkList
import ikken.web.ui.LinkRow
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
import ikken.web.ui.Switch
import ikken.web.ui.Text
import ikken.web.ui.WarningTip
import ikken.web.ui.TextArea
import ikken.web.ui.TextInput
import ikken.web.ui.TextStyle
import ikken.web.ui.Toasts
import ikken.web.ui.Tone
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span

private class ConnectionsData(val connections: List<ConnectionDto>, val types: List<ConnectionTypeDto>)

@Composable
fun ConnectionsPage() {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<ApiResult<ConnectionsData>?>(null) }
    var deleting by remember { mutableStateOf<ConnectionDto?>(null) }

    suspend fun load() {
        data = when (val connections = Api.connections()) {
            is ApiResult.Failure -> connections
            is ApiResult.Success -> when (val types = Api.connectionTypes()) {
                is ApiResult.Failure -> types
                is ApiResult.Success -> ApiResult.Success(ConnectionsData(connections.value, types.value))
            }
        }
    }
    LaunchedEffect(Unit) { load() }

    val loaded = (data as? ApiResult.Success)?.value
    val form = rememberAddressedForm(loaded?.connections) { it.id }

    if (form.isOpen && loaded != null) {
        val opened = form.item
        ConnectionForm(opened, loaded.types, onCancel = form::close) { saved ->
            // A save that found warnings stays on the form, which confirms the save and shows them.
            if (saved.hasWarnings) form.stayOn(saved)
            else {
                form.close()
                Toasts.show(if (opened == null) messages.connectionCreated else messages.changesSaved)
            }
            scope.launch { load() }
        }
    } else Page {
        PageHeader(messages.connections, messages.connectionsIntro) {
            if (loaded != null) Button(messages.newConnection, ButtonVariant.PRIMARY, Glyph.PLUS) { form.open(null) }
        }
        LoadedContent(data, onRetry = {
            data = null
            scope.launch { load() }
        }) { current ->
            if (current.connections.isEmpty()) {
                EmptyState(Glyph.DATABASE, messages.noConnectionsTitle, messages.noConnectionsText)
            } else {
                current.connections.forEach { ConnectionWarningBanners(it, it.name) }
                DataTable(
                    columns = listOf(
                        Column(messages.connectionName) { connection ->
                            // A mark, not a badge: the banners above the list say the whole of it, and a name with
                            // two badges after it was wrapping onto a second line (owner).
                            CellRow {
                                Text(connection.name)
                                if (connection.readOnlyUserSql != null) WarningTip(messages.canWrite, messages.writeCapableTitle)
                                if (connection.guardLimitsSql != null) WarningTip(messages.limitedGuards, messages.degradedGuardsTitle)
                            }
                        },
                        // What documents write, so it is worth reading and copying from here.
                        Column(messages.connectionSlug) { Text(it.slug, TextStyle.MONO) },
                        Column(messages.connectionType) { Text(connectionTypeName(it.type), TextStyle.SECONDARY) },
                        Column(messages.database) { Text(it.settings?.database.orEmpty(), TextStyle.MONO) },
                    ),
                    rows = current.connections,
                    rowKey = { it.id },
                ) { connection ->
                    RowMenu(messages.actions) {
                        MenuItem(messages.edit, Glyph.EDIT) { form.open(connection) }
                        MenuSeparator()
                        MenuItem(messages.delete, Glyph.TRASH, danger = true) { deleting = connection }
                    }
                }
            }
        }
    }

    deleting?.let { connection ->
        DeleteConnectionDialog(
            connection,
            onFinished = {
                load()
                deleting = null
            },
            onDismiss = { deleting = null },
        )
    }
}

/**
 * Deletes after a confirmation. A connection that dashboards or saved queries use is not deleted by the first
 * request: the dialog then lists the dashboards and how many saved queries each owner has, and "Delete anyway" repeats
 * the request with `confirm=true` (contract 06 §3).
 */
@Composable
private fun DeleteConnectionDialog(connection: ConnectionDto, onFinished: suspend () -> Unit, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var inUse by remember { mutableStateOf<ApiErrorDetails?>(null) }
    ConfirmDialog(
        title = messages.deleteConnectionTitle(connection.name),
        message = if (inUse == null) messages.deleteConnectionText else messages.connectionInUseText,
        confirmLabel = if (inUse == null) messages.delete else messages.deleteAnyway,
        danger = true,
        busy = busy,
        onConfirm = {
            busy = true
            scope.launch {
                val result = Api.deleteConnection(connection.id, confirm = inUse != null)
                val references = (result as? ApiResult.Failure)?.takeIf { it.kind == ErrorKind.CONFLICT }?.details
                if (references?.dashboards != null) {
                    inUse = references
                    busy = false
                } else {
                    when (result) {
                        is ApiResult.Success -> Toasts.show(messages.connectionDeleted)
                        is ApiResult.Failure -> Toasts.show(messages.error(result.kind), Tone.DANGER)
                    }
                    onFinished()
                }
            }
        },
        onDismiss = onDismiss,
    ) {
        inUse?.let { references ->
            val dashboards = references.dashboards.orEmpty()
            if (dashboards.isNotEmpty()) LinkList {
                dashboards.forEach { dashboard ->
                    LinkRow(
                        dashboard.title, dashboardPath(dashboard.id), Glyph.DASHBOARDS,
                        detail = messages.inTrash.takeIf { dashboard.deletedAt != null },
                        onNavigate = { Router.navigate(dashboardPath(dashboard.id)) },
                    )
                }
            }
            // Saved queries are private: their number per owner is all an admin learns.
            Stack {
                references.savedQueries.orEmpty().forEach { Text(messages.savedQueriesOf(it.count, it.ownerName), TextStyle.SECONDARY) }
                // They fail once it is gone, and would query a new connection that took its slug (contract 09 Q15).
                references.alertConditions?.takeIf { it.isNotEmpty() }?.let { conditions ->
                    Text(messages.alertConditionsOf(conditions.map { it.name }), TextStyle.SECONDARY)
                }
            }
        }
    }
}

/** One banner per warning, with the SQL that removes it. The titles name [connection] where several are listed. */
@Composable
private fun ConnectionWarningBanners(warnings: ConnectionWarnings, connection: String? = null) {
    val messages = LocalMessages.current
    warnings.readOnlyUserSql?.let { sql ->
        Banner(Tone.WARNING, messages.writeCapableText, connection?.let { messages.writeCapableTitle(it) } ?: messages.writeCapableTitle) { CopyableCode(sql) }
    }
    warnings.guardLimitsSql?.let { sql ->
        Banner(Tone.WARNING, messages.degradedGuardsText, connection?.let { messages.degradedGuardsTitle(it) } ?: messages.degradedGuardsTitle) { CopyableCode(sql) }
    }
}

/** One form for every datasource type: a type only decides the default ports. A null [connection] creates one. */
@Composable
private fun ConnectionForm(connection: ConnectionDto?, types: List<ConnectionTypeDto>, onCancel: () -> Unit, onSaved: (ConnectionDto) -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val form = remember {
        FormState(
            "name", "slug", "type", "password", "settings.host", "settings.port", "settings.database", "settings.username",
            "settings.tls.ca_certificate", "settings.max_concurrent_queries", "knowledge",
            *QueryKind.entries.flatMap { listOf("limits.${it.key}.timeout_seconds", "limits.${it.key}.row_limit") }.toTypedArray(),
        )
    }
    val saved = connection?.settings
    var name by remember { mutableStateOf(connection?.name.orEmpty()) }
    var type by remember { mutableStateOf(connection?.type ?: types.first().type) }
    // A new connection's slug follows the type and the name until it is typed in; a saved one's never follows them.
    var slug by remember { mutableStateOf(connection?.slug.orEmpty()) }
    var slugTyped by remember { mutableStateOf(connection != null) }
    var usage by remember { mutableStateOf<ConnectionUsageDto?>(null) }
    if (connection != null) LaunchedEffect(connection.id) {
        usage = (Api.connectionUsage(connection.id) as? ApiResult.Success)?.value
    }
    var host by remember { mutableStateOf(saved?.host.orEmpty()) }
    var tls by remember { mutableStateOf(saved?.tls ?: TlsSettings()) }
    fun defaultPort() = types.find { it.type == type }?.run { if (tls.enabled) defaultTlsPort else defaultPort }?.toString().orEmpty()
    var port by remember { mutableStateOf(saved?.port?.toString() ?: defaultPort()) }
    var database by remember { mutableStateOf(saved?.database.orEmpty()) }
    var username by remember { mutableStateOf(saved?.username.orEmpty()) }
    var concurrent by remember { mutableStateOf(saved?.maxConcurrentQueries?.takeIf { it != DEFAULT_MAX_CONCURRENT_QUERIES }?.toString().orEmpty()) }
    var password by remember { mutableStateOf("") }
    var knowledge by remember { mutableStateOf(connection?.knowledge.orEmpty()) }
    // As typed: a field left empty sends nothing, and the built-in value applies.
    var limits by remember {
        mutableStateOf(
            connection?.limits.orEmpty().mapValues { (_, limit) ->
                limit.timeoutSeconds?.toString().orEmpty() to limit.rowLimit?.toString().orEmpty()
            },
        )
    }
    var testing by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<ConnectionReport?>(null) }
    var savedNow by remember { mutableStateOf<ConnectionDto?>(null) }

    /** A port the admin did not choose follows the type and the TLS switch. */
    fun changeKeepingDefaultPort(change: () -> Unit) {
        val followsDefault = port == defaultPort()
        change()
        if (followsDefault) port = defaultPort()
    }

    /** Only what the visible controls say: choices hidden by a later change of mind are not sent. */
    fun visibleTls() = when {
        !tls.enabled -> TlsSettings()
        tls.verify != TlsVerify.CUSTOM_CA -> tls.copy(caCertificate = null)
        else -> tls
    }

    fun proposedSlug() = connectionSlug(type, name, taken = emptySet())

    /** A type that reaches no server of the admin's has no host, port, database, user or TLS to send (ADR 0033). */
    fun usesEndpoint() = types.find { it.type == type }?.usesEndpoint != false

    /** What the secret of a type with no endpoint is called: BigQuery's is a key file, Render's an API key. */
    fun keyLabel() = if (type == "bigquery") messages.serviceAccountKey else messages.apiKey
    fun keyHint() = if (type == "bigquery") messages.serviceAccountKeyHint else messages.apiKeyHint

    /** Empty is the default; what is not a whole number is sent as 0, so that the server names the field. */
    fun maxConcurrent() = concurrent.trim().takeIf { it.isNotEmpty() }?.let { it.toIntOrNull() ?: 0 } ?: DEFAULT_MAX_CONCURRENT_QUERIES

    fun settings() =
        if (usesEndpoint()) ConnectionSettings(host.trim(), port.trim().toIntOrNull() ?: 0, database.trim(), username.trim(), visibleTls(), maxConcurrent())
        else ConnectionSettings("", 0, "", "", maxConcurrentQueries = maxConcurrent())
    fun typedPassword() = password.takeIf { it.isNotEmpty() }

    /** What is not a whole number is sent as 0, so that the server names the field, as the port does. */
    fun typedLimits() = limits.mapValues { (_, typed) ->
        fun number(text: String) = text.trim().takeIf { it.isNotEmpty() }?.let { it.toIntOrNull() ?: 0 }
        QueryLimit(number(typed.first), number(typed.second))
    }.filterValues { !it.isEmpty }

    fun submit(test: Boolean) {
        testing = test
        report = null
        savedNow = null
        scope.launch {
            if (test) {
                form.submit({ Api.testConnection(TestConnectionRequest(type, settings(), typedPassword(), connection?.id)) }) { report = it }
            } else {
                val request = SaveConnectionRequest(
                    name, type, settings(), typedPassword(), knowledge.takeIf { it.isNotBlank() }, slug.trim(), typedLimits(),
                )
                form.submit({ Api.saveConnection(connection?.id, request) }) {
                    password = ""
                    savedNow = it
                    onSaved(it)
                }
            }
        }
    }

    Page {
        PageHeader(connection?.let { messages.editTitle(it.name) } ?: messages.newConnection)
        SubmitForm({ submit(test = false) }) {
            Stack {
                Panel(messages.general) {
                    FormColumn {
                        Field(messages.connectionName, hint = messages.connectionNameHint, error = form.fieldError("name")) { field ->
                            TextInput(field, name, autocomplete = "off", required = true) {
                                name = it
                                if (!slugTyped) slug = proposedSlug()
                            }
                        }
                        Field(messages.connectionType, error = form.fieldError("type")) { field ->
                            Select(field, type, types.map { SelectOption(it.type, connectionTypeName(it.type)) }, disabled = connection != null) {
                                changeKeepingDefaultPort { type = it }
                                if (!slugTyped) slug = proposedSlug()
                            }
                        }
                        Field(
                            messages.connectionSlug,
                            hint = if (connection == null) messages.connectionSlugHint else messages.connectionSlugKeptHint,
                            error = form.fieldError("slug"),
                        ) { field ->
                            TextInput(field, slug, autocomplete = "off", required = connection != null, mono = true) {
                                slug = it
                                slugTyped = true
                            }
                        }
                        // Changing a saved slug is as breaking as renaming a file: say what stops finding it.
                        if (connection != null && slug.trim() != connection.slug) {
                            Banner(
                                Tone.WARNING,
                                messages.connectionSlugChanged(
                                    connection.slug,
                                    usage?.dashboards?.size ?: 0,
                                    usage?.savedQueries?.sumOf { it.count } ?: 0,
                                    usage?.sources?.size ?: 0,
                                    usage?.alertConditions?.size ?: 0,
                                ),
                            )
                        }
                    }
                }
                Panel(if (usesEndpoint()) messages.server else keyLabel()) {
                    FormColumn {
                        if (usesEndpoint()) FieldRow {
                            Field(messages.host, error = form.fieldError("settings.host")) { field ->
                                TextInput(field, host, autocomplete = "off", required = true) { host = it }
                            }
                            Field(messages.port, error = form.fieldError("settings.port")) { field ->
                                TextInput(field, port, autocomplete = "off", required = true) { port = it }
                            }
                        }
                        if (usesEndpoint()) {
                            Field(messages.database, error = form.fieldError("settings.database")) { field ->
                                TextInput(field, database, autocomplete = "off", required = true) { database = it }
                            }
                            Field(messages.databaseUser, hint = messages.databaseUserHint, error = form.fieldError("settings.username")) { field ->
                                TextInput(field, username, autocomplete = "off", required = true) { username = it }
                            }
                        }
                        Field(
                            if (usesEndpoint()) messages.password else keyLabel(),
                            hint = if (connection != null) messages.keepPasswordHint else keyHint().takeIf { !usesEndpoint() },
                            error = form.fieldError("password"),
                        ) { field ->
                            // A key file is many lines of JSON: shown while it is pasted, never after it is saved.
                            if (type == "bigquery") TextArea(field, password, rows = 8, mono = true) { password = it }
                            else TextInput(field, password, InputKind.PASSWORD, autocomplete = "new-password", required = connection == null) { password = it }
                        }
                    }
                }
                if (usesEndpoint()) {
                    Panel(messages.encryption, messages.encryptionIntro) {
                        FormColumn {
                            Switch(messages.useTls, tls.enabled) { enabled -> changeKeepingDefaultPort { tls = tls.copy(enabled = enabled) } }
                            if (tls.enabled) {
                                Field(messages.serverCertificate) { field ->
                                    Select(field, tls.verify.name, TlsVerify.entries.map { SelectOption(it.name, messages.tlsVerify(it)) }) {
                                        tls = tls.copy(verify = TlsVerify.valueOf(it))
                                    }
                                }
                                when (tls.verify) {
                                    TlsVerify.SYSTEM -> {}
                                    TlsVerify.CUSTOM_CA -> Field(
                                        messages.caCertificate,
                                        hint = messages.caCertificateHint,
                                        error = form.fieldError("settings.tls.ca_certificate"),
                                    ) { field ->
                                        TextArea(field, tls.caCertificate.orEmpty(), rows = 6, mono = true) { tls = tls.copy(caCertificate = it) }
                                    }
                                    TlsVerify.NONE -> Banner(Tone.WARNING, messages.tlsInsecure)
                                }
                            }
                        }
                    }
                }
                Panel(messages.connectionKnowledgePanel, messages.connectionKnowledgeIntro) {
                    Field(messages.connectionKnowledge, error = form.fieldError("knowledge")) { field ->
                        TextArea(field, knowledge, rows = 8, mono = true) { knowledge = it }
                    }
                }
                QueryLimitsPanel(limits, form) { kind, typed -> limits = limits + (kind to typed) }
                Panel(messages.concurrentQueries, messages.concurrentQueriesIntro(DEFAULT_MAX_CONCURRENT_QUERIES, MAX_CONCURRENT_QUERIES_LIMIT)) {
                    Field(messages.concurrentQueries, error = form.fieldError("settings.max_concurrent_queries")) { field ->
                        TextInput(field, concurrent, autocomplete = "off", placeholder = "$DEFAULT_MAX_CONCURRENT_QUERIES") { concurrent = it }
                    }
                }
                report?.let {
                    Banner(Tone.SUCCESS, messages.serverVersion(it.serverVersion), messages.connectionSuccessful)
                    ConnectionWarningBanners(it)
                }
                savedNow?.let {
                    Banner(Tone.SUCCESS, messages.connectionSavedWithWarnings, messages.connectionSaved)
                    ConnectionWarningBanners(it)
                }
                FormErrorBanner(form, conflict = messages.connectionNameTaken)
                FormActions {
                    Button(
                        if (connection == null) messages.createConnection else messages.save,
                        ButtonVariant.PRIMARY, submit = true, loading = form.submitting && !testing, disabled = form.submitting,
                    )
                    Button(messages.testConnection, loading = form.submitting && testing, disabled = form.submitting) { submit(test = true) }
                    Button(if (savedNow == null) messages.cancel else messages.close, ButtonVariant.GHOST, onClick = onCancel)
                }
            }
        }
    }
}

/**
 * A row per [QueryKind]: its timeout and its row limit as typed, the built-in value as the placeholder (contract 03
 * §5). A grid rather than labelled fields: eight fields that differ by two words each read better as a table.
 */
@Composable
private fun QueryLimitsPanel(limits: Map<QueryKind, Pair<String, String>>, form: FormState, onChange: (QueryKind, Pair<String, String>) -> Unit) {
    val messages = LocalMessages.current
    val grouped = LocalFormats.current.numberFormatter(null)
    Panel(messages.queryLimits, messages.queryLimitsIntro(MAX_QUERY_TIMEOUT_SECONDS, grouped(MAX_ROW_LIMIT.toDouble()), grouped(MAX_MCP_ROW_LIMIT.toDouble()))) {
        Div({ classes("grid", "grid-cols-[minmax(0,1fr)_96px_112px]", "items-start", "gap-x-3", "gap-y-2") }) {
            listOf(messages.queryKindColumn, messages.timeoutSeconds, messages.rowLimit).forEach { heading ->
                Span({ classes("text-sm", "font-medium") }) { Text(heading, TextStyle.SECONDARY) }
            }
            QueryKind.entries.forEach { kind ->
                val (timeout, rows) = limits[kind] ?: ("" to "")
                val name = messages.queryKind(kind)
                // The control's height, so that the name sits level with the inputs.
                Span({ classes("flex", "h-[30px]", "pointer-coarse:h-10", "items-center", "text-sm") }) { Text(name) }
                Field("$name: ${messages.timeoutSeconds}", error = form.fieldError("limits.${kind.key}.timeout_seconds"), labelHidden = true) { field ->
                    TextInput(field, timeout, autocomplete = "off", placeholder = "${kind.defaultTimeoutSeconds}") { onChange(kind, it to rows) }
                }
                Field("$name: ${messages.rowLimit}", error = form.fieldError("limits.${kind.key}.row_limit"), labelHidden = true) { field ->
                    TextInput(field, rows, autocomplete = "off", placeholder = "${kind.defaultRowLimit}") { onChange(kind, timeout to it) }
                }
            }
        }
    }
}
