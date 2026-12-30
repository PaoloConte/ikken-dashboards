package ikken.web.editor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ikken.shared.DashboardDocument
import ikken.shared.DocumentJson
import kotlinx.serialization.json.JsonElement

/** How many changes can be undone. */
private const val MAX_UNDO = 50

/** One unsaved document (ADR 0021, 0022): [tree] is what goes to the server, as the chat gave it or as [document] is written. */
class Draft(val tree: JsonElement, val document: DashboardDocument) {
    constructor(document: DashboardDocument) : this(DocumentJson.encodeToJsonElement(DashboardDocument.serializer(), document), document)
}

/**
 * The drafts of one dashboard page in the order they were made — by the chat or by hand — with a position for undo
 * and redo. Position 0 is the stored document: there is no draft. Beyond [MAX_UNDO] the oldest drafts are forgotten.
 */
class DraftHistory {
    private var drafts by mutableStateOf(listOf<Draft>())
    private var position by mutableStateOf(0)

    val current: Draft? get() = drafts.getOrNull(position - 1)
    val canUndo: Boolean get() = position > 0
    val canRedo: Boolean get() = position < drafts.size

    /** [draft] follows the current one; what was undone before is gone. */
    fun push(draft: Draft) {
        drafts = (drafts.take(position) + draft).takeLast(MAX_UNDO)
        position = drafts.size
    }

    fun undo() {
        if (canUndo) position--
    }

    fun redo() {
        if (canRedo) position++
    }

    fun clear() {
        drafts = emptyList()
        position = 0
    }
}
