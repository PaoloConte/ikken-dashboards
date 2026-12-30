package ikken.core.savedquery

import ikken.core.auth.Action
import ikken.core.auth.AuditLog
import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
import ikken.core.auth.Resource
import ikken.core.auth.User
import ikken.core.auth.lengthErrors
import ikken.core.auth.nameErrors
import ikken.core.connection.DataSourceRegistry
import ikken.core.query.QueryTemplate
import ikken.core.query.declarationErrors
import ikken.core.query.DEFAULT_CACHE_TTL
import ikken.core.query.resolveTimeRange
import ikken.core.query.typedValue
import ikken.shared.FieldError
import ikken.shared.FieldErrors
import ikken.shared.MAX_SQL_LENGTH
import ikken.shared.ResultView
import ikken.shared.TimeRange
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.fold
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.onError
import kotlinx.serialization.json.JsonNull
import java.time.ZoneOffset
import java.util.UUID
import kotlin.time.Clock

/**
 * The saved queries of Explore (ADR 0012). Everyone works on their own only: the query of someone else does not
 * exist for the actor, whatever their role.
 */
class SavedQueryService(
    private val store: SavedQueryStore,
    private val registry: DataSourceRegistry,
    private val clock: Clock,
    private val authorizer: Authorizer,
    private val audit: AuditLog,
) {
    suspend fun list(actor: User): Result<List<SavedQuery>, CoreError> {
        allowed(actor).onError { return it }
        return Ok(store.listByOwner(actor.id))
    }

    suspend fun get(actor: User, id: String): Result<SavedQuery, CoreError> = owned(actor, id)

    suspend fun create(actor: User, content: SavedQueryContent): Result<SavedQuery, CoreError> {
        allowed(actor).onError { return it }
        val valid = validated(content).getOrElse { return it }
        val now = clock.now()
        val query = SavedQuery(UUID.randomUUID().toString(), actor.id, valid, now, now)
        if (!store.insert(query)) return NAME_TAKEN
        audit.record("saved_query_created", "actor_id" to actor.id, "saved_query_id" to query.id)
        return query
    }

    /** Replaces everything the owner wrote. */
    suspend fun update(actor: User, id: String, content: SavedQueryContent): Result<SavedQuery, CoreError> {
        val current = owned(actor, id).getOrElse { return it }
        val valid = validated(content).getOrElse { return it }
        val updated = current.copy(content = valid, updatedAt = clock.now())
        if (!store.update(id, valid, updated.updatedAt)) return NAME_TAKEN
        audit.record("saved_query_updated", "actor_id" to actor.id, "saved_query_id" to id)
        return updated
    }

    suspend fun delete(actor: User, id: String): Result<Unit, CoreError> {
        owned(actor, id).onError { return it }
        store.delete(id)
        audit.record("saved_query_deleted", "actor_id" to actor.id, "saved_query_id" to id)
        return Ok
    }

    private fun allowed(actor: User) = authorizer.check(actor, Action.MANAGE_OWN_SAVED_QUERIES, Resource.Account(actor.id))

    private suspend fun owned(actor: User, id: String): Result<SavedQuery, CoreError> {
        allowed(actor).onError { return it }
        val query = store.findById(id) ?: return CoreError.NotFound
        authorizer.check(actor, Action.MANAGE_OWN_SAVED_QUERIES, Resource.Account(query.ownerId)).onError { return CoreError.NotFound }
        return query
    }

    /** [content] with its name trimmed, when it may be stored. */
    private suspend fun validated(content: SavedQueryContent): Result<SavedQueryContent, CoreError> {
        val errors = nameErrors("name", content.name) + listOfNotNull(
            FieldErrors.blank("sql").takeIf { content.sql.isBlank() },
            FieldErrors.requiredWhen("chart", "shown", "chart").takeIf { content.shown == ResultView.CHART && content.chart == null },
        ) + lengthErrors("sql", content.sql, MAX_SQL_LENGTH) + timeRangeErrors(content.timeRange) + declarationErrors(content.variables) + valueErrors(content) + templateErrors(content)
        return if (errors.isEmpty()) Ok(content.copy(name = content.name.trim())) else CoreError.Invalid(errors)
    }

    /** Only the errors are read, and they do not depend on the step. */
    private fun timeRangeErrors(range: TimeRange): List<FieldError> =
        resolveTimeRange(range, clock.now(), ZoneOffset.UTC, DEFAULT_CACHE_TTL).fold({ emptyList() }, { (it as CoreError.Invalid).errors })

    private fun valueErrors(content: SavedQueryContent): List<FieldError> = content.variables.mapIndexedNotNull { index, variable ->
        FieldErrors.wrongVariableType("variables[$index].value", variable.type, variable.list)
            .takeIf { variable.value !is JsonNull && variable.typedValue() == null }
    }

    /**
     * The SQL is checked as a template only (contract 03 §2), in the dialect of its connection, which must exist. A
     * connection that cannot be opened leaves the SQL unchecked: every run checks it again.
     */
    private suspend fun templateErrors(content: SavedQueryContent): List<FieldError> {
        val syntax = registry.open(content.connectionId).getOrElse {
            return listOfNotNull(FieldErrors.connectionNotFound("connection_id").takeIf { _ -> it == QueryError.ConnectionNotFound })
        }.dataSource.syntax
        return QueryTemplate.parse(content.sql, syntax).fold(
            { emptyList() },
            { listOf(FieldErrors.invalidTemplate("sql", (it as QueryError.InvalidTemplate).message)) },
        )
    }

    private companion object {
        val NAME_TAKEN = CoreError.Conflict(CoreError.Conflict.Reason.SAVED_QUERY_NAME_TAKEN)
    }
}
