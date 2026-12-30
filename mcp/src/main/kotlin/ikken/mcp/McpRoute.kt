package ikken.mcp

import ikken.core.auth.CoreError
import ikken.core.auth.McpCaller
import ikken.shared.ApiError
import ikken.shared.ApiErrorResponse
import ikken.shared.ErrorKind
import ikken.shared.MAX_REQUEST_BODY_BYTES
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.header
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.server.StreamableHttpServerTransport
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.McpJson
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import io.paoloconte.itsok.getOrElse
import kotlinx.serialization.json.Json

private const val BEARER = "Bearer "
private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "[::1]")

/** `host [":" port]` of a `Host` header (RFC 9110 §7.2); the serialized `Origin` of a page is a scheme in front of the same. */
private val HOST_AND_PORT = Regex("""(\[[0-9A-Fa-f:.]+]|[^\s:/@?#\[\]]+)(?::\d*)?""")

/** Stateless JSON answers; a larger body is answered `413` with a JSON-RPC error. */
private val TRANSPORT = StreamableHttpServerTransport.Configuration(enableJsonResponse = true, maxRequestBodySize = MAX_REQUEST_BODY_BYTES.toLong())

private const val INSTRUCTIONS =
    "Ikken is a dashboards platform: dashboards are JSON documents whose panels run SQL on the configured database connections. " +
        "Before creating or changing a dashboard, call get_authoring_guide once: it returns the document schema and the rules for SQL variables, " +
        "filters, time bucketing and the grid, which are specific to Ikken. Read get_domain_knowledge for what the admins wrote about the data. Then discover the data (list_connections, list_schemas, list_tables, " +
        "describe_table, run_query), create or change the dashboard, and verify it with render_dashboard. To show the user a query as a chart, " +
        "show_in_explore runs it in an Explore page they have open; when they have several open, ask the user which one to use. A failed tool call returns JSON with " +
        "`kind`, `message` and `details`: follow the message."

/**
 * `POST /mcp` of contract 05 §1: MCP Streamable HTTP, stateless, JSON responses. Hand-written because the SDK offers
 * Streamable HTTP only as `Application` extensions, which cannot sit behind our authentication, and because tool
 * handlers receive no request data: each authenticated request gets its own SDK [Server], whose tool handlers capture
 * the caller.
 *
 * [publicHost] is the host of `IKKEN_PUBLIC_URL`, see [refusedAddress]. [publicUrl] prefixes the dashboard addresses the
 * tools return. [resourceMetadataUrl], set when OAuth is on (ADR 0020), tells a client without a valid token where the
 * protected resource metadata is (RFC 9728 §5.1).
 */
fun Route.mcpRoute(
    services: McpServices,
    serverVersion: String,
    publicUrl: String?,
    publicHost: String?,
    resourceMetadataUrl: String? = null,
) {
    val tools = Tools(services, AuthoringGuideText.guide(services.queries.cacheTtl), publicUrl).all
    val runner = ToolRunner(services.audit, ConcurrencyCap())

    fun serverFor(caller: McpCaller) = Server(
        Implementation(name = "ikken", version = serverVersion),
        ServerOptions(ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = false))),
        INSTRUCTIONS,
    ) {
        tools.forEach { tool -> addTool(tool.definition) { request -> runner.call(tool, caller, request.params.arguments) } }
    }

    route("/mcp") {
        // The transport answers through ContentNegotiation and needs the SDK's JSON settings (no explicit nulls).
        install(ContentNegotiation) { json(McpJson) }

        post {
            call.refusedAddress(publicHost?.lowercase())?.let { return@post call.respondError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN, it) }
            val caller = call.authenticate(services, resourceMetadataUrl) ?: return@post
            val transport = StreamableHttpServerTransport(TRANSPORT)
                .also { it.setSessionIdGenerator(null) }
            val session = serverFor(caller).createSession(transport)
            try {
                transport.handleRequest(null, call)
            } finally {
                session.close()
            }
        }
        // Stateless: there is no stream to open and no session to end. Without these the web app's page would answer.
        get { call.methodNotAllowed() }
        delete { call.methodNotAllowed() }
    }
}

/**
 * Why the request's `Host` or `Origin` is refused, null when they pass. Only a bearer token authenticates here, never
 * a cookie, so a page that reaches the server under a name of its own (DNS rebinding) has nothing a browser would add
 * for it. With [publicHost] the `Host` must still be it or a loopback name; without, any name is taken, because the
 * names a local-network install is reached by are not known. An `Origin` — only browsers send one, and the MCP
 * specification wants it validated — must be the public host, the request's own `Host` or a loopback name. Host names
 * are compared without port and scheme, as the SDK's `DnsRebindingProtection` does, which cannot express the second mode.
 */
private fun ApplicationCall.refusedAddress(publicHost: String?): String? {
    val host = request.header(HttpHeaders.Host)?.let(::hostName) ?: return "Invalid Host header"
    if (publicHost != null && host != publicHost && host !in LOOPBACK_HOSTS) return "Invalid Host: $host"
    val origin = request.header(HttpHeaders.Origin) ?: return null
    val originHost = origin.substringAfter("://", missingDelimiterValue = "").let(::hostName)
    return "Invalid Origin: $origin".takeIf { originHost == null || (originHost != (publicHost ?: host) && originHost !in LOOPBACK_HOSTS) }
}

private fun hostName(hostAndPort: String): String? = HOST_AND_PORT.matchEntire(hostAndPort)?.groupValues?.get(1)?.lowercase()

/**
 * The caller of a request with a valid API token, or OAuth access token, of someone who may use MCP; otherwise the
 * call is answered here.
 */
private suspend fun ApplicationCall.authenticate(services: McpServices, resourceMetadataUrl: String?): McpCaller? {
    if (services.setup.isRequired()) {
        respondError(HttpStatusCode.ServiceUnavailable, ErrorKind.SETUP_REQUIRED, "Setup is required")
        return null
    }
    val token = request.header(HttpHeaders.Authorization)?.takeIf { it.startsWith(BEARER, ignoreCase = true) }?.substring(BEARER.length)?.trim()
    val caller = if (token == null) CoreError.Unauthenticated else services.auth.resolveMcpToken(token)
    return caller.getOrElse { error ->
        if (error == CoreError.Forbidden) {
            respondError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN, "The user of this API token may not use MCP")
        } else {
            val challenge = if (resourceMetadataUrl == null) "Bearer" else "Bearer resource_metadata=\"$resourceMetadataUrl\", scope=\"mcp\""
            response.header(HttpHeaders.WWWAuthenticate, challenge)
            respondError(HttpStatusCode.Unauthorized, ErrorKind.UNAUTHORIZED, "A valid API token is required: Authorization: Bearer <token>")
        }
        null
    }
}

private suspend fun ApplicationCall.methodNotAllowed() {
    response.header(HttpHeaders.Allow, HttpMethod.Post.value)
    respondError(HttpStatusCode.MethodNotAllowed, ErrorKind.VALIDATION, "The MCP endpoint is stateless: only POST is supported")
}

/** The error body of contract 06 §5, written without ContentNegotiation. */
private suspend fun ApplicationCall.respondError(status: HttpStatusCode, kind: String, message: String) =
    respondText(Json.encodeToString(ApiErrorResponse.serializer(), ApiErrorResponse(ApiError(kind, message))), ContentType.Application.Json, status)
