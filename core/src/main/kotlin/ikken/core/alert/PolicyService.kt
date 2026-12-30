package ikken.core.alert

import ikken.core.auth.Action
import ikken.core.auth.AuditLog
import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.Resource
import ikken.core.auth.User
import ikken.core.auth.asInvalid
import ikken.core.auth.nameErrors
import ikken.shared.FieldError
import ikken.shared.FieldErrors
import ikken.shared.MIN_ISSUE_MAX_AGE_SECONDS
import ikken.shared.SavePolicyRequest
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.onError
import java.util.UUID
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Alert policies (contract 09 §1): every role reads them, editors and admins change them (ADR 0027 §10). A change of
 * grouping, disabling, or deleting closes the policy's open issues (Q12, Q13); conditions refer to them (Q16).
 */
class PolicyService(
    private val store: AlertStore,
    private val issues: IssueService,
    private val clock: Clock,
    private val authorizer: Authorizer,
    private val audit: AuditLog,
) {
    suspend fun list(actor: User): Result<List<Policy>, CoreError> {
        authorizer.check(actor, Action.VIEW_ALERTS, Resource.System).onError { return it }
        return Ok(store.listPolicies())
    }

    suspend fun find(actor: User, id: String): Result<Policy, CoreError> {
        authorizer.check(actor, Action.VIEW_ALERTS, Resource.System).onError { return it }
        return store.findPolicy(id)?.let { Ok(it) } ?: CoreError.NotFound
    }

    suspend fun create(actor: User, request: SavePolicyRequest): Result<Policy, CoreError> {
        authorizer.check(actor, Action.MANAGE_ALERTS, Resource.System).onError { return it }
        errors(request).asInvalid()?.let { return it }
        val now = clock.now()
        val policy = request.toPolicy(UUID.randomUUID().toString(), createdAt = now, updatedAt = now)
        if (store.insertPolicy(policy) == AlertSaved.NAME_TAKEN) return NAME_TAKEN
        audit.record("alert_policy_created", "actor_id" to actor.id, "policy_id" to policy.id)
        return Ok(policy)
    }

    suspend fun update(actor: User, id: String, request: SavePolicyRequest): Result<Policy, CoreError> {
        authorizer.check(actor, Action.MANAGE_ALERTS, Resource.System).onError { return it }
        val stored = store.findPolicy(id) ?: return CoreError.NotFound
        errors(request).asInvalid()?.let { return it }
        val policy = request.toPolicy(id, createdAt = stored.createdAt, updatedAt = clock.now())
        // A new grouping leaves open issues under keys the next evaluations no longer make, and a disabled policy has
        // nothing left to recover them: either closes them, closed by the actor (Q13), in the transaction that saves
        // the policy, and only when it is saved. Breaches that go on reopen under the new grouping at the next evaluation.
        when (issues.savePolicy(actor, policy)) {
            null -> return CoreError.NotFound
            AlertSaved.NAME_TAKEN -> return NAME_TAKEN
            AlertSaved.OK -> Unit
        }
        audit.record("alert_policy_updated", "actor_id" to actor.id, "policy_id" to id)
        return Ok(policy)
    }

    /**
     * Closes its open issues (Q12) and deletes it, in one transaction; its issues' history stays. A policy that
     * conditions refer to is [CoreError.PolicyInUse] (Q16).
     */
    suspend fun delete(actor: User, id: String): Result<Unit, CoreError> {
        authorizer.check(actor, Action.MANAGE_ALERTS, Resource.System).onError { return it }
        issues.deletePolicy(actor, id).onError { return it }
        audit.record("alert_policy_deleted", "actor_id" to actor.id, "policy_id" to id)
        return Ok
    }

    private suspend fun errors(request: SavePolicyRequest): List<FieldError> = buildList {
        addAll(nameErrors("name", request.name))
        request.maxAgeSeconds?.let { if (it < MIN_ISSUE_MAX_AGE_SECONDS) add(FieldErrors.tooSmall("max_age_seconds", MIN_ISSUE_MAX_AGE_SECONDS)) }
        val known = store.listDestinations().associateBy { it.id }
        request.destinations.forEachIndexed { i, id -> if (id !in known) add(FieldErrors.unknownDestination("destinations[$i]")) }
        // Options are chosen by id only: what one does is its destination's business.
        request.options.forEach { (destinationId, optionIds) ->
            if (destinationId !in request.destinations) add(FieldErrors.notAPolicyDestination("options.$destinationId"))
            else known[destinationId]?.let { destination ->
                val ids = destination.options.map { it.id }.toSet()
                optionIds.forEachIndexed { i, id -> if (id !in ids) add(FieldErrors.unknownOption("options.$destinationId[$i]")) }
            }
        }
    }

    private fun SavePolicyRequest.toPolicy(id: String, createdAt: Instant, updatedAt: Instant) = Policy(
        id = id,
        name = name.trim(),
        grouping = grouping,
        closeOnRecovery = closeOnRecovery,
        maxAgeSeconds = maxAgeSeconds,
        destinationIds = destinations.distinct(),
        options = options.mapValues { it.value.distinct() }.filterValues { it.isNotEmpty() },
        enabled = enabled,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

    private companion object {
        val NAME_TAKEN = CoreError.Invalid(listOf(FieldErrors.taken("name")))
    }
}
