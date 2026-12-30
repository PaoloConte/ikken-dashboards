package ikken.core.alert

import ikken.core.auth.Action
import ikken.core.auth.AuditLog
import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.Resource
import ikken.core.auth.User
import ikken.core.auth.asInvalid
import ikken.core.auth.lengthErrors
import ikken.core.auth.nameErrors
import ikken.core.auth.sha256
import ikken.core.connection.DataSourceRegistry
import ikken.core.query.QueryService
import ikken.shared.ALERT_WINDOW_SECONDS
import ikken.shared.AlertPoint
import ikken.shared.ColumnType
import ikken.shared.ConditionDefinition
import ikken.shared.ConditionStarterDto
import ikken.shared.FieldError
import ikken.shared.FieldErrors
import ikken.shared.GapFill
import ikken.shared.MAX_SQL_LENGTH
import ikken.shared.MAX_ALERT_DELAY_SECONDS
import ikken.shared.MAX_ALERT_GROUP_COLUMNS
import ikken.shared.MAX_ALERT_DESCRIPTION_LENGTH
import ikken.shared.MAX_NAME_LENGTH
import ikken.shared.MAX_ALERT_DURATION_SECONDS
import ikken.shared.MAX_ALERT_INTERVAL_SECONDS
import ikken.shared.maxAlertLookbackSeconds
import ikken.shared.maxAlertPreviewDays
import ikken.shared.MIN_ALERT_INTERVAL_SECONDS
import ikken.shared.PreviewConditionRequest
import ikken.shared.PreviewConditionResponse
import ikken.shared.PreviewSignalDto
import ikken.shared.QueryKind
import ikken.shared.SaveConditionRequest
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getErrorOrNull
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.onError
import java.util.UUID
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

/**
 * Alert conditions (contract 09 §1): every role reads them, editors and admins change and preview them. Saving runs
 * the query once over the last `duration`, so that a column the condition names and the result lacks is a field
 * error then rather than a failing evaluation later (§6).
 */
class ConditionService(
    private val store: AlertStore,
    private val issues: IssueService,
    private val queries: QueryService,
    private val registry: DataSourceRegistry,
    private val clock: Clock,
    private val authorizer: Authorizer,
    private val audit: AuditLog,
) {
    /** Every condition, by name: conditions stand on their own, and a policy is one of their settings (Q16). */
    suspend fun list(actor: User): Result<List<Condition>, CoreError> {
        authorizer.check(actor, Action.VIEW_ALERTS, Resource.System).onError { return it }
        return Ok(store.listConditions(null))
    }

    suspend fun find(actor: User, id: String): Result<Condition, CoreError> {
        authorizer.check(actor, Action.VIEW_ALERTS, Resource.System).onError { return it }
        return store.findCondition(id)?.let { Ok(it) } ?: CoreError.NotFound
    }

    suspend fun create(actor: User, request: SaveConditionRequest): Result<Condition, CoreError> {
        authorizer.check(actor, Action.MANAGE_ALERTS, Resource.System).onError { return it }
        val errors = nameErrors("name", request.name) + descriptionErrors(request.description) + definitionErrors(request.definition) +
            listOfNotNull(FieldErrors.unknownPolicy("policy").takeIf { store.findPolicy(request.policy) == null })
        errors.asInvalid()?.let { return it }
        val definition = request.definition.trimmed()
        checkColumns(definition).onError { return it }
        val now = clock.now()
        val condition = Condition(
            UUID.randomUUID().toString(), request.policy, request.name.trim(), request.enabled, definition,
            description = request.trimmedDescription(), severity = request.severity, createdAt = now, updatedAt = now,
        )
        store.insertCondition(condition)
        audit.record("alert_condition_created", "actor_id" to actor.id, "condition_id" to condition.id, "policy_id" to condition.policyId)
        return Ok(condition)
    }

    /**
     * An edit keeps the condition's open issues: the next evaluation, under the new definition, decides (Q7).
     * Disabling it, or pointing it at another policy (Q16), withdraws it from its issues, in the transaction that saves
     * it ([IssueService.saveCondition]).
     */
    suspend fun update(actor: User, id: String, request: SaveConditionRequest): Result<Condition, CoreError> {
        authorizer.check(actor, Action.MANAGE_ALERTS, Resource.System).onError { return it }
        val stored = store.findCondition(id) ?: return CoreError.NotFound
        val errors = nameErrors("name", request.name) + descriptionErrors(request.description) + definitionErrors(request.definition) +
            listOfNotNull(FieldErrors.unknownPolicy("policy").takeIf { request.policy != stored.policyId && store.findPolicy(request.policy) == null })
        errors.asInvalid()?.let { return it }
        val definition = request.definition.trimmed()
        checkColumns(definition).onError { return it }
        val condition = stored.copy(
            policyId = request.policy, name = request.name.trim(), enabled = request.enabled, definition = definition,
            description = request.trimmedDescription(), severity = request.severity, updatedAt = clock.now(),
        )
        issues.saveCondition(actor, condition, stored.policyId).onError { return it }
        audit.record("alert_condition_updated", "actor_id" to actor.id, "condition_id" to id, "policy_id" to condition.policyId)
        // As stored: saving may have changed the evaluation fields, which are not the edit's own.
        return store.findCondition(id)?.let { Ok(it) } ?: CoreError.NotFound
    }

    /**
     * Turns it on or off and nothing else, from the conditions list: unlike [update] its query is not run, so a failing
     * condition can be turned off. Turning it off withdraws it from its issues, as [update] does.
     */
    suspend fun setEnabled(actor: User, id: String, enabled: Boolean): Result<Condition, CoreError> {
        authorizer.check(actor, Action.MANAGE_ALERTS, Resource.System).onError { return it }
        val stored = store.findCondition(id) ?: return CoreError.NotFound
        if (stored.enabled == enabled) return Ok(stored)
        val condition = stored.copy(enabled = enabled, updatedAt = clock.now())
        issues.saveCondition(actor, condition, stored.policyId).onError { return it }
        audit.record("alert_condition_updated", "actor_id" to actor.id, "condition_id" to id, "policy_id" to condition.policyId)
        // As stored: saving may have changed the evaluation fields, which are not the edit's own.
        return store.findCondition(id)?.let { Ok(it) } ?: CoreError.NotFound
    }

    /** Withdraws it from its issues and deletes it, in one transaction (Q7, Q12); their history stays. */
    suspend fun delete(actor: User, id: String): Result<Unit, CoreError> {
        authorizer.check(actor, Action.MANAGE_ALERTS, Resource.System).onError { return it }
        val stored = store.findCondition(id) ?: return CoreError.NotFound
        if (!issues.deleteCondition(actor, stored)) return CoreError.NotFound
        audit.record("alert_condition_deleted", "actor_id" to actor.id, "condition_id" to id)
        return Ok
    }

    /**
     * The starter query for [connection]'s database (contract 09 §8), its bucket written by the datasource
     * (`SqlWriter.timeBucket`): the UTC-aligned bucket the window boundaries of §2 are checked against.
     */
    suspend fun starter(actor: User, connection: String): Result<ConditionStarterDto, CoreError> {
        authorizer.check(actor, Action.MANAGE_ALERTS, Resource.System).onError { return it }
        val open = registry.open(connection).getOrElse { return it }
        val bucket = open.dataSource.writer.timeBucket("ts", "{{interval_seconds}}")
        val sql = "SELECT $bucket AS t, avg(value) AS value\nFROM my_table\nWHERE ts >= {{from}} AND ts < {{to}}\nGROUP BY t\nORDER BY t\n"
        return Ok(ConditionStarterDto(sql, timeColumn = "t", valueColumn = "value"))
    }

    /**
     * The condition run over the picked range as the scheduler would have run it (contract 09 §3 Preview): the series of
     * each signal, and where it would have been breaching. Explore's limits apply, a person waiting for it.
     */
    suspend fun preview(actor: User, request: PreviewConditionRequest): Result<PreviewConditionResponse, CoreError> {
        authorizer.check(actor, Action.MANAGE_ALERTS, Resource.System).onError { return it }
        definitionErrors(request.definition).asInvalid()?.let { return it }
        val definition = request.definition.trimmed()
        val range = queries.resolve(request.range, request.timezone).getOrElse { return it }
        // Its query must fit its row limit, and its work grows with the range (Q14): with 1-minute buckets, 3 days.
        val maxDays = maxAlertPreviewDays(definition.windowSeconds)
        if (range.to - range.from > maxDays.days) return CoreError.Invalid(listOf(FieldErrors.rangeTooLong("range", maxDays)))
        val span = previewSpan(definition, range.from, range.to)
        val read = queryRange(definition, span)
        val run = queries.runCondition(definition.connection, definition.sql, read.from, read.to, definition.windowSeconds, QueryKind.EXPLORE)
        // SQL the editor wrote, run on their asking: audited as an ad-hoc query is, by its hash (contract 01 §4).
        audit.record(
            "alert_preview", "user_id" to actor.id, "connection_id" to definition.connection, "sql_sha256" to sha256(definition.sql),
            "error" to run.getErrorOrNull()?.let { it::class.simpleName },
        )
        val result = run.getOrElse { return it }
        val signals = readSignals(definition, span, result).getOrElse { return shapeError(it) }
        return Ok(
            PreviewConditionResponse(
                from = span.from,
                to = span.to,
                threshold = definition.threshold,
                signals = signals.map { (signal, buckets) -> PreviewSignalDto(signal, buckets.entries.sortedBy { it.key }.map { AlertPoint(it.key, it.value) }) },
                breaches = breachSpans(definition, span.from, span.to, signals),
            ),
        )
    }

    /**
     * Runs the query once over the span an evaluation now would judge. Only what the definition names is checked: a
     * column missing or of the wrong type is a field error on the field that names it; rows that do not fit, or none,
     * are left to the evaluations, which report them on the condition.
     */
    private suspend fun checkColumns(definition: ConditionDefinition): Result<Unit, CoreError> {
        val span = evaluationSpan(definition, clock.now())
        val read = queryRange(definition, span)
        val result = queries.runCondition(definition.connection, definition.sql, read.from, read.to, definition.windowSeconds, QueryKind.ALERTS)
            .getOrElse { return it }
        fun pathOf(column: String) = when (column) {
            definition.timeColumn -> "definition.time_column"
            definition.valueColumn -> "definition.value_column"
            else -> "definition.group_columns[${definition.groupColumns.indexOf(column)}]"
        }
        return when (val problem = readSignals(definition, span, result).getErrorOrNull()) {
            is ResultProblem.MissingColumn -> CoreError.Invalid(listOf(FieldErrors.columnNotInResult(pathOf(problem.column), problem.column)))
            is ResultProblem.WrongColumnType -> {
                val expected = if (problem.column == definition.timeColumn) ColumnType.DATETIME else ColumnType.FLOAT
                CoreError.Invalid(listOf(FieldErrors.wrongColumnType(pathOf(problem.column), problem.column, expected, problem.type)))
            }
            else -> Ok
        }
    }

    private fun shapeError(problem: ResultProblem) = CoreError.Invalid(listOf(FieldErrors.alertResultShape("definition.sql", problem.message)))
}

/** Every rule of contract 09 §1 on a definition, the paths under `definition`. */
private fun descriptionErrors(description: String?) = lengthErrors("description", description?.trim(), MAX_ALERT_DESCRIPTION_LENGTH)

/** Stored trimmed; a blank description is none. */
private fun SaveConditionRequest.trimmedDescription() = description?.trim()?.takeIf { it.isNotEmpty() }

internal fun definitionErrors(definition: ConditionDefinition): List<FieldError> = buildList {
    fun path(field: String) = "definition.$field"
    if (definition.connection.isBlank()) add(FieldErrors.blank(path("connection")))
    if (definition.sql.isBlank()) add(FieldErrors.blank(path("sql")))
    addAll(lengthErrors(path("sql"), definition.sql, MAX_SQL_LENGTH))
    if (definition.timeColumn.isBlank()) add(FieldErrors.blank(path("time_column")))
    addAll(lengthErrors(path("time_column"), definition.timeColumn, MAX_NAME_LENGTH))
    if (definition.valueColumn.isBlank()) add(FieldErrors.blank(path("value_column")))
    addAll(lengthErrors(path("value_column"), definition.valueColumn, MAX_NAME_LENGTH))
    if (definition.groupColumns.size > MAX_ALERT_GROUP_COLUMNS) add(FieldErrors.tooMany(path("group_columns"), MAX_ALERT_GROUP_COLUMNS))
    definition.groupColumns.take(MAX_ALERT_GROUP_COLUMNS).forEachIndexed { i, column ->
        if (column.isBlank()) add(FieldErrors.blank(path("group_columns[$i]")))
        addAll(lengthErrors(path("group_columns[$i]"), column, MAX_NAME_LENGTH))
    }
    if (definition.windowSeconds !in ALERT_WINDOW_SECONDS) {
        add(FieldErrors.invalidValue(path("window_seconds"), ALERT_WINDOW_SECONDS.map { it.toString() }))
    } else if (definition.durationSeconds !in definition.windowSeconds..MAX_ALERT_DURATION_SECONDS) {
        add(FieldErrors.outOfRange(path("duration_seconds"), definition.windowSeconds, MAX_ALERT_DURATION_SECONDS))
    } else if (definition.durationSeconds % definition.windowSeconds != 0) {
        add(FieldErrors.notMultipleOf(path("duration_seconds"), "window_seconds"))
    }
    val lookback = definition.lookbackSeconds
    if (lookback != null) {
        if (definition.rollup == null) add(FieldErrors.requiredWhen(path("rollup"), "lookback_seconds", "set"))
        if (definition.windowSeconds in ALERT_WINDOW_SECONDS) {
            val max = maxAlertLookbackSeconds(definition.windowSeconds, definition.durationSeconds)
            if (lookback <= definition.windowSeconds || lookback > max) {
                add(FieldErrors.outOfRange(path("lookback_seconds"), definition.windowSeconds + 1, max))
            } else if (lookback % definition.windowSeconds != 0) {
                add(FieldErrors.notMultipleOf(path("lookback_seconds"), "window_seconds"))
            }
        }
    } else if (definition.rollup != null) {
        add(FieldErrors.notAllowedWhen(path("rollup"), "lookback_seconds", "absent"))
    }
    if (definition.intervalSeconds !in MIN_ALERT_INTERVAL_SECONDS..MAX_ALERT_INTERVAL_SECONDS) {
        add(FieldErrors.outOfRange(path("interval_seconds"), MIN_ALERT_INTERVAL_SECONDS, MAX_ALERT_INTERVAL_SECONDS))
    }
    if (definition.delaySeconds !in 0..MAX_ALERT_DELAY_SECONDS) add(FieldErrors.outOfRange(path("delay_seconds"), 0, MAX_ALERT_DELAY_SECONDS))
    if (definition.gapFill == GapFill.STATIC && definition.gapFillValue == null) {
        add(FieldErrors.requiredWhen(path("gap_fill_value"), "gap_fill", "static"))
    }
    if (definition.gapFill != GapFill.STATIC && definition.gapFillValue != null) {
        add(FieldErrors.notAllowedWhen(path("gap_fill_value"), "gap_fill", definition.gapFill.name.lowercase()))
    }
}

private fun ConditionDefinition.trimmed() = copy(
    connection = connection.trim(),
    timeColumn = timeColumn.trim(),
    valueColumn = valueColumn.trim(),
    groupColumns = groupColumns.map { it.trim() },
)
