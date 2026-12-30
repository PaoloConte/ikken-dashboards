package ikken.web

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ikken.shared.Theme
import kotlinx.browser.document
import kotlinx.browser.window

/**
 * Applies the theme as `data-theme` on `<html>` and mirrors the choice in `localStorage`, where index.html reads it
 * before first paint and where the pages without a user (setup, login) find it (contract 07 "Themes").
 */
object ThemeController {
    private const val STORAGE_KEY = "ikken.theme"
    private val systemDark = window.matchMedia("(prefers-color-scheme: dark)")
    private var theme = when (window.localStorage.getItem(STORAGE_KEY)) {
        "light" -> Theme.LIGHT
        "dark" -> Theme.DARK
        else -> Theme.SYSTEM
    }

    /** The theme on screen, as Compose state for what is painted outside CSS (charts). */
    var dark by mutableStateOf(document.documentElement?.getAttribute("data-theme") == "dark")
        private set

    init {
        systemDark.addEventListener("change", { render() })
    }

    /** A null preference means "not chosen", which is `system`. */
    fun apply(preference: Theme?) {
        theme = preference ?: Theme.SYSTEM
        when (theme) {
            Theme.LIGHT -> window.localStorage.setItem(STORAGE_KEY, "light")
            Theme.DARK -> window.localStorage.setItem(STORAGE_KEY, "dark")
            Theme.SYSTEM -> window.localStorage.removeItem(STORAGE_KEY)
        }
        render()
    }

    private fun render() {
        dark = theme == Theme.DARK || (theme == Theme.SYSTEM && systemDark.matches)
        document.documentElement?.setAttribute("data-theme", if (dark) "dark" else "light")
    }
}
