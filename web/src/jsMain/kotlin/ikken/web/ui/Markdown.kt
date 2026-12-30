package ikken.web.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import org.jetbrains.compose.web.dom.Div

@JsModule("markdown-it")
@JsNonModule
private external class MarkdownIt(options: dynamic) {
    val renderer: dynamic
    val utils: dynamic
    fun render(source: String): String
}

/**
 * markdown-it is safe without a sanitizer as long as raw HTML stays off (its docs/safety.md): HTML in the source is
 * escaped and `javascript:`, `vbscript:`, `file:` and `data:` links are refused. On top of that (ADR 0018): links
 * open in a new tab with `rel="noopener noreferrer"`, and an image is replaced by its alternative text.
 */
private val markdown: MarkdownIt by lazy {
    val options: dynamic = js("({})")
    options.html = false
    options.linkify = false
    MarkdownIt(options).also { md ->
        md.renderer.rules.link_open = { tokens: dynamic, index: Int, renderOptions: dynamic, _: dynamic, self: dynamic ->
            tokens[index].attrSet("target", "_blank")
            tokens[index].attrSet("rel", "noopener noreferrer")
            self.renderToken(tokens, index, renderOptions)
        }
        md.renderer.rules.image = { tokens: dynamic, index: Int, _: dynamic, _: dynamic, _: dynamic ->
            md.utils.escapeHtml(tokens[index].content)
        }
    }
}

/** Markdown with the UI typography (`.markdown` in theme.css). */
@Composable
fun Markdown(source: String) {
    // The padding is on the inner box: the scrolling one has none, so it can shrink to nothing and clip what is in it.
    Div({ classes("min-h-0", "flex-1", "overflow-y-auto") }) {
        Div({ classes("markdown", "px-3", "py-2.5") }) {
            DisposableEffect(source) {
                scopeElement.innerHTML = markdown.render(source)
                onDispose { }
            }
        }
    }
}

/** Markdown inside running content, e.g. a chat message: the same rendering as [Markdown] without a frame of its own. */
@Composable
fun MarkdownText(source: String) {
    Div({ classes("markdown", "min-w-0", "wrap-anywhere") }) {
        DisposableEffect(source) {
            scopeElement.innerHTML = markdown.render(source)
            onDispose { }
        }
    }
}
