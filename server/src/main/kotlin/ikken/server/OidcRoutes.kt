package ikken.server

import ikken.core.oidc.OidcOutcome
import ikken.core.oidc.OidcRefusal
import ikken.core.oidc.OidcService
import ikken.core.oidc.OidcStart
import io.ktor.http.ContentType
import io.ktor.http.Cookie
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.paoloconte.itsok.fold
import java.net.URLEncoder
import java.security.MessageDigest

private const val STATE_COOKIE = "ikken_oidc_state"
private const val INVITATION_COOKIE = "ikken_oidc_invitation"
private const val COOKIE_PATH = "/api/auth/oidc"
private const val COOKIE_SECONDS = 600
private const val MAX_INVITATION_TOKEN = 256
private const val LOGIN_PAGE = "/login"
private const val INVITATION_PAGE = "/invite/"

/**
 * The login through the identity provider (ADR 0035, contract 06 §1b). The browser carries the state in a cookie, so a
 * response the provider gave to somebody else's browser opens no session here. `popup=1` is the login of a page whose
 * session ended: it reports to that page instead of leaving it. `invitation=<token>` is the login of an invitation's
 * page (ADR 0036): the token stays in this browser, in a cookie, and a refusal goes back to that page.
 */
internal fun Route.oidcRoutes(oidc: OidcService, guard: ApiGuard, config: Config) {
    get("/auth/oidc/start") {
        if (!guard.allowAnonymous(call)) return@get
        val popup = call.request.queryParameters["popup"] == "1"
        val invitation = call.request.queryParameters["invitation"]?.takeIf { !popup && it.length <= MAX_INVITATION_TOKEN }
        oidc.begin(call.request.queryParameters["return_to"], popup, chooseAccount = invitation != null).fold(
            {
                call.response.cookies.append(oidcCookie(INVITATION_COOKIE, invitation.orEmpty(), if (invitation == null) 0 else COOKIE_SECONDS, config))
                call.goToProvider(it, config)
            },
            { call.finishRefused(OidcRefusal.FAILED, popup, invitation, config) },
        )
    }

    get("/auth/oidc/callback") {
        if (!guard.allowAnonymous(call)) return@get
        val parameters = call.request.queryParameters
        val state = parameters["state"]
        val cookie = call.request.cookies[STATE_COOKIE]
        val invitation = call.request.cookies[INVITATION_COOKIE]?.takeIf { it.isNotEmpty() }
        if (state == null || cookie == null || !MessageDigest.isEqual(state.toByteArray(), cookie.toByteArray())) {
            return@get call.finishRefused(OidcRefusal.EXPIRED, popup = false, invitation, config)
        }
        when (val outcome = oidc.complete(state, parameters["code"], parameters["error"], invitation, call.clientAddress(config))) {
            is OidcOutcome.Again -> call.goToProvider(outcome.start, config)
            is OidcOutcome.Refused -> call.finishRefused(outcome.reason, outcome.popup, invitation, config)
            is OidcOutcome.LoggedIn -> {
                guard.setSessionCookie(call, outcome.session)
                call.clearLoginCookies(config)
                if (outcome.popup) call.reportToOpener("ok") else call.respondRedirect(outcome.returnPath ?: "/")
            }
        }
    }
}

private suspend fun ApplicationCall.goToProvider(start: OidcStart, config: Config) {
    response.cookies.append(oidcCookie(STATE_COOKIE, start.state, COOKIE_SECONDS, config))
    response.header(HttpHeaders.CacheControl, "no-store")
    respondRedirect(start.url)
}

private suspend fun ApplicationCall.finishRefused(reason: OidcRefusal, popup: Boolean, invitation: String?, config: Config) {
    clearLoginCookies(config)
    if (popup) return reportToOpener(reason.code)
    val page = invitation?.let { INVITATION_PAGE + URLEncoder.encode(it, Charsets.UTF_8) } ?: LOGIN_PAGE
    respondRedirect("$page?sso_error=${URLEncoder.encode(reason.code, Charsets.UTF_8)}")
}

private fun ApplicationCall.clearLoginCookies(config: Config) = listOf(STATE_COOKIE, INVITATION_COOKIE).forEach {
    response.cookies.append(oidcCookie(it, "", 0, config))
}

private fun oidcCookie(name: String, value: String, maxAge: Int, config: Config) = Cookie(
    name = name,
    value = value,
    maxAge = maxAge,
    path = COOKIE_PATH,
    secure = config.secureCookies,
    httpOnly = true,
    // Lax: the cookie must come along on the top-level redirect back from the provider.
    extensions = mapOf("SameSite" to "Lax"),
)

/** [status] is `ok` or the code of an [OidcRefusal]: fixed texts, never anything the request carried. */
private suspend fun ApplicationCall.reportToOpener(status: String) {
    response.header(HttpHeaders.CacheControl, "no-store")
    respondText(
        """
        <!doctype html><html><head><meta charset="utf-8"><title>Ikken</title></head><body><script>
        if (window.opener) window.opener.postMessage({ type: "ikken-sso", status: "$status" }, window.location.origin);
        window.close();
        </script></body></html>
        """.trimIndent(),
        ContentType.Text.Html,
    )
}
