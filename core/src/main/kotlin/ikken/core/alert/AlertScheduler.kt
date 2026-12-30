package ikken.core.alert

import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
import ikken.core.query.QueryService
import ikken.shared.MIN_ALERT_INTERVAL_SECONDS
import ikken.shared.QueryKind
import io.paoloconte.itsok.fold
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Runs every enabled condition of every enabled policy every `interval` (contract 09 §3), inside the server process:
 * one scheduler per install (ADR 0027 §13). Evaluations of one condition never overlap: one still running when the
 * next is due waits for a tick after it ends, and [log] says so.
 */
class AlertScheduler(
    private val store: AlertStore,
    private val queries: QueryService,
    private val issues: IssueService,
    private val clock: Clock,
    private val log: (String) -> Unit = {},
) {
    /** The conditions being evaluated now. */
    private val running: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** When each condition's last evaluation started; after a restart its stored last run stands in. */
    private val started = ConcurrentHashMap<String, Instant>()

    /** Every [tick], until [scope] ends: the due conditions start, and issues past their policy's `max_age` close. */
    fun start(scope: CoroutineScope, tick: Duration = 5.seconds): Job = scope.launch {
        while (isActive) {
            try {
                tick(scope)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A store that fails once must not stop alerting for good: the next tick tries again.
                log("Alert scheduling failed: ${e.message}")
            }
            delay(tick)
        }
    }

    /** One pass: starts in [scope] the evaluation of each due condition that is not running, and expires issues. */
    suspend fun tick(scope: CoroutineScope): List<Job> {
        issues.expireIssues()
        val now = clock.now()
        return store.listPolicies().filter { it.enabled }.flatMap { store.listConditions(it.id) }.filter { it.enabled }.mapNotNull { condition ->
            val last = started[condition.id] ?: condition.lastEvaluatedAt
            if (last != null && now < last + dueAfter(condition)) return@mapNotNull null
            if (!running.add(condition.id)) {
                log("Alert condition ${condition.id} is due but its last evaluation is still running; it waits")
                return@mapNotNull null
            }
            started[condition.id] = now
            scope.launch {
                try {
                    evaluate(condition)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("Alert condition ${condition.id} could not be evaluated: ${e.message}")
                } finally {
                    running.remove(condition.id)
                }
            }
        }
    }

    /**
     * Runs [condition]'s query over each of its pending spans ([pendingSpans]), oldest first, and records what each came
     * to. A failure ends the run: the spans from there on are left for the next evaluation.
     */
    internal suspend fun evaluate(condition: Condition) {
        val definition = condition.definition
        val spans = pendingSpans(definition, condition.evaluatedTo, clock.now())
        if (spans.size > 1) log("Alert condition ${condition.id} catches up ${spans.size - 1} spans from ${condition.evaluatedTo}")
        for (span in spans) {
            val read = queryRange(definition, span)
            val outcome = queries.runCondition(definition.connection, definition.sql, read.from, read.to, definition.windowSeconds, QueryKind.ALERTS).fold(
                { result -> readSignals(definition, span, result).fold({ EvaluationOutcome.Read(span, it) }, { EvaluationOutcome.Failed(it.message) }) },
                { EvaluationOutcome.Failed(failureMessage(it)) },
            )
            issues.recordEvaluation(condition.policyId, condition.id, outcome, evaluated = definition)
            if (outcome is EvaluationOutcome.Failed) {
                // A first failure is told to nobody (ADR 0028), so the log is what says it happened.
                log("Alert condition ${condition.id} failed to evaluate the span ending ${span.to}: ${outcome.message}")
                return
            }
        }
    }
}

/** How long after its last evaluation started [condition] is due: sooner after a first failure, which waits to be told. */
private fun dueAfter(condition: Condition): Duration {
    val interval = condition.definition.intervalSeconds.seconds
    return if (condition.failingSince != null && !condition.failureConfirmed) minOf(interval, FAILURE_RECHECK) else interval
}

/** When a condition whose evaluation failed once is evaluated again (contract 09 §4). */
internal val FAILURE_RECHECK = MIN_ALERT_INTERVAL_SECONDS.seconds

/** What a failed query says on the condition and in the "evaluation failing" notification. */
internal fun failureMessage(error: CoreError): String = when (error) {
    is QueryError.DatabaseError -> error.message
    is QueryError.ConnectionFailed -> "The connection failed: ${error.message}"
    is QueryError.ReadOnlyViolation -> error.message
    is QueryError.StatementNotAllowed -> error.message
    is QueryError.InvalidTemplate -> error.message
    is QueryError.UnsetVariable -> "The query uses {{${error.name}}}, which a condition cannot set"
    QueryError.ConnectionNotFound -> "The connection does not exist"
    QueryError.Timeout -> "The query timed out"
    is QueryError.Busy -> error.message
    else -> "The query failed (${error::class.simpleName})"
}
