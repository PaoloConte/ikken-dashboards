package ikken.store

import org.jetbrains.exposed.v1.core.Table
import kotlin.time.Instant

// Kept in sync with the Flyway scripts by SqlStoreTest (ADR 0015).

/**
 * UTC epoch milliseconds. Exposed's own `timestamp()` is not used: on SQLite it writes local date-time text in the
 * JVM's default time zone, which is ambiguous around DST changes and breaks when the zone changes (M1 findings).
 */
private fun Table.instant(name: String) = long(name).transform(Instant::fromEpochMilliseconds, Instant::toEpochMilliseconds)

internal object UsersTable : Table("users") {
    val id = text("id")
    val email = text("email").uniqueIndex()
    val displayName = text("display_name")
    val passwordHash = text("password_hash")
    val role = text("role")
    val disabled = bool("disabled")
    val timezone = text("timezone").nullable()
    val theme = text("theme").nullable()
    val language = text("language").nullable()
    val createdAt = instant("created_at")
    val updatedAt = instant("updated_at")
    override val primaryKey = PrimaryKey(id)
}

internal object SessionsTable : Table("sessions") {
    val idHash = text("id_hash")
    val userId = reference("user_id", UsersTable.id).index()
    val createdAt = instant("created_at")
    val lastSeenAt = instant("last_seen_at")
    val expiresAt = instant("expires_at")
    val viaOidc = bool("via_oidc").default(false)
    override val primaryKey = PrimaryKey(idHash)
}

internal object ApiTokensTable : Table("api_tokens") {
    val id = text("id")
    val userId = reference("user_id", UsersTable.id).index()
    val name = text("name")
    val tokenHash = text("token_hash").uniqueIndex()
    val tokenPrefix = text("token_prefix")
    val createdAt = instant("created_at")
    val lastUsedAt = instant("last_used_at").nullable()
    val expiresAt = instant("expires_at").nullable()
    val revokedAt = instant("revoked_at").nullable()
    override val primaryKey = PrimaryKey(id)
}

internal object ConnectionsTable : Table("connections") {
    val id = text("id")
    val name = text("name").uniqueIndex()

    /** How documents may name the connection beside its id (ADR 0024). */
    val slug = text("slug").uniqueIndex()
    val type = text("type")
    val settings = text("settings")
    val secret = text("secret")
    val readOnlyUserSql = text("read_only_user_sql").nullable()
    val guardLimitsSql = text("guard_limits_sql").nullable()
    val createdAt = instant("created_at")
    val updatedAt = instant("updated_at")
    val knowledge = text("knowledge").nullable()

    /** Its own timeouts and row limits by kind of query, as a JSON object (contract 03 §5); NULL = none. */
    val limits = text("limits").nullable()
    override val primaryKey = PrimaryKey(id)
}

/** One row (ADR 0021). */
internal object AiSettingsTable : Table("ai_settings") {
    val id = text("id")
    val provider = text("provider")
    val baseUrl = text("base_url").nullable()
    val apiKey = text("api_key").nullable()
    val model = text("model")
    val fallbackModel = text("fallback_model").nullable()
    val enabled = bool("enabled")
    val knowledge = text("knowledge")
    val updatedAt = instant("updated_at")
    override val primaryKey = PrimaryKey(id)
}

internal object MailSettingsTable : Table("mail_settings") {
    val id = text("id")
    val provider = text("provider")
    val host = text("host")
    val port = integer("port")
    val security = text("security")
    val username = text("username").nullable()
    val password = text("password").nullable()
    val fromAddress = text("from_address")
    val fromName = text("from_name").nullable()
    val enabled = bool("enabled")
    val updatedAt = instant("updated_at")
    override val primaryKey = PrimaryKey(id)
}

internal object InvitationsTable : Table("invitations") {
    val id = text("id")
    val email = text("email").uniqueIndex()
    val displayName = text("display_name")
    val role = text("role")
    val language = text("language")
    val tokenHash = text("token_hash").uniqueIndex()
    val invitedBy = reference("invited_by", UsersTable.id)
    val createdAt = instant("created_at")
    val expiresAt = instant("expires_at")
    val sent = bool("sent")
    override val primaryKey = PrimaryKey(id)
}

internal object FoldersTable : Table("folders") {
    val id = text("id")
    val name = text("name").uniqueIndex()
    val createdAt = instant("created_at")
    override val primaryKey = PrimaryKey(id)
}

internal object DashboardsTable : Table("dashboards") {
    val id = text("id")
    val folderId = reference("folder_id", FoldersTable.id).nullable().index()
    val title = text("title")
    /** The current document's tabs, `[{"id":…,"title":…}]` in its order (V30). */
    val tabs = text("tabs")
    val currentVersion = integer("current_version")
    val createdBy = reference("created_by", UsersTable.id)
    val createdAt = instant("created_at")
    val deletedAt = instant("deleted_at").nullable()
    val deletedBy = reference("deleted_by", UsersTable.id).nullable()
    override val primaryKey = PrimaryKey(id)
}

internal object DashboardVersionsTable : Table("dashboard_versions") {
    val dashboardId = reference("dashboard_id", DashboardsTable.id)
    val version = integer("version")
    val document = text("document")
    val authorId = reference("author_id", UsersTable.id)
    val createdAt = instant("created_at")
    val versionSource = text("source")
    val message = text("message").nullable()
    val restoredFrom = integer("restored_from").nullable()
    override val primaryKey = PrimaryKey(dashboardId, version, name = "pk_dashboard_versions")
}

internal object DashboardViewsTable : Table("dashboard_views") {
    val userId = reference("user_id", UsersTable.id)
    val dashboardId = reference("dashboard_id", DashboardsTable.id)
    val viewedAt = instant("viewed_at")
    override val primaryKey = PrimaryKey(userId, dashboardId, name = "pk_dashboard_views")
}

internal object DashboardFavoritesTable : Table("dashboard_favorites") {
    val userId = reference("user_id", UsersTable.id)
    val dashboardId = reference("dashboard_id", DashboardsTable.id)
    override val primaryKey = PrimaryKey(userId, dashboardId, name = "pk_dashboard_favorites")
}

internal object SavedQueriesTable : Table("saved_queries") {
    val id = text("id")
    val ownerId = reference("owner_id", UsersTable.id)
    val name = text("name")
    val connectionId = text("connection_id")
    val sql = text("sql")
    val variables = text("variables")
    val timeRange = text("time_range")
    val shown = text("shown")
    val tableView = text("table_view")
    val chartView = text("chart_view").nullable()
    val createdAt = instant("created_at")
    val updatedAt = instant("updated_at")
    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(ownerId, name)
    }
}

/** A log table exposed to the logs page (contract 08 §1). */
internal object SourcesTable : Table("sources") {
    val id = text("id")
    val name = text("name").uniqueIndex()

    /** How a search names the source in its address (ADR 0024's rule). */
    val slug = text("slug").uniqueIndex()

    /** A connection id or slug; not a reference, so a deleted connection leaves the source in place. */
    val connection = text("connection").index()
    val dataType = text("data_type")
    val sourceSchema = text("schema_name")
    val sourceTable = text("table_name")
    val timestampColumn = text("timestamp_column")
    val defaultSelect = text("default_select")
    val bodyColumn = text("body_column").nullable()
    val severityColumn = text("severity_column").nullable()
    val serviceColumn = text("service_column").nullable()

    /** A JSON list of column names; null = automatic (contract 08 §3c). */
    val facetColumns = text("facet_columns").nullable()

    /** The source the logs page opens on; at most one row holds it (contract 08 §1). */
    val isDefault = bool("is_default").default(false)
    val createdAt = instant("created_at")
    val updatedAt = instant("updated_at")
    override val primaryKey = PrimaryKey(id)
}

internal object OAuthAuthorizationRequestsTable : Table("oauth_authorization_requests") {
    val id = text("id")
    val clientId = text("client_id")
    val clientName = text("client_name")
    val redirectUri = text("redirect_uri")
    val state = text("state").nullable()
    val codeChallenge = text("code_challenge")
    val resource = text("resource")
    val scope = text("scope")
    val createdAt = instant("created_at")
    val expiresAt = instant("expires_at")
    override val primaryKey = PrimaryKey(id)
}

internal object OAuthCodesTable : Table("oauth_codes") {
    val codeHash = text("code_hash")
    val userId = reference("user_id", UsersTable.id)
    val clientId = text("client_id")
    val clientName = text("client_name")
    val redirectUri = text("redirect_uri")
    val codeChallenge = text("code_challenge")
    val resource = text("resource")
    val scope = text("scope")
    val createdAt = instant("created_at")
    val expiresAt = instant("expires_at")
    val usedGrantId = text("used_grant_id").nullable()
    override val primaryKey = PrimaryKey(codeHash)
}

internal object OAuthGrantsTable : Table("oauth_grants") {
    val id = text("id")
    val userId = reference("user_id", UsersTable.id).index()
    val clientId = text("client_id")
    val clientName = text("client_name")
    val resource = text("resource")
    val scope = text("scope")
    val createdAt = instant("created_at")
    val lastUsedAt = instant("last_used_at").nullable()
    val revokedAt = instant("revoked_at").nullable()
    override val primaryKey = PrimaryKey(id)
}

internal object OAuthTokensTable : Table("oauth_tokens") {
    val tokenHash = text("token_hash")
    val grantId = reference("grant_id", OAuthGrantsTable.id).index()
    val kind = text("kind")
    val createdAt = instant("created_at")
    val expiresAt = instant("expires_at")
    val usedAt = instant("used_at").nullable()
    override val primaryKey = PrimaryKey(tokenHash)
}

// Alerts (contract 09 §1). A policy, a condition or a destination is named by issues, events and notifications as a
// plain column, not a reference: deleting one keeps the history that names it.

/** `settings` is JSON (the recipients, or the Slack channel; and the options); `secret`, the Slack bot token, is encrypted with the master key (ADR 0016). */
internal object AlertDestinationsTable : Table("alert_destinations") {
    val id = text("id")
    val name = text("name").uniqueIndex()
    val kind = text("kind")
    val settings = text("settings")
    val secret = text("secret").nullable()
    val createdAt = instant("created_at")
    val updatedAt = instant("updated_at")
    override val primaryKey = PrimaryKey(id)
}

internal object AlertPoliciesTable : Table("alert_policies") {
    val id = text("id")
    val name = text("name").uniqueIndex()
    val grouping = text("grouping")
    val closeOnRecovery = bool("close_on_recovery")
    val maxAgeSeconds = integer("max_age_seconds").nullable()
    val enabled = bool("enabled")
    val createdAt = instant("created_at")
    val updatedAt = instant("updated_at")
    override val primaryKey = PrimaryKey(id)
}

internal object AlertPolicyDestinationsTable : Table("alert_policy_destinations") {
    val policyId = reference("policy_id", AlertPoliciesTable.id)
    val destinationId = reference("destination_id", AlertDestinationsTable.id).index()

    /** A JSON list of the ids of the destination's options the policy chose; null when none. */
    val chosenOptions = text("options").nullable()
    override val primaryKey = PrimaryKey(policyId, destinationId, name = "pk_alert_policy_destinations")
}

/** `group_columns` is a JSON list. `failing_since` and `failure` are set while its evaluation fails (contract 09 §4). */
internal object AlertConditionsTable : Table("alert_conditions") {
    val id = text("id")
    val policyId = reference("policy_id", AlertPoliciesTable.id).index()
    val name = text("name")
    val enabled = bool("enabled")

    /** A connection id or slug; not a reference, as for saved queries and sources. */
    val connection = text("connection").index()
    val sql = text("sql")
    val timeColumn = text("time_column")
    val valueColumn = text("value_column")
    val groupColumns = text("group_columns")
    val windowSeconds = integer("window_seconds")
    val operator = text("operator")
    val threshold = double("threshold")
    val mode = text("mode")
    val durationSeconds = integer("duration_seconds")
    val noData = text("no_data")
    val intervalSeconds = integer("interval_seconds")
    val delaySeconds = integer("delay_seconds")

    /** `none`, `last_value` or `static`; `gap_fill_value` is the static fill (contract 09 §3). */
    val gapFill = text("gap_fill").default("none")
    val gapFillValue = double("gap_fill_value").nullable()

    /** A sliding window (contract 09 §3): both null, or the lookback in seconds and `sum`, `min` or `max`. */
    val lookbackSeconds = integer("lookback_seconds").nullable()
    val rollup = text("rollup").nullable()
    val description = text("description").nullable()

    /** `critical`, `warning` or `info`. */
    val severity = text("severity").default("warning")
    val lastEvaluatedAt = instant("last_evaluated_at").nullable()
    val evaluatedTo = instant("evaluated_to").nullable()
    val failingSince = instant("failing_since").nullable()
    val failure = text("failure").nullable()
    val createdAt = instant("created_at")
    val updatedAt = instant("updated_at")
    override val primaryKey = PrimaryKey(id)
}

/** Whether each signal of a condition was breaching at its last evaluation: what `no_data: ignore` keeps. */
internal object AlertSignalStatesTable : Table("alert_signal_states") {
    val conditionId = reference("condition_id", AlertConditionsTable.id)

    /** The signal's group values as a JSON object, keys in the order of the condition's group columns. */
    val signalKey = text("signal_key")
    val breaching = bool("breaching")
    val updatedAt = instant("updated_at")

    /** The buckets a `last_value` gap fill carries into the next evaluation, as a JSON object of epoch milliseconds to value. */
    val recentBuckets = text("recent_buckets").nullable()
    override val primaryKey = PrimaryKey(conditionId, signalKey, name = "pk_alert_signal_states")
}

/** At most one open issue per `grouping_key` (contract 09 §4), kept so by the service, in one transaction. */
internal object AlertIssuesTable : Table("alert_issues") {
    val id = text("id")
    val policyId = text("policy_id").index()
    val conditionId = text("condition_id").nullable().index()
    val signalKey = text("signal_key").nullable()
    val groupingKey = text("grouping_key")
    val state = text("state")
    val title = text("title")
    val openedAt = instant("opened_at")
    val closedAt = instant("closed_at").nullable()
    val closeReason = text("close_reason").nullable()
    val closedBy = text("closed_by").nullable()
    override val primaryKey = PrimaryKey(id)

    init {
        index(false, groupingKey, state)
    }
}

/** The signals breaching inside an open issue, with the value and bucket that last breached; null for no data. */
internal object AlertIssueSignalsTable : Table("alert_issue_signals") {
    val issueId = reference("issue_id", AlertIssuesTable.id)
    val conditionId = text("condition_id")
    val signalKey = text("signal_key")
    val lastValue = double("last_value").nullable()
    val lastAt = instant("last_at").nullable()
    override val primaryKey = PrimaryKey(issueId, conditionId, signalKey, name = "pk_alert_issue_signals")
}

/** The timeline; `issue_id` is null for an evaluation failing or recovering, which concerns a condition only. */
internal object AlertIssueEventsTable : Table("alert_issue_events") {
    val id = text("id")
    val issueId = reference("issue_id", AlertIssuesTable.id).nullable().index()
    val policyId = text("policy_id")
    val kind = text("kind")
    val at = instant("at")
    val conditionId = text("condition_id").nullable()
    val signalKey = text("signal_key").nullable()
    val value = double("value").nullable()
    val message = text("message").nullable()

    /** Its order among the events of one decision, which share their time. */
    val position = integer("position").default(0)
    override val primaryKey = PrimaryKey(id)
}

/**
 * One event to send to one destination (contract 09 §5), written `pending` in the transaction of the event. The
 * first Slack row sent for an issue and destination holds the root `ts`; the first email row its `Message-ID`.
 */
internal object AlertNotificationsTable : Table("alert_notifications") {
    val id = text("id")
    val eventId = reference("event_id", AlertIssueEventsTable.id).index()
    val destinationId = text("destination_id")
    val issueId = text("issue_id").nullable()
    val status = text("status").index()
    val attempts = integer("attempts")
    val error = text("error").nullable()
    val slackChannel = text("slack_channel").nullable()
    val slackTs = text("slack_ts").nullable()
    val emailMessageId = text("email_message_id").nullable()
    val createdAt = instant("created_at")
    val sentAt = instant("sent_at").nullable()

    /** Its order among the rows of one decision, which share `created_at`. */
    val position = integer("position").default(0)
    override val primaryKey = PrimaryKey(id)

    init {
        index(false, issueId, destinationId)
    }
}

/** A panel snapshot shared by link (ADR 0034): the whole of it, so that serving it reads no dashboard. */
internal object PanelSharesTable : Table("panel_shares") {
    /** SHA-256 of the token, hex; the token itself is never stored. */
    val tokenHash = text("token_hash")
    val dashboardId = reference("dashboard_id", DashboardsTable.id).index()
    val panelId = text("panel_id")
    val dashboardVersion = integer("dashboard_version")
    val dashboardTitle = text("dashboard_title")
    val panelTitle = text("panel_title").nullable()

    /** The view state as a JSON object: `tab_id`, `time_range`, `filter_values`, `timezone`. */
    val state = text("state")
    val image = binary("image")
    val imageWidth = integer("image_width")
    val imageHeight = integer("image_height")
    val createdBy = reference("created_by", UsersTable.id)
    val createdAt = instant("created_at")
    val expiresAt = instant("expires_at").index()
    override val primaryKey = PrimaryKey(tokenHash)
}

/** An account of an OpenID Connect provider linked to a user (ADR 0035). */
internal object UserIdentitiesTable : Table("user_identities") {
    val issuer = text("issuer")
    val subject = text("subject")
    val userId = reference("user_id", UsersTable.id)
    /** Encrypted with the master key. */
    val refreshToken = text("refresh_token").nullable()
    val lastVerifiedAt = instant("last_verified_at")
    val failingSince = instant("failing_since").nullable()
    val createdAt = instant("created_at")
    override val primaryKey = PrimaryKey(issuer, subject)

    init {
        uniqueIndex(issuer, userId)
    }
}

/** A login on its way through the provider (ADR 0035). */
internal object OidcLoginRequestsTable : Table("oidc_login_requests") {
    val stateHash = text("state_hash")
    val nonce = text("nonce")
    val codeVerifier = text("code_verifier")
    val returnPath = text("return_path").nullable()
    val popup = bool("popup")
    val consentAsked = bool("consent_asked")
    val expiresAt = instant("expires_at").index()
    override val primaryKey = PrimaryKey(stateHash)
}

internal val allTables = arrayOf(
    UserIdentitiesTable, OidcLoginRequestsTable, UsersTable, SessionsTable, ApiTokensTable, ConnectionsTable, FoldersTable, DashboardsTable, DashboardVersionsTable,
    DashboardViewsTable, DashboardFavoritesTable, SavedQueriesTable, OAuthAuthorizationRequestsTable, OAuthCodesTable, OAuthGrantsTable, OAuthTokensTable,
    AiSettingsTable, MailSettingsTable, InvitationsTable, SourcesTable, AlertDestinationsTable, AlertPoliciesTable,
    AlertPolicyDestinationsTable, AlertConditionsTable, AlertSignalStatesTable, AlertIssuesTable, AlertIssueSignalsTable,
    AlertIssueEventsTable, AlertNotificationsTable, PanelSharesTable,
)
