package ikken.web

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.browser.window
import org.w3c.dom.url.URLSearchParams

/** The query parameter that opens the form: an item's id, or [NEW_ITEM]. */
private const val EDIT_PARAMETER = "edit"
private const val NEW_ITEM = "new"

/**
 * The form a list page shows in place of its list, named in the address as `?edit=<id>` or `?edit=new`: opening it is
 * a history entry of its own, so back returns to the list, and forward or a reload open the same form.
 */
class AddressedForm<T : Any> internal constructor(private val idOf: (T) -> String) {
    var isOpen by mutableStateOf(false)
        private set

    /** The item the open form edits; null when it makes a new one. */
    var item by mutableStateOf<T?>(null)
        private set

    // True while the form's history entry is one this page pushed: closing the form goes back to the list's entry.
    private var pushed = false

    // True from a close that went back until the address no longer names the form: back is answered later, and the
    // list reloaded after a save must not open the form again on the address it is leaving.
    private var leaving = false

    private fun target(item: T?) = item?.let(idOf) ?: NEW_ITEM

    /** Opens the form of [item], or of a new one when null. */
    fun open(item: T?) {
        this.item = item
        isOpen = true
        pushed = true
        Router.pushSearch("$EDIT_PARAMETER=${target(item)}")
    }

    /** Back to the list. */
    fun close() {
        isOpen = false
        item = null
        if (pushed) {
            pushed = false
            leaving = true
            window.history.back()
        } else Router.replaceSearch("")
    }

    /** Keeps the form open on [item], which a save has just made or changed, in place of the entry it is on. */
    fun stayOn(item: T) {
        this.item = item
        Router.replaceSearch("$EDIT_PARAMETER=${target(item)}")
    }

    internal fun follow(target: String?, items: List<T>?) {
        if (target == null) {
            isOpen = false
            item = null
            pushed = false
            leaving = false
        } else if (!leaving && items != null && (!isOpen || target(item) != target)) {
            val found = if (target == NEW_ITEM) null else items.find { idOf(it) == target }
            if (target == NEW_ITEM || found != null) {
                item = found
                isOpen = true
            } else {
                // An item that is no longer there, deleted or never was: the list instead.
                isOpen = false
                Router.replaceSearch("")
            }
        }
    }
}

/** The [AddressedForm] of a list page whose [items] are null until they are loaded. */
@Composable
fun <T : Any> rememberAddressedForm(items: List<T>?, idOf: (T) -> String): AddressedForm<T> {
    val form = remember { AddressedForm(idOf) }
    val target = URLSearchParams(Router.search).get(EDIT_PARAMETER)
    LaunchedEffect(target, items) { form.follow(target, items) }
    return form
}
