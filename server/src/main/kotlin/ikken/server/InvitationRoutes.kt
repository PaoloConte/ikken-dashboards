package ikken.server

import ikken.core.auth.StartedSession
import ikken.core.auth.User
import ikken.core.invitation.InvitationDetails
import ikken.core.invitation.InvitationService
import ikken.core.invitation.IssuedInvitation
import ikken.shared.AcceptInvitationRequest
import ikken.shared.CreateInvitationRequest
import ikken.shared.CreatedInvitationResponse
import ikken.shared.InvitationDto
import ikken.shared.InvitationInfoDto
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.hostWithPortIfSpecified
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import io.ktor.server.request.header
import io.ktor.server.request.receive
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.paoloconte.itsok.fold

/**
 * Invitations (ADR 0023): admins manage them; whoever has the link reads and accepts its invitation without a session,
 * behind [allowAnonymous] and throttled per client address like the login. [respondLoggedIn] answers as a login does.
 */
internal fun Route.invitationRoutes(
    invitations: InvitationService,
    config: Config,
    authenticated: (suspend RoutingContext.(User) -> Unit) -> Handler,
    allowAnonymous: suspend (ApplicationCall) -> Boolean,
    respondLoggedIn: suspend ApplicationCall.(StartedSession) -> Unit,
) {
    route("/invitations") {
        get(authenticated { admin ->
            call.respondResult(invitations.list(admin)) { list -> list.map { it.toDto() } }
        })
        post(authenticated { admin ->
            val request = call.receive<CreateInvitationRequest>()
            val issued = invitations.invite(admin, request.email, request.displayName, request.role, request.language, call.linkBase(config))
            call.respondResult(issued, HttpStatusCode.Created) { it.toDto() }
        })
        post("/{id}/renew", authenticated { admin ->
            call.respondResult(invitations.renew(admin, call.pathParameter("id"), call.linkBase(config))) { it.toDto() }
        })
        delete("/{id}", authenticated { admin ->
            call.respondNoContent(invitations.delete(admin, call.pathParameter("id")))
        })

        get("/accept/{token}") {
            if (!allowAnonymous(call)) return@get
            call.respondResult(invitations.find(call.pathParameter("token"), call.clientAddress(config))) {
                InvitationInfoDto(it.email, it.displayName, it.language)
            }
        }
        post("/accept/{token}") {
            if (!allowAnonymous(call)) return@post
            val request = call.receive<AcceptInvitationRequest>()
            invitations.accept(call.pathParameter("token"), request.password, call.clientAddress(config))
                .fold({ call.respondLoggedIn(it) }, { call.respondError(it) })
        }
    }
}

/**
 * The address of the instance for the link of an invitation: `IKKEN_PUBLIC_URL`, else the origin the admin is using
 * (ADR 0023) — the `Origin` header their browser sends with the request, which is right behind a reverse proxy too;
 * a client that sends none gets the scheme and `Host` of the request as this server sees it.
 */
private fun ApplicationCall.linkBase(config: Config): String {
    config.publicUrl?.let { return it.toString().trimEnd('/') }
    request.header(HttpHeaders.Origin)?.let(::httpOrigin)?.let { return it }
    return with(request.origin) { "$scheme://$serverHost" + if (serverPort == URLProtocol.createOrDefault(scheme).defaultPort) "" else ":$serverPort" }
}

/** [origin] as `scheme://host[:port]` when it is an http(s) origin, else null. */
private fun httpOrigin(origin: String): String? {
    val url = try {
        Url(origin)
    } catch (_: IllegalArgumentException) {
        return null
    }
    if (url.protocol != URLProtocol.HTTP && url.protocol != URLProtocol.HTTPS || url.host.isEmpty()) return null
    return "${url.protocol.name}://${url.hostWithPortIfSpecified}"
}

private fun InvitationDetails.toDto() = with(invitation) {
    InvitationDto(id, email, displayName, role, language, invitedByName, createdAt, expiresAt, expired, emailSent = sent)
}

private fun IssuedInvitation.toDto() = CreatedInvitationResponse(details.toDto(), link, emailSent = details.invitation.sent, emailError)
