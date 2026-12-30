package ikken.server

import ikken.core.ServerInfoService
import ikken.core.auth.ApiToken
import ikken.core.auth.CoreError
import ikken.core.auth.CreatedToken
import ikken.core.auth.StartedSession
import ikken.core.auth.User
import ikken.shared.QueryKind
import ikken.shared.ChangePasswordRequest
import ikken.shared.CreateTokenRequest
import ikken.shared.CreateUserRequest
import ikken.shared.CreatedTokenResponse
import ikken.shared.ExploreCancelRequest
import ikken.shared.ExploreQueryRequest
import ikken.shared.ExploreQueryResponse
import ikken.shared.ExploreVariablesRequest
import ikken.shared.ExploreVariablesResponse
import ikken.shared.LogSourceOfQueryRequest
import ikken.shared.LogSourceOfQueryResponse
import ikken.shared.LoginRequest
import ikken.shared.MeResponse
import ikken.shared.Preferences
import ikken.shared.ResetPasswordRequest
import ikken.shared.SetupRequest
import ikken.shared.SetupStatus
import ikken.shared.TokenDto
import ikken.shared.UpdateUserRequest
import ikken.shared.UserDto
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.fold

/** Routes of contract 06. Handlers authenticate, decode, call `core` and map the result; nothing else. */
internal fun Route.apiRoutes(serverInfo: ServerInfoService, services: Services, config: Config) {
    val guard = ApiGuard(services.setup, services.auth, config)

    /** Runs [handler] with the authenticated user, unless the guard already refused the call. */
    fun authenticated(handler: suspend RoutingContext.(User) -> Unit): suspend RoutingContext.() -> Unit = {
        guard.authenticate(call)?.let { handler(it) }
    }

    suspend fun ApplicationCall.respondLoggedIn(session: StartedSession) {
        guard.setSessionCookie(this, session)
        respond(session.user.toMe(services.users.linkedUserIds()))
    }

    get("/setup") { call.respond(SetupStatus(services.setup.isRequired())) }
    post("/setup") {
        if (!guard.allowSetup(call)) return@post
        val request = call.receive<SetupRequest>()
        services.setup.createFirstAdmin(request.email, request.displayName, request.password).fold(
            { admin -> call.respondLoggedIn(services.auth.startSession(admin)) },
            { call.respondError(it) },
        )
    }

    // The version tells an anonymous caller which known vulnerabilities apply: only the product name for them.
    get("/info") {
        if (!guard.allowAnonymous(call)) return@get
        if (guard.userOrNull(call) != null) call.respond(serverInfo.info()) else call.respond(serverInfo.productInfo())
    }

    post("/auth/login") {
        if (!guard.allowAnonymous(call)) return@post
        val request = call.receive<LoginRequest>()
        services.auth.login(request.email, request.password, call.clientAddress(config))
            .fold({ call.respondLoggedIn(it) }, { call.respondError(it) })
    }
    post("/auth/logout") {
        if (!guard.allowAnonymous(call)) return@post
        guard.sessionId(call)?.let { services.auth.logout(it) }
        guard.clearSessionCookie(call)
        call.respond(HttpStatusCode.NoContent)
    }
    services.oidc?.let { oidcRoutes(it, guard, config) }

    route("/me") {
        get(authenticated { user -> call.respond(user.toMe(services.users.linkedUserIds())) })
        post("/password", authenticated { user ->
            val request = call.receive<ChangePasswordRequest>()
            call.respondNoContent(services.account.changePassword(user, request.currentPassword, request.newPassword))
        })
        put("/preferences", authenticated { user ->
            val linked = services.users.linkedUserIds()
            call.respondResult(services.account.updatePreferences(user, call.receive<Preferences>())) { it.toMe(linked) }
        })
        get("/tokens", authenticated { user ->
            call.respondResult(services.account.listTokens(user)) { tokens -> tokens.map { it.toDto() } }
        })
        post("/tokens", authenticated { user ->
            val request = call.receive<CreateTokenRequest>()
            call.respondResult(services.account.createToken(user, request.name, request.expiresAt), HttpStatusCode.Created) {
                it.toDto()
            }
        })
        delete("/tokens/{tokenId}", authenticated { user ->
            call.respondNoContent(services.account.revokeToken(user, call.pathParameter("tokenId")))
        })
    }

    route("/users") {
        get(authenticated { admin ->
            val linked = services.users.linkedUserIds()
            call.respondResult(services.users.list(admin)) { users -> users.map { it.toDto(linked) } }
        })
        post(authenticated { admin ->
            val request = call.receive<CreateUserRequest>()
            val created = services.users.create(admin, request.email, request.displayName, request.password, request.role)
            call.respondResult(created, HttpStatusCode.Created) { it.toDto(emptySet()) }
        })
        route("/{userId}") {
            get(authenticated { admin ->
                val linked = services.users.linkedUserIds()
                call.respondResult(services.users.get(admin, call.pathParameter("userId"))) { it.toDto(linked) }
            })
            put(authenticated { admin ->
                val request = call.receive<UpdateUserRequest>()
                val updated = services.users.update(
                    admin, call.pathParameter("userId"), request.displayName, request.role, request.disabled,
                )
                val linked = services.users.linkedUserIds()
                call.respondResult(updated) { it.toDto(linked) }
            })
            post("/password", authenticated { admin ->
                val request = call.receive<ResetPasswordRequest>()
                call.respondNoContent(services.users.resetPassword(admin, call.pathParameter("userId"), request.password))
            })
            get("/tokens", authenticated { admin ->
                call.respondResult(services.users.listTokens(admin, call.pathParameter("userId"))) { tokens ->
                    tokens.map { it.toDto() }
                }
            })
            delete("/tokens/{tokenId}", authenticated { admin ->
                call.respondNoContent(
                    services.users.revokeToken(admin, call.pathParameter("userId"), call.pathParameter("tokenId"))
                )
            })
            post("/logout-everywhere", authenticated { admin ->
                call.respondNoContent(services.users.logoutEverywhere(admin, call.pathParameter("userId")))
            })
        }
    }

    connectionRoutes(services.connections, services.queries, ::authenticated)
    folderRoutes(services.folders, ::authenticated)
    dashboardRoutes(services.dashboards, services.panels, ::authenticated)
    panelShareApiRoutes(services.shares, ::authenticated)
    savedQueryRoutes(services.savedQueries, ::authenticated)
    sourceRoutes(services.sources, ::authenticated)
    alertRoutes(services.alerts, ::authenticated)
    logRoutes(services.logs, ::authenticated)
    aiRoutes(services.ai, ::authenticated)
    mailRoutes(services.mail, ::authenticated)
    invitationRoutes(services.invitations, config, ::authenticated, guard::allowAnonymous) { respondLoggedIn(it) }
    chatRoutes(services.chat, ::authenticated)
    services.oauth?.let { oauthApiRoutes(it, ::authenticated) }
    post("/explore/query", cancelledWithClient(authenticated { user ->
        val request = call.receive<ExploreQueryRequest>()
        val result = services.queries.runAdHocOver(
            user, request.connectionId, request.sql, request.variables, request.timeRange, request.timezone, request.runId,
            QueryKind.EXPLORE, request.maxPoints,
        )
        call.respondResult(result) { ExploreQueryResponse(it.result, it.from, it.to, it.usesTimeRange) }
    }))
    post("/explore/cancel", authenticated { user ->
        call.respondNoContent(services.queries.cancelAdHoc(user, call.receive<ExploreCancelRequest>().runId))
    })
    exploreLiveRoute(services.exploreTabs, guard, config)
    post("/explore/variables", authenticated { user ->
        val request = call.receive<ExploreVariablesRequest>()
        call.respondResult(services.queries.placeholders(user, request.connectionId, request.sql)) { ExploreVariablesResponse(it) }
    })
    // Which log source a result's rows are of, so that one of them can be opened whole (contract 08 §3e).
    post("/explore/log-source", authenticated { user ->
        val request = call.receive<LogSourceOfQueryRequest>()
        call.respondResult(services.logs.sourceOfQuery(user, request)) { found ->
            LogSourceOfQueryResponse(
                sourceId = found?.source?.id,
                table = found?.source?.let { "${it.schema}.${it.table}" },
                missingKeyColumns = found?.missingKeyColumns.orEmpty(),
            )
        }
    })

    // Unknown API paths must not fall through to the SPA fallback.
    route("{...}") {
        handle { if (guard.allowAnonymous(call)) call.respondError(CoreError.NotFound) }
    }
}

internal fun ApplicationCall.pathParameter(name: String): String = parameters[name]!!

/** Client address of contract 06 §1: what login and invitation throttling are keyed by. */
internal fun ApplicationCall.clientAddress(config: Config): String = config.trustedProxies.clientAddress(
    peer = request.local.remoteAddress,
    forwardedFor = request.headers.getAll(HttpHeaders.XForwardedFor).orEmpty(),
)

internal suspend inline fun <T, reified R : Any> ApplicationCall.respondResult(
    result: Result<T, CoreError>,
    status: HttpStatusCode = HttpStatusCode.OK,
    toBody: (T) -> R,
) = result.fold({ respond(status, toBody(it)) }, { respondError(it) })

internal suspend fun ApplicationCall.respondNoContent(result: Result<Unit, CoreError>) =
    result.fold({ respond(HttpStatusCode.NoContent) }, { respondError(it) })

/** [linked]: the users linked to an account of the identity provider. */
private fun User.toDto(linked: Set<String>) =
    UserDto(id, email, displayName, role, disabled, createdAt, updatedAt, hasPassword = passwordHash != null, ssoLinked = id in linked)

private fun User.toMe(linked: Set<String>) = MeResponse(toDto(linked), preferences)

private fun ApiToken.toDto() = TokenDto(id, name, prefix, createdAt, lastUsedAt, expiresAt)

private fun CreatedToken.toDto() = CreatedTokenResponse(clearToken, token.toDto())
