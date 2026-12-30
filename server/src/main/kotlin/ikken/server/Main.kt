package ikken.server

import ikken.core.ServerInfoService
import ikken.core.datasource.DataSourceFactory
import ikken.datasource.bigquery.BigQueryDataSourceFactory
import ikken.datasource.clickhouse.ClickHouseDataSourceFactory
import ikken.datasource.postgres.PostgresDataSourceFactory
import ikken.datasource.render.RenderDataSourceFactory
import ikken.mcp.mcpRoute
import ikken.shared.ChatErrorKind
import ikken.shared.ErrorKind
import ikken.shared.MAX_REQUEST_BODY_BYTES
import ikken.shared.VERSION_HEADER
import ikken.store.SqlStore
import ikken.store.importSqlite
import io.ktor.http.CacheControl
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.CachingOptions
import io.ktor.http.content.OutgoingContent
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.http.content.resolveResource
import io.ktor.server.http.content.singlePageApplication
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.cachingheaders.CachingHeaders
import io.ktor.server.plugins.PayloadTooLargeException
import io.ktor.server.plugins.bodylimit.RequestBodyLimit
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.path
import io.ktor.server.response.cacheControl
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.paoloconte.itsok.fold
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds

/** `ikken-web.<16 hex>.js`: the name `:server:fingerprintWeb` gives the bundle, which changes with its content. */
private val FINGERPRINTED = Regex("""/ikken-web\.[0-9a-f]{16}\.js""")

/** How often the server pings a live Explore tab (contract 06 §4c). */
private val LIVE_PING = 20.seconds

/** A tab's frames are its state and its answers; the SQL it reports is cut to 200 characters. */
private const val LIVE_MAX_FRAME_BYTES = 64L * 1024

/** How long the bundle may be kept, in seconds: its name changes when it does, so nothing has to ask. */
private const val A_YEAR = 365 * 24 * 60 * 60

fun main(args: Array<String>) {
    val env = loadEnvironment()
    val config = Config.fromEnv(env)
    when (args.firstOrNull()) {
        null -> Unit
        IMPORT_SQLITE -> exitProcess(runImportSqlite(config, args.getOrNull(1)?.let(Path::of)))
        else -> {
            System.err.println("Unknown command '${args.first()}'. Commands: $IMPORT_SQLITE [file]")
            exitProcess(2)
        }
    }
    val services = Services.create(config, AesGcmSecretCipher.fromEnv(env), dataSourceFactories)
    // Alert conditions run, and their notifications go out, inside this process, for as long as it runs (ADR 0027 §13).
    val alerting = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    services.alerts.scheduler.start(alerting)
    services.alerts.sender.start(alerting)
    // Expired panel shares are deleted inside this process too (ADR 0034 §5).
    val shareLogger = LoggerFactory.getLogger("ikken.shares")
    services.shares.startCleanup(alerting) { shareLogger.warn(it) }
    embeddedServer(Netty, port = config.port) {
        module(ServerInfoService(readVersion(), config.versionRetention, services.shares.available, services.oidc?.displayName), services, config)
    }.start(wait = true)
}

private const val IMPORT_SQLITE = "import-sqlite"

/**
 * Copies the SQLite store at [file] (by default the one in the data directory) into the empty PostgreSQL database of
 * `IKKEN_DATABASE_URL` (ADR 0026). Returns the exit code.
 */
private fun runImportSqlite(config: Config, file: Path?): Int {
    val database = config.database ?: run {
        System.err.println("$IMPORT_SQLITE copies into the PostgreSQL database of IKKEN_DATABASE_URL, which is not set")
        return 2
    }
    val source = file ?: config.dataDir.resolve("ikken.db")
    return SqlStore.openPostgres(database.jdbcUrl, database.user, database.password).use { target ->
        importSqlite(source, target).fold(
            onSuccess = { copied ->
                println("Copied $source into $database:")
                copied.forEach { (table, rows) -> println("  $table: $rows") }
                0
            },
            onError = { error ->
                System.err.println(error.message)
                1
            },
        )
    }
}

private val dataSourceFactories = listOf<DataSourceFactory>(ClickHouseDataSourceFactory(), PostgresDataSourceFactory(), RenderDataSourceFactory(), BigQueryDataSourceFactory())

private fun readVersion(): String =
    object {}.javaClass.getResource("/ikken-version.txt")!!.readText().trim()

fun Application.module(serverInfo: ServerInfoService, services: Services, config: Config) {
    val logger = LoggerFactory.getLogger("ikken.server")

    // The page is never reused without asking, so a release is picked up at once; the bundle is named after what is
    // in it (`:server:fingerprintWeb`), so it can be kept for a year and never asked about again — a new release is
    // a new name and nothing in front of the server has to be told. Before the name carried the content, both kept
    // the same name at every release and a CDN gave the bundle four hours of its own, handing out the app of the
    // release before to browsers that had never seen it (owner, 2026-09-21 — 0.2.0 answering from `/api/info`
    // under the interface of the release before it).
    //
    // Nothing else is touched: an API answer says what it says, and the other scripts beside the bundle keep their
    // names between releases, so they go on being asked about.
    // Every API answer names the release, so that a page of another one knows to be reloaded (contract 06 §1).
    val version = serverInfo.info().version
    install(
        createApplicationPlugin("VersionHeader") {
            onCall { call -> if (call.request.path().startsWith("/api/")) call.response.header(VERSION_HEADER, version) }
        },
    )

    install(CachingHeaders) {
        options { call, content ->
            when {
                // Only the bundle itself: anything else under its name must not be kept for a year (see the route below).
                FINGERPRINTED.matches(call.request.path()) && content.contentType?.withoutParameters() == ContentType.Text.JavaScript ->
                    CachingOptions(CacheControl.MaxAge(A_YEAR, mustRevalidate = false, visibility = CacheControl.Visibility.Public))
                content.isTheApp() -> CachingOptions(CacheControl.NoCache(null))
                else -> null
            }
        }
    }

    // The live Explore tabs (ADR 0029). The pings keep proxies from closing a socket that has nothing to say, and
    // close one whose browser went away; a tab sends small frames only.
    install(WebSockets) {
        pingPeriodMillis = LIVE_PING.inWholeMilliseconds
        timeoutMillis = (LIVE_PING * 2).inWholeMilliseconds
        maxFrameSize = LIVE_MAX_FRAME_BYTES
    }

    install(StatusPages) {
        exception<PayloadTooLargeException> { call, _ -> call.respondPayloadTooLarge() }
        // Undecodable request bodies. The cause is not echoed (contract 06 §5).
        exception<BadRequestException> { call, cause ->
            // A body without Content-Length meets the limit while it is decoded.
            if (generateSequence<Throwable>(cause) { it.cause }.any { it is PayloadTooLargeException }) call.respondPayloadTooLarge()
            else call.respondError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION, "Malformed request")
        }
        exception<Throwable> { call, cause ->
            logger.error("Unhandled failure on ${call.request.local.method.value} ${call.request.local.uri}", cause)
            call.respondError(HttpStatusCode.InternalServerError, ErrorKind.INTERNAL, "Internal error")
        }
    }
    routing {
        route("/api") {
            // Not application-wide: `/mcp` needs the SDK's JSON settings, and Ktor refuses a second install below an application-wide one.
            install(ContentNegotiation) { json() }
            // `/mcp` has the same limit in its transport: this plugin's failure would reach the SDK as a parse error.
            install(RequestBodyLimit) { bodyLimit { MAX_REQUEST_BODY_BYTES.toLong() } }
            apiRoutes(serverInfo, services, config)
        }
        mcpRoute(services.mcp, serverInfo.info().version, config.publicUrl?.toString(), config.publicUrl?.host, services.oauth?.resourceMetadataUrl())
        oauthRoutes(services.oauth)
        // Panels shared by link (ADR 0034): anonymous, and before the application, which would answer any path.
        sharedPanelRoutes(services.shares, ApiGuard(services.setup, services.auth, config), config.shareBaseUrl)
        // A bundle this release does not have is missing, not the application: during a deploy a page of the next
        // release asked the previous one for its bundle, got the page in its place with a year's caching, and the CDN
        // in front kept that HTML as the script — a blank application for everyone (production, 2026-11-17).
        // Nor is it a 404 with nothing said about caching: the CDN kept that too, and gave browsers four hours of it, for
        // a bundle the next instance had (production, 2026-11-18). A 503 is not cached by default, and `no-store` says so.
        get(FINGERPRINTED) {
            val bundle = call.resolveResource(call.request.path().removePrefix("/"), "static")
            if (bundle == null) {
                call.response.cacheControl(CacheControl.NoStore(null))
                call.respond(HttpStatusCode.ServiceUnavailable)
            } else {
                call.respond(bundle)
            }
        }
        singlePageApplication {
            useResources = true
            filesPath = "static"
            defaultPage = "index.html"
        }
    }
}

/** For the chat the kind says what the page can do about it: the body is the conversation (ADR 0021). */
private suspend fun ApplicationCall.respondPayloadTooLarge() =
    if (request.path().startsWith("/api/chat/")) {
        respondError(
            HttpStatusCode.PayloadTooLarge, ChatErrorKind.CONVERSATION_TOO_LARGE,
            "The conversation is over $MAX_REQUEST_BODY_BYTES bytes: start a new conversation — the current draft or query stays",
        )
    } else {
        respondError(HttpStatusCode.PayloadTooLarge, ErrorKind.PAYLOAD_TOO_LARGE, "The request body is over $MAX_REQUEST_BODY_BYTES bytes")
    }

/**
 * The page, and the scripts beside the bundle that keep their names between releases: what a release replaces, and
 * what a stale copy of keeps somebody on the release before. The bundle itself is matched by its name instead.
 */
private fun OutgoingContent.isTheApp(): Boolean {
    val type = contentType?.withoutParameters()
    return type == ContentType.Text.Html || type == ContentType.Text.JavaScript
}
