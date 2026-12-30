package ikken.web.explore

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ikken.shared.ConnectionDto
import ikken.shared.SchemaInfo
import ikken.shared.TableDetails
import ikken.shared.TableInfo
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.LocalMessages
import ikken.web.connectionTypeName
import ikken.web.failureText
import ikken.web.ui.Field
import ikken.web.ui.Glyph
import ikken.web.ui.SearchInput
import ikken.web.ui.Select
import ikken.web.ui.SelectOption
import ikken.web.ui.SidePane
import ikken.web.ui.SqlDialect
import ikken.web.ui.Tone
import ikken.web.ui.Tree
import ikken.web.ui.TreeBranch
import ikken.web.ui.TreeLeaf
import ikken.web.ui.TreeNote

/**
 * What was loaded of one connection's catalog, which nodes are unfolded and the table filter. The page keeps it, so
 * that the browser comes back as it was each time it is opened as a drawer.
 */
class SchemaCatalog(val connectionId: String) {
    var filter by mutableStateOf("")
    var schemas by mutableStateOf<ApiResult<List<SchemaInfo>>?>(null)
    val tables = mutableStateMapOf<String, ApiResult<List<TableInfo>>>()
    val columns = mutableStateMapOf<Pair<String, String>, ApiResult<TableDetails>>()
    val open = mutableStateMapOf<Any, Boolean>()
}

/**
 * Connection selector, "Filter tables" and the lazy tree schema → table → column (contract 07 §5). Tables load when
 * their schema is unfolded and columns when their table is; a filter unfolds every schema, so all tables load, and
 * then hides the schemas without a matching table. [onInsert] receives a name written as the dialect needs it; a table
 * comes with its schema.
 */
@Composable
fun SchemaBrowser(connections: List<ConnectionDto>, catalog: SchemaCatalog, onConnection: (String) -> Unit, onInsert: (String) -> Unit) {
    val messages = LocalMessages.current
    val connectionId = catalog.connectionId
    val filter = catalog.filter
    val dialect = sqlDialectOf(connections.find { it.id == connectionId }?.type.orEmpty())
    // The connection of a saved query may have been deleted since.
    val deleted = connections.none { it.id == connectionId }

    LaunchedEffect(catalog) {
        if (deleted || catalog.schemas != null) return@LaunchedEffect
        val schemas = Api.schemas(connectionId)
        catalog.schemas = schemas
        // A single schema is what the user came for.
        (schemas as? ApiResult.Success)?.value?.singleOrNull()?.let { catalog.open[it.name] = true }
    }
    val filtering = filter.isNotBlank()

    SidePane(
        header = {
            Field(messages.connection) { field ->
                val options = connections.map { SelectOption(it.id, "${it.name} · ${connectionTypeName(it.type)}") }
                Select(field, connectionId, if (deleted) listOf(SelectOption(connectionId, messages.deletedConnection)) + options else options, onChange = onConnection)
            }
            SearchInput(messages.filterTables, filter) { catalog.filter = it }
        },
    ) {
        Tree(messages.schemaBrowser) {
            val schemas = catalog.schemas
            when {
                deleted -> TreeNote(messages.deletedConnectionText)
                schemas == null -> TreeNote(messages.loading)
                schemas is ApiResult.Failure -> TreeNote(messages.failureText(schemas), Tone.DANGER)
                schemas is ApiResult.Success -> {
                    val shown = schemas.value.filter { schema ->
                        !filtering || (catalog.tables[schema.name] as? ApiResult.Success)?.value?.none { it.matches(filter) } != true
                    }
                    if (shown.isEmpty()) TreeNote(messages.noMatchingTables)
                    shown.forEach { schema ->
                        val open = filtering || catalog.open[schema.name] == true
                        TreeBranch(
                            schema.name, Glyph.DATABASE, open, messages.expand(schema.name),
                            onToggle = { catalog.open[schema.name] = !open },
                            actionHint = messages.insertName,
                            onAction = { onInsert(dialect.quoted(schema.name)) },
                        ) { Tables(catalog, schema.name, dialect, onInsert) }
                    }
                }
            }
        }
    }
}

private fun SqlDialect.quoted(vararg names: String) = names.joinToString(".") { quoteIdentifier(this, it) }

private fun TableInfo.matches(filter: String) = name.contains(filter.trim(), ignoreCase = true)

@Composable
private fun Tables(catalog: SchemaCatalog, schema: String, dialect: SqlDialect, onInsert: (String) -> Unit) {
    val messages = LocalMessages.current
    when (val tables = catalog.tables[schema]) {
        null -> {
            TreeNote(messages.loading)
            LaunchedEffect(catalog, schema) { catalog.tables[schema] = Api.tables(catalog.connectionId, schema) }
        }
        is ApiResult.Failure -> TreeNote(messages.failureText(tables), Tone.DANGER)
        is ApiResult.Success -> {
            if (tables.value.isEmpty()) TreeNote(messages.noTables)
            tables.value.filter { it.matches(catalog.filter) }.forEach { table ->
                val key = schema to table.name
                val open = catalog.open[key] == true
                TreeBranch(
                    table.name, Glyph.TABLE, open, messages.expand(table.name),
                    onToggle = { catalog.open[key] = !open },
                    actionHint = messages.insertName,
                    onAction = { onInsert(dialect.quoted(schema, table.name)) },
                    tooltip = listOfNotNull(table.kind, table.comment).joinToString("\n"),
                ) {
                    when (val details = catalog.columns[key]) {
                        null -> {
                            TreeNote(messages.loading)
                            LaunchedEffect(catalog, key) { catalog.columns[key] = Api.tableDetails(catalog.connectionId, schema, table.name) }
                        }
                        is ApiResult.Failure -> TreeNote(messages.failureText(details), Tone.DANGER)
                        is ApiResult.Success -> {
                            if (details.value.columns.isEmpty()) TreeNote(messages.noColumns)
                            details.value.columns.forEach { column ->
                                TreeLeaf(
                                    column.name, column.type.name.lowercase(), messages.insertName,
                                    onAction = { onInsert(dialect.quoted(column.name)) },
                                    tooltip = listOfNotNull(column.nativeType, column.comment).joinToString("\n"),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
