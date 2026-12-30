package ikken.server

import ikken.core.ai.AiProviderGateway
import ikken.core.ai.AiService
import ikken.core.alert.AlertScheduler
import ikken.core.alert.ConditionService
import ikken.core.alert.DestinationService
import ikken.core.alert.IssueRowsService
import ikken.core.alert.IssueService
import ikken.core.alert.NotificationSender
import ikken.core.alert.SlackClient
import ikken.core.alert.PolicyService
import ikken.core.auth.AccountService
import ikken.core.auth.AuditLog
import ikken.core.auth.AuthService
import ikken.core.auth.Authorizer
import ikken.core.auth.SetupService
import ikken.core.auth.UserService
import ikken.core.connection.ConnectionService
import ikken.core.connection.DataSourceRegistry
import ikken.core.connection.SecretCipher
import ikken.core.dashboard.DashboardService
import ikken.core.dashboard.DocumentValidator
import ikken.core.dashboard.FolderService
import ikken.core.dashboard.PanelQueryService
import ikken.core.datasource.DataSourceFactory
import ikken.core.invitation.InvitationService
import ikken.core.mail.MailSender
import ikken.core.mail.MailService
import ikken.core.oauth.ClientMetadataFetcher
import ikken.core.oauth.OAuthService
import ikken.core.oidc.OidcIdentityCheck
import ikken.core.oidc.OidcProvider
import ikken.core.oidc.OidcService
import ikken.core.oidc.OidcSettings
import ikken.core.query.QueryService
import ikken.core.savedquery.SavedQueryService
import ikken.core.share.ShareService
import ikken.core.logs.LogSearchService
import ikken.core.source.SourceService
import ikken.mail.smtp.SmtpMailSender
import ikken.mcp.McpAlertServices
import ikken.mcp.McpServices
import ikken.core.explore.ExploreTabs
import ikken.mcp.chat.ChatService
import ikken.mcp.chat.LlmClients
import ikken.store.SqlStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.slf4j.LoggerFactory
import java.nio.file.Files
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

/** Composition root: the only place that knows the concrete implementations (contract 00 §2). */
class Services(
    val setup: SetupService,
    val auth: AuthService,
    val users: UserService,
    val account: AccountService,
    val connections: ConnectionService,
    val queries: QueryService,
    val folders: FolderService,
    val dashboards: DashboardService,
    val panels: PanelQueryService,
    val savedQueries: SavedQueryService,
    val sources: SourceService,
    val logs: LogSearchService,
    val ai: AiService,
    val mail: MailService,
    val invitations: InvitationService,
    val alerts: AlertServices,
    val audit: AuditLog,
    /** The open Explore tabs, in memory (ADR 0029). */
    val exploreTabs: ExploreTabs,
    /** Panels shared by link (ADR 0034); its cleanup is started by `main`, not by the tests that build [Services]. */
    val shares: ShareService,
    /** Null when OAuth is off: no https public URL (ADR 0020). */
    val oauth: OAuthService? = null,
    /** Null when no identity provider is configured (ADR 0035). */
    val oidc: OidcService? = null,
    llmClients: LlmClients = LlmProviders(),
    /** Prefixes the dashboard addresses the chat's tools return, as for `/mcp`. */
    publicUrl: String? = null,
) {
    /** The same instances for `/mcp` as for `/api` (contract 00 §2). */
    val mcp get() = McpServices(
        setup, auth, connections, queries, folders, dashboards, panels, savedQueries, ai, audit,
        McpAlertServices(alerts.destinations, alerts.policies, alerts.conditions, alerts.issues), exploreTabs,
    )

    /** The chat runs the tools of `/mcp` in-process (ADR 0021). */
    val chat = ChatService(mcp, llmClients, publicUrl)

    companion object {
        fun create(
            config: Config,
            cipher: SecretCipher,
            dataSourceFactories: List<DataSourceFactory>,
            clientMetadata: ClientMetadataFetcher = HttpClientMetadataFetcher(MillisecondClock),
            aiProvider: AiProviderGateway = LlmProviders(),
            /** The clients of the chat: those of [aiProvider] unless a test brings its own. */
            llmClients: LlmClients = aiProvider as? LlmClients ?: LlmProviders(),
            mailSender: MailSender = SmtpMailSender(),
            /** A test moves it to let invitations expire. */
            clock: Clock = MillisecondClock,
            /** A test's fake Slack stands in for Slack's API. */
            slack: SlackClient = HttpSlackClient(),
            /** A test's fake stands in for the identity provider of [config]. */
            oidcProvider: OidcProvider? = null,
        ): Services {
            val store = openStore(config)
            val secrets = SecureRandomSecretGenerator()
            val hasher = Argon2PasswordHasher(secrets)
            val authorizer = Authorizer()
            val audit = Slf4jAuditLog()
            val registry = DataSourceRegistry(store.connections, dataSourceFactories, cipher)
            val queries = QueryService(registry, clock, authorizer, audit, CoroutineScope(SupervisorJob() + Dispatchers.Default), config.cacheTtlSeconds.seconds)
            val validator = DocumentValidator(registry)
            val provider = config.oidc?.let { oidcProvider ?: HttpOidcProvider(it, clock) }
            val identityCheck = config.oidc?.let { settings ->
                provider?.let { OidcIdentityCheck(store.oidc, store.sessions, it, cipher, clock, audit, settings.issuer) }
            }
            val oauth = config.oauthIssuer?.let { issuer ->
                OAuthService(
                    store.oauth, store.users, clientMetadata, secrets, clock, authorizer, audit, issuer, resource = "$issuer/mcp", identityCheck,
                )
            }
            val auth = AuthService(store, hasher, secrets, clock, authorizer, audit, oauth, identityCheck)
            val mail = MailService(store.mailSettings, cipher, mailSender, clock, authorizer, audit)
            val invitations = InvitationService(store, mail, auth, hasher, secrets, clock, authorizer, audit)
            val oidc = config.oidc?.let { settings ->
                provider?.let {
                    OidcService(
                        store.oidc, store.users, invitations, it, auth, cipher, secrets, clock, audit,
                        OidcSettings(settings.issuer, settings.displayName, settings.requiredClaim, settings.expectsRefreshToken),
                    )
                }
            }
            val issues = IssueService(store.alerts, clock, authorizer, audit)
            val alertLogger = LoggerFactory.getLogger("ikken.alerts")
            val sender = NotificationSender(store.alerts, store.users, mail, slack, cipher, clock, config.publicUrl?.toString()) { alertLogger.warn(it) }
            return Services(
                setup = SetupService(store.users, hasher, clock, audit),
                auth = auth,
                users = UserService(store, hasher, clock, authorizer, audit, config.oidc?.issuer),
                account = AccountService(store, hasher, secrets, clock, authorizer, audit),
                connections = ConnectionService(
                    store.connections, store.dashboards, store.savedQueries, store.sources, store.alerts, store.users, registry, cipher,
                    clock, authorizer, audit,
                ),
                queries = queries,
                folders = FolderService(store.folders, clock, authorizer),
                dashboards = DashboardService(
                    store.folders, store.dashboards, store.users, validator, clock, authorizer, audit, config.versionRetention,
                ),
                panels = PanelQueryService(store.dashboards, validator, queries, authorizer),
                savedQueries = SavedQueryService(store.savedQueries, registry, clock, authorizer, audit),
                sources = SourceService(store.sources, store.connections, registry, queries, clock, authorizer, audit),
                logs = LogSearchService(store.sources, registry, queries, authorizer, audit),
                ai = AiService(store.aiSettings, store.connections, cipher, aiProvider, clock, authorizer, audit),
                mail = mail,
                invitations = invitations,
                alerts = AlertServices(
                    destinations = DestinationService(store.alerts, store.mailSettings, cipher, sender, clock, authorizer, audit),
                    policies = PolicyService(store.alerts, issues, clock, authorizer, audit),
                    conditions = ConditionService(store.alerts, issues, queries, registry, clock, authorizer, audit),
                    issues = issues,
                    issueRows = IssueRowsService(store.alerts, store.sources, registry, authorizer),
                    scheduler = AlertScheduler(store.alerts, queries, issues, clock) { alertLogger.warn(it) },
                    sender = sender,
                ),
                audit = audit,
                exploreTabs = ExploreTabs(clock, authorizer),
                shares = ShareService(
                    store.shares, store.dashboards, secrets, clock, authorizer, audit, config.shareTtlDays.days, config.shareBaseUrl,
                ),
                oauth = oauth,
                oidc = oidc,
                llmClients = llmClients,
                publicUrl = config.publicUrl?.toString(),
            )
        }
    }
}

/** Contract 09's services; [scheduler] and [sender] are started by `main`, not by the tests that build [Services]. */
class AlertServices(
    val destinations: DestinationService,
    val policies: PolicyService,
    val conditions: ConditionService,
    val issues: IssueService,
    val issueRows: IssueRowsService,
    val scheduler: AlertScheduler,
    val sender: NotificationSender,
)

/** The internal store the settings name: PostgreSQL when `IKKEN_DATABASE_URL` is set, SQLite in the data directory otherwise. */
internal fun openStore(config: Config): SqlStore {
    val logger = LoggerFactory.getLogger("ikken.server")
    config.database?.let { database ->
        logger.info("Internal store: PostgreSQL, {}", database)
        return SqlStore.openPostgres(database.jdbcUrl, database.user, database.password)
    }
    val file = config.dataDir.resolve("ikken.db")
    logger.info("Internal store: SQLite, {}", file.toAbsolutePath())
    Files.createDirectories(config.dataDir)
    return SqlStore.openSqlite(file)
}
