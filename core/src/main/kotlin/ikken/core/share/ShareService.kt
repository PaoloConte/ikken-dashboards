package ikken.core.share

import ikken.core.auth.Action
import ikken.core.auth.AuditLog
import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.SecretGenerator
import ikken.core.auth.User
import ikken.core.auth.asInvalid
import ikken.core.auth.newSecret
import ikken.core.auth.sha256
import ikken.core.dashboard.DashboardStore
import ikken.core.dashboard.findVisible
import ikken.core.dashboard.resource
import ikken.core.query.DEFAULT_CACHE_TTL
import ikken.core.query.resolveTimeRange
import ikken.core.query.typedValue
import ikken.shared.DashboardDocument
import ikken.shared.FieldError
import ikken.shared.FieldErrors
import ikken.shared.MAX_SHARE_IMAGE_BYTES
import ikken.shared.MAX_SHARE_IMAGE_SIDE
import ikken.shared.VariableValue
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getErrorOrNull
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.onError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonNull
import java.time.ZoneId
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

/** The form of a token: base64url of 32 random bytes, unpadded (ADR 0034 §3). */
private val TOKEN = Regex("[A-Za-z0-9_-]{43}")

/**
 * Panel snapshots shared by link (ADR 0034, contract 06 §4d). [publicUrl] is the https `IKKEN_PUBLIC_URL` the links
 * start with, without a trailing slash; null when the install has none, and then nothing can be shared. [ttl] is how
 * long a share lasts (`IKKEN_SHARE_TTL_DAYS`).
 */
class ShareService(
    private val store: ShareStore,
    private val dashboards: DashboardStore,
    private val secrets: SecretGenerator,
    private val clock: Clock,
    private val authorizer: Authorizer,
    private val audit: AuditLog,
    private val ttl: Duration,
    private val publicUrl: String?,
) {
    /** Whether links can be made at all: the page disables sharing otherwise. */
    val available: Boolean get() = publicUrl != null

    /**
     * Shares panel [panelId] of [request]'s version of the dashboard: whoever may view the dashboard may share it. Each
     * call makes a new share with a token of its own.
     */
    suspend fun create(actor: User, dashboardId: String, panelId: String, request: ShareRequest): Result<CreatedShare, CoreError> {
        val dashboard = dashboards.findVisible(actor, dashboardId, authorizer).getOrElse { return it }
        if (dashboard.deletedAt != null) return CoreError.Conflict(CoreError.Conflict.Reason.DASHBOARD_DELETED)
        // An older version is open only to whoever may read the history, as `GET …/versions/{n}`.
        if (request.version != dashboard.currentVersion) {
            authorizer.check(actor, Action.EDIT_DASHBOARDS, dashboard.resource).onError { return it }
        }
        val document = dashboards.findVersion(dashboardId, request.version)?.document ?: return CoreError.NotFound
        val tab = document.tabs.firstOrNull { tab -> tab.panels.any { it.id == panelId } } ?: return CoreError.NotFound
        val base = publicUrl ?: return CoreError.Conflict(CoreError.Conflict.Reason.SHARING_NOT_CONFIGURED)

        val image = PngImage.read(request.image)
        (imageErrors(request.image, image) + stateErrors(request, document)).asInvalid()?.let { return it }

        val token = secrets.newSecret()
        val now = clock.now()
        val share = PanelShare(
            tokenHash = sha256(token),
            dashboardId = dashboardId,
            panelId = panelId,
            dashboardVersion = request.version,
            dashboardTitle = document.title,
            panelTitle = tab.panels.first { it.id == panelId }.title,
            state = ShareState(tab.id, request.timeRange, request.filterValues, request.timezone),
            image = image!!,
            createdBy = actor.id,
            createdAt = now,
            expiresAt = now + ttl,
        )
        store.insert(share)
        audit.record("panel_shared", "user" to actor.id, "dashboard" to dashboardId, "panel" to panelId, "version" to request.version)
        return CreatedShare("$base/s/$token", share.expiresAt)
    }

    /** The share of [token], for anyone who holds it; an unknown, malformed or expired token is [CoreError.NotFound]. */
    suspend fun find(token: String): Result<PanelShare, CoreError> {
        if (!TOKEN.matches(token)) return CoreError.NotFound
        val share = store.findByHash(sha256(token)) ?: return CoreError.NotFound
        return if (share.expiresAt <= clock.now()) CoreError.NotFound else share
    }

    /** Deletes the expired shares; returns how many. */
    suspend fun deleteExpired(): Int = store.deleteExpired(clock.now())

    /** Every [every], until [scope] ends: [deleteExpired]. A failure is told to [log] and the next round tries again. */
    fun startCleanup(scope: CoroutineScope, every: Duration = 1.hours, log: (String) -> Unit): Job = scope.launch {
        while (isActive) {
            try {
                deleteExpired()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Deleting expired panel shares failed: ${e.message}")
            }
            delay(every)
        }
    }

    private fun imageErrors(bytes: ByteArray, image: PngImage?): List<FieldError> = when {
        bytes.size > MAX_SHARE_IMAGE_BYTES -> listOf(FieldErrors.imageTooLarge("image", MAX_SHARE_IMAGE_BYTES))
        image == null -> listOf(FieldErrors.invalidImage("image"))
        else -> listOfNotNull(
            FieldErrors.outOfRange("image.width", 1, MAX_SHARE_IMAGE_SIDE).takeIf { image.width > MAX_SHARE_IMAGE_SIDE },
            FieldErrors.outOfRange("image.height", 1, MAX_SHARE_IMAGE_SIDE).takeIf { image.height > MAX_SHARE_IMAGE_SIDE },
        )
    }

    /**
     * The view is checked as for a panel query (contract 06 §4): it may name only the version's filters, each with a
     * value of the filter's type — the link's query string writes them back as the page reads them.
     */
    private fun stateErrors(request: ShareRequest, document: DashboardDocument): List<FieldError> {
        val zone = request.timezone.takeIf { it in ZoneId.getAvailableZoneIds() }?.let(ZoneId::of)
            ?: return listOf(FieldErrors.invalidTimezone("timezone"))
        // Only the errors are read, and they do not depend on the step.
        val range = resolveTimeRange(request.timeRange, clock.now(), zone, DEFAULT_CACHE_TTL).getErrorOrNull()
        val filters = document.filters.associateBy { it.name }
        return (range as? CoreError.Invalid)?.errors.orEmpty() + request.filterValues.mapNotNull { (name, value) ->
            val path = "filter_values.$name"
            val filter = filters[name] ?: return@mapNotNull FieldErrors.unknownVariable(path, name)
            val wrong = value !is JsonNull && VariableValue(name, filter.type, filter.multi, value).typedValue() == null
            FieldErrors.wrongVariableType(path, filter.type, filter.multi).takeIf { wrong }
        }
    }
}
