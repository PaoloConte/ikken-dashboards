package ikken.server

import ikken.core.auth.CoreError
import ikken.core.auth.User
import ikken.core.share.CreatedShare
import ikken.core.share.PanelShare
import ikken.core.share.ShareRequest
import ikken.core.share.ShareService
import ikken.shared.CreatePanelShareRequest
import ikken.shared.FieldErrors
import ikken.shared.PanelShareResponse
import ikken.shared.TimeRange
import io.ktor.http.CacheControl
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.cacheControl
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.paoloconte.itsok.getOrElse
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import java.net.URLEncoder
import java.util.Base64

/** How long Slack's proxy, or anyone in between, may keep a shared picture, in seconds: it never changes while it lives. */
private const val IMAGE_MAX_AGE = 60 * 60

private const val PNG_SUFFIX = ".png"

/** `POST /api/dashboards/{id}/panels/{panelId}/shares` (contract 06 §4d). */
internal fun Route.panelShareApiRoutes(shares: ShareService, authenticated: (suspend RoutingContext.(User) -> Unit) -> Handler) =
    post("/dashboards/{dashboardId}/panels/{panelId}/shares", authenticated { user ->
        val request = call.receive<CreatePanelShareRequest>()
        val image = try {
            Base64.getDecoder().decode(request.image)
        } catch (_: IllegalArgumentException) {
            return@authenticated call.respondError(CoreError.Invalid(listOf(FieldErrors.invalidImage("image"))))
        }
        val created = shares.create(
            user, call.pathParameter("dashboardId"), call.pathParameter("panelId"),
            ShareRequest(request.version, image, request.timeRange, request.filterValues, request.timezone),
        )
        call.respondResult(created, HttpStatusCode.Created) { it.toResponse() }
    })

private fun CreatedShare.toResponse() = PanelShareResponse(url, expiresAt)

/**
 * The anonymous `GET /s/{token}` and `GET /s/{token}.png` (contract 06 §4d): what Slack unfurls. Outside `/api`, so
 * mounted before the single-page application. [baseUrl] is the https public URL; without it nothing is served.
 */
internal fun Route.sharedPanelRoutes(shares: ShareService, guard: ApiGuard, baseUrl: String?) =
    get("/s/{name}") {
        if (!guard.allowAnonymous(call)) return@get
        val name = call.pathParameter("name")
        val token = name.removeSuffix(PNG_SUFFIX)
        val share = baseUrl?.let { shares.find(token).getOrElse { null } }
            ?: return@get call.respondText("", status = HttpStatusCode.NotFound)
        if (name.endsWith(PNG_SUFFIX)) {
            call.response.cacheControl(CacheControl.MaxAge(IMAGE_MAX_AGE, visibility = CacheControl.Visibility.Public))
            call.response.header("X-Content-Type-Options", "nosniff")
            call.respondBytes(share.image.bytes, ContentType.Image.PNG)
        } else {
            call.respondText(sharedPanelPage(share, baseUrl, token), ContentType.Text.Html.withParameter("charset", "utf-8"))
        }
    }

/**
 * The page Slack reads its preview from — the picture and nothing else — and a person is sent on to the dashboard.
 * With a title or a description on the page, Slack drew the picture as a small thumbnail beside them, whatever the
 * order of the tags, the card type, the picture's proportions or `og:type`; with the picture alone it draws it large
 * under the link (owner, 2026-11-17, four ways of the page compared side by side in a real workspace; ADR 0034).
 */
internal fun sharedPanelPage(share: PanelShare, baseUrl: String, token: String): String {
    val title = share.panelTitle ?: share.dashboardTitle
    val image = "$baseUrl/s/$token$PNG_SUFFIX"
    val dashboard = "$baseUrl/d/${encode(share.dashboardId)}?${share.dashboardQuery()}"
    val meta = listOf(
        "og:type" to "website",
        "og:url" to "$baseUrl/s/$token",
        "og:image" to image,
        "og:image:type" to "image/png",
        "og:image:width" to share.image.width.toString(),
        "og:image:height" to share.image.height.toString(),
    ).joinToString("\n") { (property, content) -> """<meta property="$property" content="${html(content)}">""" }
    val twitter = listOf("twitter:card" to "summary_large_image", "twitter:image" to image)
        .joinToString("\n") { (name, content) -> """<meta name="$name" content="${html(content)}">""" }
    return """
        |<!doctype html>
        |<html>
        |<head>
        |<meta charset="utf-8">
        |<meta name="robots" content="noindex">
        |$twitter
        |$meta
        |<script>location.replace(${script(dashboard)})</script>
        |</head>
        |<body><a href="${html(dashboard)}">${html(title)}</a></body>
        |</html>
        |
    """.trimMargin()
}

/**
 * The view state in the dashboard page's query string (contract 07 §2), every part written, defaults included: the
 * page takes what it names and ignores what no longer fits the document.
 */
private fun PanelShare.dashboardQuery(): String {
    val parameters = buildList {
        add("tab" to state.tabId)
        when (val range = state.timeRange) {
            is TimeRange.Last -> add("last" to range.last)
            is TimeRange.Absolute -> {
                add("from" to range.from.toString())
                add("to" to range.to.toString())
            }
        }
        state.filterValues.forEach { (name, value) ->
            when (value) {
                is JsonArray -> if (value.isEmpty()) add("empty" to name) else value.forEach { add("f.$name" to (it as JsonPrimitive).content) }
                JsonNull -> add("unset" to name)
                is JsonPrimitive -> add("f.$name" to value.content)
                else -> {}
            }
        }
    }
    return parameters.joinToString("&") { (name, value) -> "${encode(name)}=${encode(value)}" }
}

private fun encode(text: String): String = URLEncoder.encode(text, Charsets.UTF_8)

private fun html(text: String): String =
    text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

/** [text] as a JavaScript string literal that cannot close the `<script>` it is in. */
private fun script(text: String): String =
    "\"" + text.flatMap { char ->
        when {
            char == '"' || char == '\\' -> listOf('\\', char)
            char == '<' || char == '>' || char == '&' || char.code < 0x20 || char == ' ' || char == ' ' ->
                "\\u%04x".format(char.code).toList()
            else -> listOf(char)
        }
    }.joinToString("") + "\""
