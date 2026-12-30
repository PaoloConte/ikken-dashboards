@file:OptIn(ExperimentalComposeWebSvgApi::class)

package ikken.web.ui

import androidx.compose.runtime.Composable
import org.jetbrains.compose.web.ExperimentalComposeWebSvgApi
import org.jetbrains.compose.web.svg.Path
import org.jetbrains.compose.web.svg.Svg

private const val CIRCLE = "M8 1.75a6.25 6.25 0 1 0 0 12.5a6.25 6.25 0 0 0 0-12.5z"
private const val STAR_OUTLINE = "M8 1.75l1.9 3.95 4.35.6-3.15 3.05.75 4.3L8 11.6l-3.85 2.05.75-4.3L1.75 6.3l4.35-.6z"
private const val ROUNDED_BOX = "M3 2.5h10a1 1 0 0 1 1 1v9a1 1 0 0 1-1 1H3a1 1 0 0 1-1-1v-9a1 1 0 0 1 1-1z"

/** Icon set: stroked paths on a 16 × 16 grid, drawn with the current text color. */
enum class Glyph(internal vararg val paths: String) {
    DASHBOARDS("M2.5 2.5H7V7H2.5z", "M9 2.5h4.5V7H9z", "M2.5 9H7v4.5H2.5z", "M9 9h4.5v4.5H9z"),
    EXPLORE(CIRCLE, "M10.5 5.5l-1.4 3.6-3.6 1.4 1.4-3.6z"),
    USERS("M8 7.5A2.75 2.75 0 1 0 8 2a2.75 2.75 0 0 0 0 5.5z", "M2.75 14c.4-2.6 2.5-4 5.25-4s4.85 1.4 5.25 4"),
    DATABASE(
        "M2.75 4c0-1.25 2.35-2.25 5.25-2.25s5.25 1 5.25 2.25S10.9 6.25 8 6.25 2.75 5.25 2.75 4z",
        "M2.75 4v8c0 1.25 2.35 2.25 5.25 2.25s5.25-1 5.25-2.25V4",
        "M2.75 8c0 1.25 2.35 2.25 5.25 2.25s5.25-1 5.25-2.25",
    ),
    PREFERENCES(
        "M2 4.5h6.5M11.5 4.5H14M2 11.5h2.5M7.5 11.5H14",
        "M10 6a1.5 1.5 0 1 0 0-3a1.5 1.5 0 0 0 0 3z",
        "M6 13a1.5 1.5 0 1 0 0-3a1.5 1.5 0 0 0 0 3z",
    ),
    KEY("M5.25 13.5a2.75 2.75 0 1 0 0-5.5a2.75 2.75 0 0 0 0 5.5z", "M7.25 8.75L13.5 2.5M11 5l2 2"),
    LOCK("M4 7.25h8a1 1 0 0 1 1 1v4.5a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1v-4.5a1 1 0 0 1 1-1z", "M5.25 7.25V5a2.75 2.75 0 0 1 5.5 0v2.25"),
    LOG_OUT("M6.5 2.5H4a1 1 0 0 0-1 1v9a1 1 0 0 0 1 1h2.5", "M10.5 11l3-3-3-3", "M13.5 8h-7"),
    CHEVRON_DOWN("M4 6l4 4 4-4"),
    CHEVRONS_UP_DOWN("M5 6l3-3 3 3", "M5 10l3 3 3-3"),
    MENU("M2.5 4.5h11M2.5 8h11M2.5 11.5h11"),
    CLOSE("M4 4l8 8M12 4l-8 8"),
    CHECK("M3.5 8.5l3 3 6-7"),
    COPY(
        "M6 6h6.5a1 1 0 0 1 1 1v6.5a1 1 0 0 1-1 1H6a1 1 0 0 1-1-1V7a1 1 0 0 1 1-1z",
        "M3.5 10H3a1 1 0 0 1-1-1V3a1 1 0 0 1 1-1h6a1 1 0 0 1 1 1v.5",
    ),
    LINK(
        "M6.6 9.4a2.9 2.9 0 0 0 4.3.3l2-2a2.9 2.9 0 1 0-4.1-4.1l-1.1 1.1",
        "M9.4 6.6a2.9 2.9 0 0 0-4.3-.3l-2 2a2.9 2.9 0 1 0 4.1 4.1l1.1-1.1",
    ),
    PLUS("M8 3v10M3 8h10"),
    EDIT("M2.5 13.5l.6-2.9 7.7-7.7a1.4 1.4 0 0 1 2 0l.3.3a1.4 1.4 0 0 1 0 2l-7.7 7.7z", "M9.5 4.2l2.3 2.3"),
    MORE("M3.5 8v.01M8 8v.01M12.5 8v.01"),
    TRASH("M2.5 4h11", "M6 4V2.75h4V4", "M3.75 4l.6 8.6a1 1 0 0 0 1 .9h5.3a1 1 0 0 0 1-.9l.6-8.6"),
    SIDEBAR(ROUNDED_BOX, "M6 2.5v11"),
    INFO(CIRCLE, "M8 7.25v4", "M8 4.9v.1"),
    SUCCESS(CIRCLE, "M5.25 8.25l2 2 3.5-4"),
    WARNING("M8 2.25l6 10.5H2z", "M8 6.5v3", "M8 11.4v.1"),
    ERROR(CIRCLE, "M6 6l4 4M10 6l-4 4"),
    SPINNER("M8 1.75a6.25 6.25 0 1 1-6.25 6.25"),
    FOLDER("M2 4.5a1 1 0 0 1 1-1h3.2l1.5 1.5H13a1 1 0 0 1 1 1v6a1 1 0 0 1-1 1H3a1 1 0 0 1-1-1z"),
    SEARCH("M7.25 12a4.75 4.75 0 1 0 0-9.5a4.75 4.75 0 0 0 0 9.5z", "M10.75 10.75L13.5 13.5"),
    CHEVRON_RIGHT("M6 4l4 4-4 4"),
    CHEVRON_LEFT("M10 4l-4 4 4 4"),
    ARROW_UP("M8 13V3", "M4 7l4-4 4 4"),
    ARROW_DOWN("M8 3v10", "M4 9l4 4 4-4"),
    RESTORE("M3 7h6.5a3.5 3.5 0 0 1 0 7H7", "M6 4L3 7l3 3"),
    DOWNLOAD("M8 2.5v8", "M4.5 7.5L8 11l3.5-3.5", "M2.5 13.5h11"),
    HISTORY(CIRCLE, "M8 4.75V8l2.25 1.5"),
    CODE("M5.5 4.5L2 8l3.5 3.5", "M10.5 4.5L14 8l-3.5 3.5"),
    CHART("M2.5 13.5h11", "M5 11V7.5", "M8 11V4", "M11 11V9"),
    FILTER("M2.5 3.5h11L9.5 8.5v4l-3 1v-5z"),
    LOGS(ROUNDED_BOX, "M5 6.5h6", "M5 9h4", "M5 11.5h5"),
    REFRESH("M13.25 8a5.25 5.25 0 1 1-1.55-3.7", "M13.5 2.5v2.75h-2.75"),
    INBOX(ROUNDED_BOX, "M2 9.5h3.5l1 1.5h3l1-1.5H14"),
    PLAY("M4.75 3.25v9.5l7.5-4.75z"),
    STOP("M4.5 4.5h7v7h-7z"),
    TABLE(ROUNDED_BOX, "M2 6.25h12", "M6.25 6.25v7.25"),
    COLUMN("M8 2.5v11", "M4.5 5h7M4.5 8h7M4.5 11h7"),
    CHAT("M2.5 3.5h11a1 1 0 0 1 1 1v6a1 1 0 0 1-1 1H7.5l-3 2.5v-2.5h-2a1 1 0 0 1-1-1v-6a1 1 0 0 1 1-1z", "M5 6.5h6M5 8.75h3.5"),
    MAIL("M2.5 3.5h11a1 1 0 0 1 1 1v7a1 1 0 0 1-1 1h-11a1 1 0 0 1-1-1v-7a1 1 0 0 1 1-1z", "M2 4.75l6 4.25 6-4.25"),
    BELL("M4 10.5V7a4 4 0 0 1 8 0v3.5l1.25 1.5H2.75z", "M6.5 13.5a1.5 1.5 0 0 0 3 0"),
    SEND("M13.5 2.5l-5 11-2-4.5-4.5-2z", "M13.5 2.5L6.5 9"),
    UNDO("M3 7h6.5a3.5 3.5 0 0 1 0 7H7", "M6 4L3 7l3 3"),
    REDO("M13 7H6.5a3.5 3.5 0 0 0 0 7H9", "M10 4l3 3-3 3"),
    GRIP("M6 4v.01M10 4v.01M6 8v.01M10 8v.01M6 12v.01M10 12v.01"),
    RESIZE_CORNER("M13 6.5L6.5 13", "M13 10.5L10.5 13"),
    SAVE("M3 2.5h8l2.5 2.5v7.5a1 1 0 0 1-1 1h-9.5a1 1 0 0 1-1-1v-9a1 1 0 0 1 1-1z", "M5 2.5V6h5V2.5", "M5 13.5V9.5h6v4"),
    MINUS("M3 8h10"),
    /** Lines of text, the second of which turns back on itself: what a value does when it is not kept to one line. */
    WRAP("M2.5 4h11", "M2.5 8h8.25a2.25 2.25 0 0 1 0 4.5H6", "M8 10.75L6 12.5l2 1.75", "M2.5 12.5h1.5"),
    FULL_WIDTH("M2 2.5v11", "M14 2.5v11", "M4.5 8h7", "M6.5 6l-2 2 2 2", "M9.5 6l2 2-2 2"),
    /** A favorite: [STAR] to add one, [STAR_FILLED] for one that is. */
    STAR(STAR_OUTLINE),
    STAR_FILLED(STAR_OUTLINE),
    FIXED_WIDTH("M2 2.5v11", "M14 2.5v11", "M3.5 8h3M9.5 8h3", "M4.5 6l2 2-2 2", "M11.5 6l-2 2 2 2"),
    /** A panel taking the dashboard's whole area: corners pointing out; [UNMAXIMIZE] points them back in. */
    MAXIMIZE("M9.5 2.5h4v4", "M6.5 13.5h-4v-4", "M13.5 2.5L9 7", "M2.5 13.5L7 9"),
    UNMAXIMIZE("M9 2.5V7h4.5", "M7 13.5V9H2.5", "M9 7l4.5-4.5", "M7 9l-4.5 4.5"),
}

/** Decorative: hidden from assistive technology; the control that holds it carries the accessible name. */
@Composable
fun Icon(glyph: Glyph, size: Int = 16) {
    Svg(viewBox = "0 0 16 16", attrs = {
        classes("shrink-0")
        if (glyph == Glyph.SPINNER) classes("animate-spin")
        // A favorite is the one amber thing on the home page, wherever its star is drawn.
        if (glyph == Glyph.STAR_FILLED) classes("text-warning")
        attr("width", size.toString())
        attr("height", size.toString())
        attr("fill", if (glyph == Glyph.STAR_FILLED) "currentColor" else "none")
        attr("stroke", "currentColor")
        attr("stroke-width", "1.5")
        attr("stroke-linecap", "round")
        attr("stroke-linejoin", "round")
        attr("aria-hidden", "true")
    }) {
        glyph.paths.forEach { Path(it) }
    }
}
