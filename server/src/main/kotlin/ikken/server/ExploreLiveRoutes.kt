package ikken.server

import ikken.core.auth.CoreError
import ikken.core.auth.User
import ikken.core.explore.ExploreTabs
import ikken.shared.ErrorKind
import ikken.shared.ExploreLiveJson
import ikken.shared.ServerFrame
import ikken.shared.TabFrame
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.application.install
import io.ktor.server.request.header
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.websocket.webSocket
import io.ktor.util.AttributeKey
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import io.paoloconte.itsok.getErrorOrNull
import kotlinx.serialization.SerializationException
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger("ikken.server.explore")

private val LIVE_USER = AttributeKey<User>("ikken.explore.live.user")

/**
 * `GET /api/explore/live` of contract 06 §4c: the socket of one open Explore tab (ADR 0029). The upgrade is refused
 * before it happens — `403` — for an API token, a viewer, and a page of another site: the browser sends the session
 * cookie with a WebSocket opened from anywhere, so the `Origin` is what tells this app's pages from the rest.
 */
internal fun Route.exploreLiveRoute(tabs: ExploreTabs, guard: ApiGuard, config: Config) {
    route("/explore/live") {
        install(
            createRouteScopedPlugin("ExploreLiveGuard") {
                onCall { call ->
                    val user = guard.authenticate(call) ?: return@onCall
                    val refused = when {
                        call.bearerToken() != null -> CoreError.Forbidden
                        !call.isOwnOrigin(config) -> CoreError.Forbidden
                        else -> tabs.admit(user).getErrorOrNull()
                    }
                    if (refused != null) call.respondError(refused) else call.attributes.put(LIVE_USER, user)
                }
            },
        )
        // Anything but an upgrade, once the guard let it through.
        get { call.respondError(HttpStatusCode.UpgradeRequired, ErrorKind.VALIDATION, "This address takes WebSocket upgrades only") }
        webSocket {
            val user = call.attributes[LIVE_USER]
            val hello = (incoming.receiveCatching().getOrNull() as? Frame.Text)?.decode() as? TabFrame.Hello
                ?: return@webSocket close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "The first frame must be hello"))
            val tab = tabs.open(user, hello.tabId) { frame -> outgoing.send(Frame.Text(ExploreLiveJson.encodeToString(ServerFrame.serializer(), frame))) }
            try {
                outgoing.send(Frame.Text(ExploreLiveJson.encodeToString(ServerFrame.serializer(), ServerFrame.Welcome(tab.id))))
                for (frame in incoming) {
                    if (frame is Frame.Text) frame.decode()?.let { tabs.receive(tab, it) }
                }
            } finally {
                tabs.close(tab)
            }
        }
    }
}

/** A frame this version does not understand is left aside: the page may be of another release. */
private fun Frame.Text.decode(): TabFrame? = try {
    ExploreLiveJson.decodeFromString(TabFrame.serializer(), readText())
} catch (e: SerializationException) {
    logger.debug("An Explore tab sent a frame that is not one", e)
    null
} catch (e: IllegalArgumentException) {
    logger.debug("An Explore tab sent a frame that is not one", e)
    null
}

/**
 * With `IKKEN_PUBLIC_URL` the page's `Origin` must be its origin, as for the CSRF check (contract 06 §2); without,
 * it must name the host the request was sent to. A request without `Origin` is not from a browser page of this app.
 */
private fun io.ktor.server.application.ApplicationCall.isOwnOrigin(config: Config): Boolean {
    val origin = request.header(HttpHeaders.Origin) ?: return false
    config.publicOrigin?.let { return origin == it }
    val host = request.header(HttpHeaders.Host) ?: return false
    return origin.substringAfter("://", missingDelimiterValue = "").equals(host, ignoreCase = true)
}
