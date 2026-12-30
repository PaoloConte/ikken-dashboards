package ikken.core.alert

import ikken.core.auth.Action
import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.Resource
import ikken.core.auth.User
import ikken.core.connection.DataSourceRegistry
import ikken.core.logs.keyColumnsOf
import ikken.core.logs.named
import ikken.core.logs.sqlIdentifiers
import ikken.core.source.SourceStore
import ikken.shared.IssueEventKind
import ikken.shared.RowsRefusal
import ikken.shared.SignalKey
import ikken.shared.SourceDataType
import ikken.shared.pinIntervalSeconds
import ikken.shared.sqlQuotingOf
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.onError

/** The queries of the rows behind one condition of an issue: one per signal, or why there are none (ADR 0031). */
class ConditionRowsQueries(val conditionId: String, val queries: List<Pair<SignalKey, String>>, val refused: RowsRefused?)

/**
 * *Show logs* on an issue (contract 09 §8, ADR 0031): each condition's query rewritten as one of the rows its
 * buckets were counted from, per signal of the issue. Editors' and admins', as Explore is, where these open.
 */
class IssueRowsService(
    private val store: AlertStore,
    private val sources: SourceStore,
    private val registry: DataSourceRegistry,
    private val authorizer: Authorizer,
) {
    /**
     * For every condition of the issue still there: the unfiltered query — of every signal — and one per signal the
     * issue holds of it; a `per_signal` issue's is its own signal only. A condition whose query cannot be rewritten,
     * or whose connection cannot be opened, says why instead: the page still shows, with the button disabled.
     */
    suspend fun rowsQueries(actor: User, issueId: String): Result<List<ConditionRowsQueries>, CoreError> {
        authorizer.check(actor, Action.EXPLORE, Resource.System).onError { return it }
        val issue = store.findIssue(issueId) ?: return CoreError.NotFound
        // The conditions the issue page lists (contract 09 §8): its own, those that breached in it and those still
        // breaching.
        val events = store.listEvents(issueId)
            .filter { it.kind == IssueEventKind.OPENED || it.kind == IssueEventKind.SIGNAL_BREACHED }
        val conditionIds = (listOfNotNull(issue.conditionId) + events.mapNotNull { it.conditionId } + issue.signals.map { it.conditionId })
            .distinct()
        return Ok(conditionIds.mapNotNull { store.findCondition(it) }.map { condition -> queriesOf(condition, issue) })
    }

    private suspend fun queriesOf(condition: Condition, issue: Issue): ConditionRowsQueries {
        val signals = issue.signal?.let { listOf(it) }
            ?: (listOf(emptyMap<String, String>()) + issue.signals.filter { it.conditionId == condition.id }.map { it.signal }).distinct()
        fun refused(refused: RowsRefused) = ConditionRowsQueries(condition.id, emptyList(), refused)

        val definition = condition.definition
        val open = registry.open(definition.connection).getOrElse { return refused(RowsRefused(RowsRefusal.CONNECTION_UNAVAILABLE)) }
        val dataSource = open.dataSource
        val quoting = sqlQuotingOf(open.connection.type)
        val sql = pinIntervalSeconds(definition.sql, definition.windowSeconds)
        val rows = when (val reading = ConditionRows.read(sql, dataSource.syntax, quoting)) {
            is RowsRefused -> return refused(reading)
            is ConditionRows -> reading
        }
        // When the table is one log source's, its instant is known: newest first. Otherwise in the database's order,
        // the condition's own time column being a bucket, not a column of the table.
        val identifiers = sqlIdentifiers(rows.from, dataSource.syntax, quoting)
        val named = sources.listByConnection(setOf(open.connection.id, open.connection.slug))
            .filter { it.dataType == SourceDataType.LOG && it.named(identifiers) }
        val orderBy = named.map { it.timestampColumn }.distinct().singleOrNull()?.let(dataSource.writer::quoteIdentifier)
        // One table, whichever of its sources names it: two tables of one name in two schemas leave it unknown.
        val source = named.distinctBy { Triple(it.schema, it.table, it.timestampColumn) }.singleOrNull()
        // The source's table is known too, so the columns can be chosen (owner, 2026-11-06): the ones that identify
        // a row, then every column the condition names anywhere in its code, in the table's order. Another table, a
        // join — where a bare name can be ambiguous — or a catalogue that does not answer keep `SELECT *`.
        val columns = source?.takeIf { !rows.joins }?.let { found ->
            val details = dataSource.describeTable(found.schema, found.table).getOrElse { null } ?: return@let null
            val used = sqlIdentifiers(sql, dataSource.syntax, quoting)
            (keyColumnsOf(found, details.columns) + details.columns.filter { it.name in used })
                .map { it.name }.distinct().map(dataSource.writer::quoteIdentifier).ifEmpty { null }
        }
        val queries = signals.map { signal ->
            when (val query = rows.sql(signal, columns, orderBy) { dataSource.inline(it) }) {
                is RowsRefused -> return refused(query)
                is RowsSql -> signal to query.sql
            }
        }
        return ConditionRowsQueries(condition.id, queries, null)
    }
}
