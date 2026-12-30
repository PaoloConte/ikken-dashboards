package ikken.web.ui

import androidx.compose.runtime.Composable
import org.jetbrains.compose.web.attributes.AttrsScope
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button as HtmlButton
import org.jetbrains.compose.web.dom.Text as HtmlText

enum class ButtonVariant { PRIMARY, SECONDARY, DANGER, GHOST }

/**
 * Which corners a button keeps. [START] and [END] are the two halves of one split control — a button with a menu
 * joined to its end edge — so the seam between them has neither corners nor a gap and the pair reads as one thing.
 */
enum class ButtonEdge { BOTH, START, END }

/** Focus ring shared by every interactive component (contract 07 §8). */
internal fun AttrsScope<*>.focusRing() =
    classes("outline-none", "focus-visible:outline-2", "focus-visible:outline-offset-2", "focus-visible:outline-accent")

/** Compact control height; taller on touch devices (contract 07 §6). */
internal fun AttrsScope<*>.controlHeight() = classes("h-[30px]", "pointer-coarse:h-10")

private fun AttrsScope<*>.variant(variant: ButtonVariant) = when (variant) {
    ButtonVariant.PRIMARY -> classes("bg-accent", "text-on-accent", "hover:bg-accent/85")
    ButtonVariant.SECONDARY -> classes("border", "border-line-strong", "bg-surface", "text-fg", "hover:bg-fill")
    ButtonVariant.DANGER -> classes("bg-danger", "text-surface", "hover:bg-danger/85")
    ButtonVariant.GHOST -> classes("text-fg-2", "hover:bg-fill", "hover:text-fg")
}

private fun AttrsScope<*>.buttonBase(edge: ButtonEdge = ButtonEdge.BOTH) {
    classes(
        "inline-flex", "shrink-0", "items-center", "justify-center", "gap-1.5", "text-sm",
        "font-medium", "whitespace-nowrap", "select-none", "cursor-pointer", "transition-colors", "duration-150",
        "disabled:opacity-50", "disabled:pointer-events-none",
    )
    // One class, not the whole radius and then a corner turned off: nothing then depends on which of the two
    // Tailwind writes out first.
    when (edge) {
        ButtonEdge.BOTH -> classes("rounded-control")
        ButtonEdge.START -> classes("rounded-s-control")
        ButtonEdge.END -> classes("rounded-e-control")
    }
    controlHeight()
    focusRing()
}

/** [loading] shows a spinner and disables the button. */
@Composable
fun Button(
    label: String,
    variant: ButtonVariant = ButtonVariant.SECONDARY,
    icon: Glyph? = null,
    submit: Boolean = false,
    disabled: Boolean = false,
    loading: Boolean = false,
    fullWidth: Boolean = false,
    edge: ButtonEdge = ButtonEdge.BOTH,
    onClick: () -> Unit = {},
) {
    HtmlButton({
        buttonBase(edge)
        variant(variant)
        classes("px-3")
        if (fullWidth) classes("w-full")
        type(if (submit) ButtonType.Submit else ButtonType.Button)
        if (disabled || loading) disabled()
        onClick { onClick() }
    }) {
        (if (loading) Glyph.SPINNER else icon)?.let { Icon(it) }
        HtmlText(label)
    }
}

/**
 * A button showing only an icon; [label] is its accessible name and tooltip. A non-null [pressed] makes it a toggle
 * button: the state is announced as `aria-pressed` and, while on, shown as a neutral fill — contract 07 §1 keeps the
 * accent for the primary action and the focus ring.
 */
@Composable
fun IconButton(
    glyph: Glyph,
    label: String,
    disabled: Boolean = false,
    pressed: Boolean? = null,
    variant: ButtonVariant = ButtonVariant.GHOST,
    edge: ButtonEdge = ButtonEdge.BOTH,
    onClick: () -> Unit,
) {
    HtmlButton({
        buttonBase(edge)
        variant(variant)
        if (pressed == true) classes("bg-fill", "text-fg")
        classes("w-[30px]", "pointer-coarse:w-10")
        type(ButtonType.Button)
        attr("aria-label", label)
        if (pressed != null) attr("aria-pressed", pressed.toString())
        title(label)
        if (disabled) disabled()
        onClick { onClick() }
    }) { Icon(glyph) }
}

/**
 * An [IconButton] the height of a line of text, for a control that belongs beside a value rather than in a bar of
 * its own: the row detail's per-value buttons (contract 07 §5a). It keeps the same focus ring and hover fill, and
 * a touch device is given the room it needs.
 */
@Composable
fun SmallIconButton(glyph: Glyph, label: String, pressed: Boolean? = null, onClick: () -> Unit) {
    HtmlButton({
        classes(
            "inline-flex", "size-6", "shrink-0", "items-center", "justify-center", "rounded-control", "text-fg-3",
            "cursor-pointer", "transition-colors", "duration-150", "hover:bg-fill", "hover:text-fg",
            "pointer-coarse:size-8",
        )
        if (pressed == true) classes("bg-fill", "text-fg")
        focusRing()
        type(ButtonType.Button)
        attr("aria-label", label)
        if (pressed != null) attr("aria-pressed", pressed.toString())
        title(label)
        onClick { onClick() }
    }) { Icon(glyph, size = 14) }
}

/** A secondary action of a page header: icon and label, only the icon (named [label]) below 768 px. */
@Composable
fun HeaderAction(label: String, glyph: Glyph, onClick: () -> Unit) =
    if (ViewportState.current == Viewport.NARROW) IconButton(glyph, label, variant = ButtonVariant.SECONDARY, onClick = onClick)
    else Button(label, icon = glyph, onClick = onClick)
