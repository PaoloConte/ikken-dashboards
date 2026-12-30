package ikken.core.connection

import ikken.core.alert.AlertStore
import ikken.shared.CONNECTION_SLUG_PATTERN
import ikken.shared.FieldErrors
import ikken.shared.MAX_CONCURRENT_QUERIES_LIMIT
import ikken.shared.MAX_KNOWLEDGE_LENGTH
import ikken.shared.MAX_QUERY_TIMEOUT_SECONDS
import ikken.shared.MAX_SLUG_LENGTH
import ikken.shared.connectionSlug
import ikken.shared.isConnectionSlug
import ikken.core.auth.Action
import ikken.core.auth.AuditLog
import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.Resource
import ikken.core.auth.User
import ikken.core.auth.UserStore
import ikken.core.auth.lengthErrors
import ikken.core.auth.nameErrors
import ikken.core.dashboard.DashboardStore
import ikken.core.datasource.DataSourceFactory
import ikken.core.datasource.Secret
import ikken.core.savedquery.SavedQueryStore
import ikken.core.source.SourceStore
import ikken.shared.ConnectionReport
import ikken.shared.ConnectionSettings
import ikken.shared.QueryKind
import ikken.shared.QueryLimit
import ikken.shared.key
import ikken.shared.TlsVerify
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import io.paoloconte.itsok.isOk
import io.paoloconte.itsok.onError
import java.util.UUID
import kotlin.time.Clock

/** Connection administration. Saving tests the connection and keeps the warnings of its report with the connection. */
class ConnectionService(
    private val store: ConnectionStore,
    private val dashboards: DashboardStore,
    private val savedQueries: SavedQueryStore,
    private val sources: SourceStore,
    private val alerts: AlertStore,
    private val users: UserStore,
    private val registry: DataSourceRegistry,
    private val cipher: SecretCipher,
    private val clock: Clock,
    private val authorizer: Authorizer,
    private val audit: AuditLog,
) {
    suspend fun list(actor: User): Result<List<VisibleConnection>, CoreError> {
        authorizer.check(actor, Action.LIST_CONNECTIONS, Resource.System).onError { return it }
        val detailed = authorizer.check(actor, Action.MANAGE_CONNECTIONS, Resource.System).isOk()
        return Ok(store.list().map { VisibleConnection(it.id, it.name, it.slug, it.type, details = it.takeIf { detailed }) })
    }

    suspend fun types(actor: User): Result<List<DataSourceFactory>, CoreError> {
        authorizer.check(actor, Action.MANAGE_CONNECTIONS, Resource.System).onError { return it }
        return Ok(registry.factories())
    }

    /** A null [password] tests with the stored one of [connectionId], on the server it was entered for ([storedSecret]). */
    suspend fun test(
        actor: User,
        type: String,
        settings: ConnectionSettings,
        password: String?,
        connectionId: String?,
    ): Result<ConnectionReport, CoreError> {
        authorizer.check(actor, Action.MANAGE_CONNECTIONS, Resource.System).onError { return it }
        val factory = validated(type, settings).getOrElse { return it }
        val secret = when {
            password != null -> Secret(password)
            connectionId != null -> storedSecret(store.findById(connectionId) ?: return CoreError.NotFound, type, settings).getOrElse { return it }
            else -> return PASSWORD_REQUIRED
        }
        return report(factory, settings, secret)
    }

    /** A null or blank [slug] is made from the type and the name (ADR 0024). */
    suspend fun create(
        actor: User,
        name: String,
        type: String,
        settings: ConnectionSettings,
        password: String?,
        knowledge: String? = null,
        slug: String? = null,
        limits: Map<QueryKind, QueryLimit> = emptyMap(),
    ): Result<Connection, CoreError> {
        authorizer.check(actor, Action.MANAGE_CONNECTIONS, Resource.System).onError { return it }
        val factory = validated(type, settings, name, knowledge, slug, limits).getOrElse { return it }
        val secret = Secret(password ?: return PASSWORD_REQUIRED)
        val report = report(factory, settings, secret).getOrElse { return it }

        val now = clock.now()
        val connection = Connection(
            id = UUID.randomUUID().toString(),
            name = name.trim(),
            slug = slug?.takeIf { it.isNotBlank() } ?: connectionSlug(type, name, taken()),
            type = type,
            settings = settings,
            encryptedSecret = cipher.encrypt(secret),
            readOnlyUserSql = report.readOnlyUserSql,
            guardLimitsSql = report.guardLimitsSql,
            createdAt = now,
            updatedAt = now,
            knowledge = knowledge?.takeIf { it.isNotBlank() },
            limits = limits.withoutEmpty(),
        )
        store.insert(connection).let { if (it != ConnectionSaved.OK) return conflict(it) }
        audit.record(
            "connection_created",
            "actor_id" to actor.id,
            "connection_id" to connection.id,
            "slug" to connection.slug,
            "type" to type,
        )
        recordWriteCapableUser(actor, connection)
        return connection
    }

    /**
     * A null [password] keeps the stored one, on the server it was entered for ([storedSecret]); a null or blank [knowledge] removes it; a null or blank [slug] keeps
     * the stored one, which never follows the name (ADR 0024); [limits] are replaced. The type of a connection
     * cannot change.
     */
    suspend fun update(
        actor: User,
        connectionId: String,
        name: String,
        type: String,
        settings: ConnectionSettings,
        password: String?,
        knowledge: String? = null,
        slug: String? = null,
        limits: Map<QueryKind, QueryLimit> = emptyMap(),
    ): Result<Connection, CoreError> {
        authorizer.check(actor, Action.MANAGE_CONNECTIONS, Resource.System).onError { return it }
        val current = store.findById(connectionId) ?: return CoreError.NotFound
        if (type != current.type) return TYPE_IMMUTABLE
        val factory = validated(type, settings, name, knowledge, slug, limits).getOrElse { return it }
        val secret = password?.let(::Secret) ?: storedSecret(current, type, settings).getOrElse { return it }
        val report = report(factory, settings, secret).getOrElse { return it }

        val newEncryptedSecret = password?.let { cipher.encrypt(secret) }
        val updated = current.copy(
            name = name.trim(),
            slug = slug?.takeIf { it.isNotBlank() } ?: current.slug,
            settings = settings,
            encryptedSecret = newEncryptedSecret ?: current.encryptedSecret,
            readOnlyUserSql = report.readOnlyUserSql,
            guardLimitsSql = report.guardLimitsSql,
            updatedAt = clock.now(),
            knowledge = knowledge?.takeIf { it.isNotBlank() },
            limits = limits.withoutEmpty(),
        )
        val saved = store.update(
            connectionId,
            updated.name,
            updated.slug,
            settings,
            newEncryptedSecret,
            warnings = updated,
            updated.knowledge,
            updated.limits,
            updated.updatedAt,
        )
        if (saved != ConnectionSaved.OK) return conflict(saved)
        registry.close(connectionId)
        audit.record(
            "connection_updated",
            "actor_id" to actor.id,
            "connection_id" to connectionId,
            // The slug is part of the documents that name this connection, so a change of it is worth the log.
            *(if (updated.slug != current.slug) arrayOf("old_slug" to current.slug, "slug" to updated.slug) else emptyArray()),
        )
        recordWriteCapableUser(actor, updated)
        return updated
    }

    /**
     * The dashboards whose current version queries the connection, how many saved queries each owner has, and the
     * log sources that name it: what deleting it, or changing its slug, would leave without a connection
     * (contract 01 §2).
     */
    suspend fun usage(actor: User, connectionId: String): Result<ConnectionUsage, CoreError> {
        authorizer.check(actor, Action.MANAGE_CONNECTIONS, Resource.System).onError { return it }
        val connection = store.findById(connectionId) ?: return CoreError.NotFound
        // A document names the connection by its id or by its slug (ADR 0024); either way it uses it.
        val names = setOf(connection.id, connection.slug)
        val inDashboards = dashboards.listCurrentVersions().filter { it.version.document.connectionIds.any { id -> id in names } }
        val inSavedQueries = savedQueries.countByOwner(names)
            .map { (ownerId, count) -> CoreError.SavedQueryUse(users.findById(ownerId)!!.displayName, count) }
            .sortedBy { it.ownerName }
        return Ok(ConnectionUsage(inDashboards.map { it.dashboard }, inSavedQueries, sources.listByConnection(names), alerts.listConditionsByConnection(names)))
    }

    /**
     * Without [confirm] a connection that current dashboard versions, saved queries, log sources or alert conditions
     * use is not deleted: the error lists them (contract 09 Q15). Their panels and runs answer `connection_not_found` afterwards (contract 01 §2).
     */
    suspend fun delete(actor: User, connectionId: String, confirm: Boolean): Result<Unit, CoreError> {
        authorizer.check(actor, Action.MANAGE_CONNECTIONS, Resource.System).onError { return it }
        store.findById(connectionId) ?: return CoreError.NotFound
        if (!confirm) {
            val used = usage(actor, connectionId).getOrElse { return it }
            if (!used.isEmpty) return CoreError.ConnectionInUse(used.dashboards, used.savedQueries, used.sources, used.conditions)
        }
        if (!store.delete(connectionId)) return CoreError.NotFound
        registry.close(connectionId)
        audit.record("connection_deleted", "actor_id" to actor.id, "connection_id" to connectionId)
        return Ok
    }

    private fun recordWriteCapableUser(actor: User, saved: Connection) {
        if (saved.readOnlyUserSql == null) return
        audit.record("connection_saved_with_write_capable_user", "actor_id" to actor.id, "connection_id" to saved.id)
    }

    /**
     * The stored secret of [connection], for a datasource of [type] opened with [settings]. It goes nowhere but where
     * it was entered for, as the AI key and the mail password: another type, host, port, user or TLS setting asks for
     * the password again, or whoever may edit a connection could have its secret sent to a server of their own and
     * read it there (security audit, 2026-11-20).
     */
    private fun storedSecret(connection: Connection, type: String, settings: ConnectionSettings): Result<Secret, CoreError> {
        val sameServer = type == connection.type && settings.host.trim().equals(connection.settings.host.trim(), ignoreCase = true) &&
            settings.port == connection.settings.port && settings.username == connection.settings.username &&
            settings.tls == connection.settings.tls
        if (!sameServer) return PASSWORD_REQUIRED
        return cipher.decrypt(connection.encryptedSecret)?.let { Ok(it) } ?: DataSourceRegistry.UNDECRYPTABLE_SECRET
    }

    /** Tests the given settings on a datasource of their own, closed afterwards. */
    private suspend fun report(factory: DataSourceFactory, settings: ConnectionSettings, secret: Secret) =
        factory.open(settings, secret).use { it.test() }

    /** Every id and slug in use, what a new slug must differ from (ADR 0024). */
    private suspend fun taken(): Set<String> = store.list().flatMapTo(mutableSetOf()) { listOf(it.id, it.slug) }

    /** The name is the form's own conflict; a slug is a field the admin typed, so its answer sits on the field. */
    private fun conflict(saved: ConnectionSaved) = when (saved) {
        ConnectionSaved.NAME_TAKEN -> NAME_TAKEN
        else -> SLUG_TAKEN
    }

    /** The factory of [type] when the input is valid. [name] and [slug] are checked only when given. */
    private fun validated(
        type: String,
        settings: ConnectionSettings,
        name: String? = null,
        knowledge: String? = null,
        slug: String? = null,
        limits: Map<QueryKind, QueryLimit> = emptyMap(),
    ): Result<DataSourceFactory, CoreError> {
        val factory = registry.factory(type)
        val slugErrors = when {
            slug.isNullOrBlank() || isConnectionSlug(slug) -> emptyList()
            slug.length > MAX_SLUG_LENGTH -> listOf(FieldErrors.tooLong("slug", MAX_SLUG_LENGTH))
            else -> listOf(FieldErrors.invalidId("slug", CONNECTION_SLUG_PATTERN))
        }
        val limitErrors = limits.flatMap { (kind, limit) ->
            listOfNotNull(
                FieldErrors.outOfRange("limits.${kind.key}.timeout_seconds", 1, MAX_QUERY_TIMEOUT_SECONDS)
                    .takeIf { limit.timeoutSeconds?.let { it !in 1..MAX_QUERY_TIMEOUT_SECONDS } == true },
                FieldErrors.outOfRange("limits.${kind.key}.row_limit", 1, kind.maxRowLimit)
                    .takeIf { limit.rowLimit?.let { it !in 1..kind.maxRowLimit } == true },
            )
        }
        val concurrencyErrors = listOfNotNull(
            FieldErrors.outOfRange("settings.max_concurrent_queries", 1, MAX_CONCURRENT_QUERIES_LIMIT)
                .takeIf { settings.maxConcurrentQueries !in 1..MAX_CONCURRENT_QUERIES_LIMIT },
        )
        val endpointErrors = if (factory?.settingsSchema()?.usesEndpoint == false) emptyList() else listOfNotNull(
            FieldErrors.blank("settings.host").takeIf { settings.host.isBlank() },
            FieldErrors.outOfRange("settings.port", 1, 65535).takeIf { settings.port !in 1..65535 },
            FieldErrors.blank("settings.database").takeIf { settings.database.isBlank() },
            FieldErrors.blank("settings.username").takeIf { settings.username.isBlank() },
            FieldErrors.requiredWhen("settings.tls.ca_certificate", "settings.tls.verify", "custom_ca").takeIf {
                settings.tls.verify == TlsVerify.CUSTOM_CA && settings.tls.caCertificate.isNullOrBlank()
            },
        )
        val errors = name?.let { nameErrors("name", it) }.orEmpty() + lengthErrors("knowledge", knowledge, MAX_KNOWLEDGE_LENGTH) + slugErrors + limitErrors + concurrencyErrors + listOfNotNull(
            FieldErrors.unsupportedType("type").takeIf { factory == null },
        ) + endpointErrors
        return if (factory == null || errors.isNotEmpty()) CoreError.Invalid(errors) else Ok(factory)
    }

    /** A kind that sets nothing is not kept: it has the built-in guards either way. */
    private fun Map<QueryKind, QueryLimit>.withoutEmpty() = filterValues { !it.isEmpty }

    private companion object {
        val TYPE_IMMUTABLE = CoreError.Invalid(listOf(FieldErrors.immutable("type")))
        val PASSWORD_REQUIRED = CoreError.Invalid(listOf(FieldErrors.required("password")))
        val NAME_TAKEN = CoreError.Conflict(CoreError.Conflict.Reason.CONNECTION_NAME_TAKEN)
        val SLUG_TAKEN = CoreError.Invalid(listOf(FieldErrors.taken("slug")))
    }
}
