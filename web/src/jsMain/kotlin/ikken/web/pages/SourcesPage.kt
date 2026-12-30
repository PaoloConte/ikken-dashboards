package ikken.web.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.ColumnInfo
import ikken.shared.ConnectionDto
import ikken.shared.SaveSourceRequest
import ikken.shared.SchemaInfo
import ikken.shared.SourceDataType
import ikken.shared.SourceDto
import ikken.shared.TableInfo
import ikken.shared.sourceSlug
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.FormErrorBanner
import ikken.web.FormState
import ikken.web.LocalMessages
import ikken.web.rememberAddressedForm
import ikken.web.sources.ColumnPicker
import ikken.web.sources.SourceColumns
import ikken.web.ui.Badge
import ikken.web.ui.Banner
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.Column
import ikken.web.ui.ConfirmDialog
import ikken.web.ui.DataTable
import ikken.web.ui.EmptyState
import ikken.web.ui.Field
import ikken.web.ui.FieldRow
import ikken.web.ui.FormActions
import ikken.web.ui.FormColumn
import ikken.web.ui.Glyph
import ikken.web.ui.MenuItem
import ikken.web.ui.MenuSeparator
import ikken.web.ui.Page
import ikken.web.ui.PageHeader
import ikken.web.ui.Panel
import ikken.web.ui.CellRow
import ikken.web.ui.RowMenu
import ikken.web.ui.Select
import ikken.web.ui.SelectOption
import ikken.web.ui.Stack
import ikken.web.ui.SubmitForm
import ikken.web.ui.Row
import ikken.web.ui.Switch
import ikken.web.ui.Text
import ikken.web.ui.TextInput
import ikken.web.ui.TextStyle
import ikken.web.ui.Toasts
import ikken.web.ui.Tone
import kotlinx.coroutines.launch

private class SourcesData(val sources: List<SourceDto>, val connections: List<ConnectionDto>)

@Composable
fun SourcesPage() {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    var data by remember { mutableStateOf<ApiResult<SourcesData>?>(null) }
    var deleting by remember { mutableStateOf<SourceDto?>(null) }

    suspend fun load() {
        data = when (val sources = Api.sources()) {
            is ApiResult.Failure -> sources
            is ApiResult.Success -> when (val connections = Api.connections()) {
                is ApiResult.Failure -> connections
                is ApiResult.Success -> ApiResult.Success(SourcesData(sources.value, connections.value))
            }
        }
    }
    LaunchedEffect(Unit) { load() }

    val loaded = (data as? ApiResult.Success)?.value
    val form = rememberAddressedForm(loaded?.sources) { it.id }

    if (form.isOpen && loaded != null) {
        SourceForm(form.item, loaded.connections, onCancel = form::close) {
            form.close()
            Toasts.show(messages.sourceSaved)
            scope.launch { load() }
        }
    } else Page {
        PageHeader(messages.sources, messages.sourcesIntro) {
            if (loaded != null) Button(messages.newSource, ButtonVariant.PRIMARY, Glyph.PLUS) { form.open(null) }
        }
        LoadedContent(data, onRetry = {
            data = null
            scope.launch { load() }
        }) { current ->
            if (current.sources.isEmpty()) {
                EmptyState(Glyph.LOGS, messages.noSourcesTitle, messages.noSourcesText)
            } else {
                DataTable(
                    columns = listOf(
                        Column(messages.sourceName) { source ->
                            CellRow {
                                Text(source.name)
                                // Which one the logs page opens on, without opening each source to find out.
                                if (source.isDefault) Badge(messages.defaultSource)
                            }
                        },
                        // What a shared address names the source by, so it is worth reading from here.
                        Column(messages.sourceSlug) { Text(it.slug, TextStyle.MONO) },
                        Column(messages.connection) { source ->
                            Text(current.connections.find { it.id == source.connection || it.slug == source.connection }?.name.orEmpty())
                        },
                        Column(messages.table) { Text("${it.schema}.${it.table}", TextStyle.MONO) },
                        Column(messages.timestampColumn) { Text(it.timestampColumn, TextStyle.MONO) },
                    ),
                    rows = current.sources,
                    rowKey = { it.id },
                ) { source ->
                    RowMenu(messages.actions) {
                        MenuItem(messages.edit, Glyph.EDIT) { form.open(source) }
                        MenuSeparator()
                        MenuItem(messages.delete, Glyph.TRASH, danger = true) { deleting = source }
                    }
                }
            }
        }
    }

    deleting?.let { source ->
        val scoped = scope
        ConfirmDialog(
            title = messages.deleteSourceTitle(source.name),
            message = messages.deleteSourceText,
            confirmLabel = messages.delete,
            danger = true,
            onConfirm = {
                scoped.launch {
                    when (val result = Api.deleteSource(source.id)) {
                        is ApiResult.Success -> Toasts.show(messages.sourceDeleted)
                        is ApiResult.Failure -> Toasts.show(messages.error(result.kind), Tone.DANGER)
                    }
                    deleting = null
                    load()
                }
            },
            onDismiss = { deleting = null },
        )
    }
}

/**
 * The form of one source. Connection → schema → table → columns are loaded in turn from introspection, each when
 * the one before it is chosen; a load whose key changed is cancelled, which aborts its request.
 */
@Composable
private fun SourceForm(source: SourceDto?, connections: List<ConnectionDto>, onCancel: () -> Unit, onSaved: () -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val form = remember {
        FormState(
            "name", "slug", "connection", "schema", "table", "timestamp_column", "default_select", "body_column",
            "severity_column", "service_column", "facet_columns",
        )
    }
    var name by remember { mutableStateOf(source?.name.orEmpty()) }
    // A new source's slug follows the name until it is typed in; a saved one's never follows it (ADR 0024).
    var slug by remember { mutableStateOf(source?.slug.orEmpty()) }
    var slugTyped by remember { mutableStateOf(source != null) }
    var connection by remember { mutableStateOf(source?.connection ?: connections.firstOrNull()?.id.orEmpty()) }
    var schema by remember { mutableStateOf(source?.schema.orEmpty()) }
    var table by remember { mutableStateOf(source?.table.orEmpty()) }
    var timestampColumn by remember { mutableStateOf(source?.timestampColumn.orEmpty()) }
    var defaultSelect by remember { mutableStateOf(source?.defaultSelect.orEmpty()) }
    var bodyColumn by remember { mutableStateOf(source?.bodyColumn ?: SourceColumns.NONE) }
    var severityColumn by remember { mutableStateOf(source?.severityColumn ?: SourceColumns.NONE) }
    var serviceColumn by remember { mutableStateOf(source?.serviceColumn ?: SourceColumns.NONE) }
    // Null = chosen automatically (contract 08 §3c); a list, even an empty one, is the admin's own.
    var facetColumns by remember { mutableStateOf(source?.facetColumns) }
    var isDefault by remember { mutableStateOf(source?.isDefault == true) }

    var schemas by remember { mutableStateOf<List<SchemaInfo>?>(null) }
    var tables by remember { mutableStateOf<List<TableInfo>?>(null) }
    var columns by remember { mutableStateOf<List<ColumnInfo>?>(null) }

    LaunchedEffect(connection) {
        schemas = null
        schemas = (Api.schemas(connection).takeIf { connection.isNotEmpty() } as? ApiResult.Success)?.value.orEmpty()
    }
    LaunchedEffect(connection, schema) {
        tables = null
        tables = (Api.tables(connection, schema).takeIf { schema.isNotEmpty() } as? ApiResult.Success)?.value.orEmpty()
    }
    LaunchedEffect(connection, schema, table) {
        columns = null
        columns = (Api.tableDetails(connection, schema, table).takeIf { table.isNotEmpty() } as? ApiResult.Success)?.value?.columns.orEmpty()
    }

    val available = columns.orEmpty()

    /**
     * Re-pointing a source keeps every column choice the new table still has, so an admin moving to `logs_v2` does
     * not retype what did not change.
     */
    fun retarget(newSchema: String = schema, newTable: String = table) {
        val changed = newSchema != schema || newTable != table
        schema = newSchema
        table = newTable
        if (!changed) return
        // The new table's columns are not known yet; what it does not have is dropped when they arrive.
        if (newTable.isEmpty()) {
            timestampColumn = ""
            defaultSelect = emptyList()
        }
    }

    // Once the columns are known, a choice the table does not have is dropped rather than saved and refused.
    LaunchedEffect(available) {
        if (available.isEmpty()) return@LaunchedEffect
        val names = available.map { it.name }.toSet()
        if (timestampColumn !in names) timestampColumn = SourceColumns.timestamps(available, messages).firstOrNull()?.value.orEmpty()
        defaultSelect = defaultSelect.filter { it in names || it !in names && !it.matches(PLAIN_NAME) }
        if (bodyColumn !in names) bodyColumn = SourceColumns.NONE
        if (severityColumn !in names) severityColumn = SourceColumns.NONE
        if (serviceColumn !in names) serviceColumn = SourceColumns.NONE
        facetColumns = facetColumns?.filter { it in names }
    }

    fun submit() {
        scope.launch {
            val request = SaveSourceRequest(
                name = name,
                connection = connection,
                dataType = SourceDataType.LOG,
                schema = schema,
                table = table,
                timestampColumn = timestampColumn,
                defaultSelect = defaultSelect.ifEmpty { listOfNotNull(timestampColumn.takeIf { it.isNotEmpty() }) },
                bodyColumn = bodyColumn.takeIf { it != SourceColumns.NONE },
                severityColumn = severityColumn.takeIf { it != SourceColumns.NONE },
                serviceColumn = serviceColumn.takeIf { it != SourceColumns.NONE },
                facetColumns = facetColumns,
                isDefault = isDefault,
                slug = slug.trim(),
            )
            form.submit({ Api.saveSource(source?.id, request) }) { onSaved() }
        }
    }

    Page {
        PageHeader(source?.let { messages.editTitle(it.name) } ?: messages.newSource)
        SubmitForm(::submit) {
            Stack {
                Panel(messages.general) {
                    FormColumn {
                        Field(messages.sourceName, error = form.fieldError("name")) { field ->
                            TextInput(field, name, autocomplete = "off", required = true) {
                                name = it
                                if (!slugTyped) slug = sourceSlug(it)
                            }
                        }
                        Field(
                            messages.sourceSlug,
                            hint = if (source == null) messages.sourceSlugHint else messages.connectionSlugKeptHint,
                            error = form.fieldError("slug"),
                        ) { field ->
                            TextInput(field, slug, autocomplete = "off", required = source != null, mono = true) {
                                slug = it
                                slugTyped = true
                            }
                        }
                        Field(messages.connection, error = form.fieldError("connection")) { field ->
                            Select(field, connection, connections.map { SelectOption(it.id, it.name) }) {
                                connection = it
                                retarget(newSchema = "", newTable = "")
                            }
                        }
                        // Turning it on here turns it off wherever it was: one source is the default, or none is.
                        Switch(messages.defaultSource, isDefault, messages.defaultSourceHint) { isDefault = it }
                    }
                }
                Panel(messages.sourceTable, messages.sourceTableIntro) {
                    FormColumn {
                        FieldRow {
                            Field(messages.schema, error = form.fieldError("schema")) { field ->
                                Select(
                                    field,
                                    schema,
                                    options(schemas?.map { SelectOption(it.name, it.name) }, messages.loading),
                                    disabled = schemas == null,
                                ) { retarget(newSchema = it, newTable = "") }
                            }
                            Field(messages.table, error = form.fieldError("table")) { field ->
                                Select(
                                    field,
                                    table,
                                    options(tables?.map { SelectOption(it.name, it.name) }, messages.loading),
                                    disabled = tables == null || schema.isEmpty(),
                                ) { retarget(newTable = it) }
                            }
                        }
                    }
                }
                Panel(messages.logColumns, messages.logColumnsIntro) {
                    FormColumn {
                        Field(
                            messages.timestampColumn,
                            hint = messages.timestampColumnHint,
                            error = form.fieldError("timestamp_column"),
                        ) { field ->
                            Select(
                                field,
                                timestampColumn,
                                options(columns?.let { SourceColumns.timestamps(it, messages) }, messages.loading),
                                disabled = columns == null || table.isEmpty(),
                            ) { timestampColumn = it }
                        }
                        Field(messages.defaultSelect, hint = messages.defaultSelectHint, error = form.fieldError("default_select")) {
                            ColumnPicker(messages.defaultSelect, "SELECT", available, defaultSelect) { defaultSelect = it }
                        }
                        Field(messages.bodyColumn, hint = messages.bodyColumnHint, error = form.fieldError("body_column")) { field ->
                            Select(field, bodyColumn, options(columns?.let { SourceColumns.texts(it, messages) }, messages.loading), disabled = columns == null) {
                                bodyColumn = it
                            }
                        }
                        Field(messages.severityColumn, hint = messages.severityColumnHint, error = form.fieldError("severity_column")) { field ->
                            Select(field, severityColumn, options(columns?.let { SourceColumns.any(it, messages) }, messages.loading), disabled = columns == null) {
                                severityColumn = it
                            }
                        }
                        Field(messages.serviceColumn, error = form.fieldError("service_column")) { field ->
                            Select(field, serviceColumn, options(columns?.let { SourceColumns.any(it, messages) }, messages.loading), disabled = columns == null) {
                                serviceColumn = it
                            }
                        }
                        Field(messages.facetColumns, hint = messages.facetColumnsHint, error = form.fieldError("facet_columns")) {
                            Row {
                                // Turned off, the list starts empty: the automatic columns are the server's to name.
                                Switch(messages.facetColumnsAutomatic, facetColumns == null) { automatic ->
                                    facetColumns = if (automatic) null else emptyList()
                                }
                                facetColumns?.let { picked ->
                                    ColumnPicker(messages.facetColumns, messages.facets, available, picked) { facetColumns = it }
                                }
                            }
                        }
                    }
                }
                // The database of a source is where a viewer's SQL condition runs, so the warning belongs here too.
                Banner(Tone.WARNING, messages.sourceLeastPrivilegeText, messages.sourceLeastPrivilegeTitle)
                FormErrorBanner(form, conflict = messages.sourceNameTaken)
                FormActions {
                    Button(
                        if (source == null) messages.newSource else messages.save,
                        ButtonVariant.PRIMARY, submit = true, loading = form.submitting, disabled = form.submitting,
                    )
                    Button(messages.cancel, ButtonVariant.GHOST, onClick = onCancel)
                }
            }
        }
    }
}

/** A plain column name; anything else in a default select is an expression the admin wrote. */
private val PLAIN_NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")

/** [loaded] when it has arrived, else one disabled entry saying so, so the select never looks empty. */
private fun options(loaded: List<SelectOption>?, loading: String): List<SelectOption> =
    loaded ?: listOf(SelectOption("", loading))
