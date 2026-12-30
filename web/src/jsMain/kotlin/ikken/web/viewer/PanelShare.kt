package ikken.web.viewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import ikken.shared.MAX_SHARE_IMAGE_BYTES
import ikken.shared.MAX_SHARE_IMAGE_SIDE
import ikken.shared.Panel
import ikken.shared.PanelShareResponse
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.LocalFormats
import ikken.web.LocalMessages
import ikken.web.chart.clearPointers
import ikken.web.ui.CAPTURE_SKIP_ATTRIBUTE
import ikken.web.ui.CopyableCode
import ikken.web.ui.Dialog
import ikken.web.ui.Glyph
import ikken.web.ui.Icon
import ikken.web.ui.Text
import ikken.web.ui.TextStyle
import ikken.web.ui.Toasts
import ikken.web.ui.Tone
import ikken.web.ui.gridItemPanel
import ikken.web.ui.gridItemSelector
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.await
import kotlinx.coroutines.promise
import org.khronos.webgl.Uint8Array
import org.khronos.webgl.set
import org.w3c.files.Blob
import org.w3c.files.BlobPropertyBag
import org.jetbrains.compose.web.dom.Div
import org.w3c.dom.Element
import kotlin.js.Promise
import kotlin.math.max
import kotlin.math.min

/**
 * What a dashboard offers its panels for handing out a picture of them (ADR 0034). Provided by the dashboard page, where
 * a panel's picture can be copied whenever the browser lets the page write images to the clipboard
 * ([clipboardTakesImages]); absent elsewhere — the panel workbench, the other pages — where a panel offers neither.
 * [share] uploads the picture (base64 PNG) and answers the link: only for a stored version on a server that shares (an
 * https public URL), null otherwise, and then the panel offers no link at all (owner, 2026-11-17: no disabled entry on
 * installs that cannot share). A composition local rather than one more parameter of [PanelCell], whose count the
 * Compose compiler is sensitive to (`docs/STATUS.md`, 2026-09-22).
 */
class PanelSharing(val share: (suspend (panel: Panel, image: String) -> ApiResult<PanelShareResponse>)?)

val LocalPanelSharing = staticCompositionLocalOf<PanelSharing?> { null }

/** Whether the server shares panels (`/api/info` `panel_sharing`), asked once per page load: it is fixed while it runs. */
object ServerSharing {
    /** The answer, once one arrived. */
    var known: Boolean? = null
        private set

    /** The answer, asking the server the first time; false while it cannot be asked (asked again next time). */
    suspend fun load(): Boolean = known ?: (Api.info() as? ApiResult.Success)?.value?.panelSharing?.also { known = it } ?: false
}

/** `capture.mjs` re-exports `domToPng` of modern-screenshot, chosen by the proof of concept of ADR 0034. */
@JsModule("./capture.mjs")
@JsNonModule
private external object Capture {
    fun domToPng(node: Element, options: dynamic): Promise<String>
}

/** The width a picture is drawn at when the panel is narrower: about what Slack shows a link's image at. */
private const val SHARE_WIDTH_PX = 1200.0

/** Never more than this many image pixels per pixel on screen. */
private const val MAX_SCALE = 2.0

/**
 * Panels drawn with their own scrollbars (billboards, gauges) would show them in the picture. Only inside the panel's
 * cell: hiding the page's own scrollbar would widen the grid where scrollbars take room, and redraw every chart.
 */
private fun hideScrollbars(panelId: String) = "${gridItemSelector(panelId)} * { scrollbar-width: none !important; }"

/**
 * The panel of [panelId] as it is on screen, as a base64 PNG without its header buttons and without what the pointer
 * put on its charts: drawn about
 * [SHARE_WIDTH_PX] wide, at most [MAX_SHARE_IMAGE_SIDE] on either side; drawn again at its own size when that is over
 * [maxBytes], when there is a limit. [CaptureOutcome.Failed] when the panel is not on screen or the picture could not
 * be taken.
 */
private suspend fun capturePanel(panelId: String, maxBytes: Long?): CaptureOutcome {
    val element = gridItemPanel(panelId) ?: return CaptureOutcome.Failed
    val width = element.offsetWidth.toDouble()
    val height = element.offsetHeight.toDouble()
    if (width <= 0 || height <= 0) return CaptureOutcome.Failed
    val largest = min(MAX_SCALE, MAX_SHARE_IMAGE_SIDE / max(width, height))
    val preferred = min(largest, max(1.0, SHARE_WIDTH_PX / width))
    val style = document.createElement("style").apply { textContent = hideScrollbars(panelId) }
    document.head?.appendChild(style)
    clearPointers(element)
    return try {
        nextFrame()
        for (scale in listOf(preferred, min(1.0, largest)).distinct()) {
            val image = draw(element, scale)
            if (maxBytes == null || image.length.toLong() * 3 / 4 <= maxBytes) return CaptureOutcome.Taken(image)
        }
        CaptureOutcome.TooLarge
    } catch (e: Throwable) {
        console.error("The picture of panel $panelId could not be taken", e)
        CaptureOutcome.Failed
    } finally {
        style.remove()
    }
}

/** Waits for the browser to draw the next frame: a chart redraws its canvas there. */
private suspend fun nextFrame() = Promise<Double> { resolve, _ -> window.requestAnimationFrame { resolve(it) } }.await()

private suspend fun draw(element: Element, scale: Double): String {
    val options: dynamic = js("({})")
    options.scale = scale
    // The panel's buttons, and the tooltip card in case it has not faded out yet.
    options.filter = { node: dynamic ->
        !(node.nodeType == 1 && (node.hasAttribute(CAPTURE_SKIP_ATTRIBUTE) == true || node.getAttribute("role") == "tooltip"))
    }
    return Capture.domToPng(element, options).await().substringAfter("base64,")
}

private sealed interface CaptureOutcome {
    class Taken(val image: String) : CaptureOutcome
    data object TooLarge : CaptureOutcome
    data object Failed : CaptureOutcome
}

private sealed interface ShareState {
    data object Working : ShareState
    class Ready(val response: PanelShareResponse) : ShareState
    class Failed(val text: String) : ShareState
}

/** Takes the picture of [panel] as soon as it opens, uploads it and shows the link (ADR 0034). */
@Composable
fun ShareDialog(panel: Panel, share: suspend (panel: Panel, image: String) -> ApiResult<PanelShareResponse>, onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    val formats = LocalFormats.current
    var state by remember(panel.id) { mutableStateOf<ShareState>(ShareState.Working) }
    LaunchedEffect(panel.id) {
        state = when (val picture = capturePanel(panel.id, MAX_SHARE_IMAGE_BYTES.toLong())) {
            CaptureOutcome.Failed -> ShareState.Failed(messages.shareCaptureFailed)
            CaptureOutcome.TooLarge -> ShareState.Failed(messages.shareImageTooLarge)
            is CaptureOutcome.Taken -> when (val response = share(panel, picture.image)) {
                is ApiResult.Success -> ShareState.Ready(response.value)
                is ApiResult.Failure -> ShareState.Failed(messages.error(response.kind))
            }
        }
    }
    Dialog(messages.sharePanelTitle, messages.close, onDismiss = onDismiss) {
        when (val shown = state) {
            ShareState.Working -> Div({ classes("flex", "items-center", "gap-2") }) {
                Icon(Glyph.SPINNER, size = 14)
                Text(messages.shareCapturing, TextStyle.SECONDARY)
            }
            is ShareState.Ready -> {
                Text(messages.shareReady(formats.dateTime(shown.response.expiresAt)), TextStyle.SECONDARY)
                CopyableCode(shown.response.url)
            }
            is ShareState.Failed -> Text(shown.text, TextStyle.SECONDARY)
        }
    }
}

/**
 * Whether the browser lets the page put a picture on the clipboard: `navigator.clipboard.write` exists only in a secure
 * context (https or localhost), and `ClipboardItem` only in browsers that write more than text.
 */
fun clipboardTakesImages(): Boolean =
    js("window.isSecureContext === true && !!(navigator.clipboard && navigator.clipboard.write) && typeof ClipboardItem === 'function'") as Boolean

/**
 * Puts the picture of [panelId] on the clipboard as a PNG — drawn as for a link, with no size limit — and says how it
 * went in a toast. The clipboard item is made at once with the picture still to come: Safari takes a write only while
 * the click that asked for it is being handled, and the picture takes longer than that.
 */
fun copyPanelImage(panelId: String, scope: CoroutineScope, copied: String, failed: String) {
    val picture = scope.promise { (capturePanel(panelId, null) as? CaptureOutcome.Taken)?.let { pngBlob(it.image) } }
        .then { it ?: throw IllegalStateException("The picture of panel $panelId could not be taken") }
    val item = js("(function (blob) { return new ClipboardItem({ 'image/png': blob }); })")(picture)
    (window.navigator.asDynamic().clipboard.write(arrayOf(item)) as Promise<Unit>).then(
        { Toasts.show(copied) },
        { e -> console.error("The picture of panel $panelId could not be copied", e); Toasts.show(failed, Tone.DANGER) },
    )
}

private fun pngBlob(base64: String): Blob {
    val binary = window.atob(base64)
    val bytes = Uint8Array(binary.length)
    for (i in binary.indices) bytes[i] = binary[i].code.toByte()
    return Blob(arrayOf(bytes), BlobPropertyBag(type = "image/png"))
}
