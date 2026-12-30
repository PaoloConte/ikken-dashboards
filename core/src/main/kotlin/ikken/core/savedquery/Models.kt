package ikken.core.savedquery

import ikken.shared.ResultChart
import ikken.shared.ResultView
import ikken.shared.TableView
import ikken.shared.TimeRange
import ikken.shared.VariableValue
import ikken.shared.View
import io.paoloconte.itsok.ItsOk
import kotlin.time.Instant

/** What the owner of a saved query writes. */
data class SavedQueryContent(
    val name: String,
    val connectionId: String,
    /** Stored as written. */
    val sql: String,
    /** The declared variables with their last value; JSON `null` = none. */
    val variables: List<VariableValue>,
    val timeRange: TimeRange,
    val shown: ResultView,
    val table: TableView,
    /** The chart settings, kept while the table is showing too; never null when [shown] is `CHART`. */
    val chart: ResultChart?,
) {
    /** What is on screen, as a dashboard panel would hold it. */
    val view: View get() = chart.takeIf { shown == ResultView.CHART } ?: table
}

/** A query kept in Explore, private to its owner (contract 01 §2). */
data class SavedQuery(
    val id: String,
    val ownerId: String,
    val content: SavedQueryContent,
    val createdAt: Instant,
    val updatedAt: Instant,
) : ItsOk<SavedQuery>

interface SavedQueryStore {
    /** False when the owner already has a query with that name. */
    suspend fun insert(query: SavedQuery): Boolean
    suspend fun findById(id: String): SavedQuery?

    /** Ordered by name. */
    suspend fun listByOwner(ownerId: String): List<SavedQuery>

    /** False when the owner has another query with that name. */
    suspend fun update(id: String, content: SavedQueryContent, updatedAt: Instant): Boolean
    suspend fun delete(id: String)

    /** How many queries that name the connection by one of [references] each owner has, by owner id (ADR 0024). */
    suspend fun countByOwner(references: Set<String>): Map<String, Int>
}
