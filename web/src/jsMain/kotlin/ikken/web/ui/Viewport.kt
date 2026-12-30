package ikken.web.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.browser.window

/** An Apple device, whose keyboard says ⌘ and Option where others say Ctrl and Alt. */
fun isApple(): Boolean = Regex("Mac|iPhone|iPad").containsMatchIn(window.navigator.platform)

/** Layout classes of contract 07 §6: below 768 px, 768–1023 px, from 1024 px. */
enum class Viewport { NARROW, MEDIUM, WIDE }

/** The current [Viewport] as Compose state, for layouts that change structure and not only style. */
object ViewportState {
    private val medium = window.matchMedia("(min-width: 768px)")
    private val wide = window.matchMedia("(min-width: 1024px)")

    var current by mutableStateOf(read())
        private set

    init {
        listOf(medium, wide).forEach { query -> query.addEventListener("change", { current = read() }) }
    }

    private fun read() = when {
        wide.matches -> Viewport.WIDE
        medium.matches -> Viewport.MEDIUM
        else -> Viewport.NARROW
    }
}
