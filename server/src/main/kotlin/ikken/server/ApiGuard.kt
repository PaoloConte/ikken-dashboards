package ikken.server

import ikken.core.auth.AuthService
import ikken.core.auth.CoreError
import ikken.core.auth.SetupService
import ikken.core.auth.StartedSession
import ikken.core.auth.User
import ikken.shared.ErrorKind
import io.ktor.http.Cookie
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import io.ktor.server.request.httpMethod
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import kotlin.time.Duration.Companion.days

/**
 * Gate of every `/api` handler: setup gate, authentication (bearer token or session cookie) and CSRF (contract 06
 * §1, §2). Each function answers the call itself when it refuses it.
 */
internal class ApiGuard(private val setup: SetupService, private val auth: AuthService, private val config: Config) {

    /** For the setup routes: CSRF only. True when the call may proceed. */
    suspend fun allowSetup(call: ApplicationCall): Boolean = call.passesCsrf()

    /** For routes without a user (login, logout, info): setup gate and CSRF. True when the call may proceed. */
    suspend fun allowAnonymous(call: ApplicationCall): Boolean = call.passesSetupGate() && call.passesCsrf()

    /** The authenticated user, or null when the call was refused. Bearer requests skip CSRF. */
    suspend fun authenticate(call: ApplicationCall): User? {
        if (!call.passesSetupGate()) return null
        if (call.bearerToken() == null && !call.passesCsrf()) return null
        return resolveUser(call).getOrElse { call.respondError(it); null }
    }

    /** For routes that answer more to a known caller: the user of a valid token or session, null for anyone else. */
    suspend fun userOrNull(call: ApplicationCall): User? = resolveUser(call).getOrElse { null }

    private suspend fun resolveUser(call: ApplicationCall): Result<User, CoreError> {
        val bearerToken = call.bearerToken()
        return when {
            bearerToken != null -> auth.resolveToken(bearerToken)
            else -> sessionId(call)?.let { auth.resolveSession(it) } ?: CoreError.Unauthenticated
        }
    }

    fun sessionId(call: ApplicationCall): String? = call.request.cookies[SESSION_COOKIE]

    fun setSessionCookie(call: ApplicationCall, session: StartedSession) =
        call.response.cookies.append(sessionCookie(session.sessionId, COOKIE_MAX_AGE_SECONDS))

    fun clearSessionCookie(call: ApplicationCall) = call.response.cookies.append(sessionCookie("", maxAge = 0))

    private fun sessionCookie(value: String, maxAge: Int) = Cookie(
        name = SESSION_COOKIE,
        value = value,
        maxAge = maxAge,
        path = "/",
        secure = config.secureCookies,
        httpOnly = true,
        extensions = mapOf("SameSite" to "Lax"),
    )

    private suspend fun ApplicationCall.passesSetupGate(): Boolean {
        if (!setup.isRequired()) return true
        respondError(HttpStatusCode.ServiceUnavailable, ErrorKind.SETUP_REQUIRED, "Setup is required")
        return false
    }

    private suspend fun ApplicationCall.passesCsrf(): Boolean {
        if (request.httpMethod in SAFE_METHODS) return true
        val origin = request.header(HttpHeaders.Origin)
        val originAllowed = origin == null || config.publicOrigin == null || origin == config.publicOrigin
        if (request.header(CSRF_HEADER) == "1" && originAllowed) return true
        respondError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN, "Cross-site request refused")
        return false
    }

    private companion object {
        const val SESSION_COOKIE = "ikken_session"
        const val CSRF_HEADER = "X-Ikken-Request"
        val SAFE_METHODS = setOf(HttpMethod.Get, HttpMethod.Head, HttpMethod.Options)

        // The absolute session lifetime; the server-side expiry is what actually ends a session.
        val COOKIE_MAX_AGE_SECONDS = 90.days.inWholeSeconds.toInt()
    }
}

private const val BEARER = "Bearer "

/** The API token of the call; null for a call that authenticates with the session cookie (a person in the web app). */
internal fun ApplicationCall.bearerToken(): String? =
    request.header(HttpHeaders.Authorization)?.takeIf { it.startsWith(BEARER, ignoreCase = true) }?.substring(BEARER.length)?.trim()
