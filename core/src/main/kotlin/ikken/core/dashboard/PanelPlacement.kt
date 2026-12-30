package ikken.core.dashboard

import ikken.shared.DashboardDocument
import ikken.shared.DocumentJson
import ikken.shared.GRID_COLUMNS
import ikken.shared.Layout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.text.Normalizer

/** Height `add panel` gives a panel that comes without layout. */
const val NEW_PANEL_ROWS = 8
private val DIACRITICS = Regex("\\p{M}+")
private val NOT_ID_CHARACTERS = Regex("[^a-z0-9]+")

/**
 * The JSON of this document with [panel] appended to the tab [tabId]; null when there is no such tab. A panel
 * object without `layout` takes the full width, [NEW_PANEL_ROWS] rows high, in the first row below every panel of
 * the tab; without `id` it gets [panelId]. The result is not validated.
 */
internal fun DashboardDocument.withPanel(tabId: String, panel: JsonElement): JsonElement? {
    val tabIndex = tabs.indexOfFirst { it.id == tabId }.takeIf { it >= 0 } ?: return null
    val completed = if (panel is JsonObject) {
        val bottom = tabs[tabIndex].panels.maxOfOrNull { it.layout.y + it.layout.h } ?: 0
        val title = (panel["title"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val defaults = mapOf(
            "id" to JsonPrimitive(panelId(title, panels.mapTo(HashSet()) { it.id })),
            "layout" to DocumentJson.encodeToJsonElement(Layout.serializer(), Layout(x = 0, y = bottom, w = GRID_COLUMNS, h = NEW_PANEL_ROWS)),
        )
        JsonObject(defaults + panel)
    } else {
        panel
    }

    return withPanels(tabIndex) { it + completed }
}

/**
 * The JSON of this document with [panel] in the place of the panel [panelId]; null when there is no such panel. A
 * panel object without `id` or `layout` keeps those of the panel it replaces. The result is not validated.
 */
internal fun DashboardDocument.withPanelReplaced(panelId: String, panel: JsonElement): JsonElement? {
    val (tabIndex, index) = locate(panelId) ?: return null
    val replaced = tabs[tabIndex].panels[index]
    val completed = if (panel is JsonObject) {
        val kept = mapOf("id" to JsonPrimitive(replaced.id), "layout" to DocumentJson.encodeToJsonElement(Layout.serializer(), replaced.layout))
        JsonObject(kept + panel)
    } else {
        panel
    }
    return withPanels(tabIndex) { it.take(index) + completed + it.drop(index + 1) }
}

/** The JSON of this document without the panel [panelId]; null when there is no such panel. */
internal fun DashboardDocument.withoutPanel(panelId: String): JsonElement? {
    val (tabIndex, index) = locate(panelId) ?: return null
    return withPanels(tabIndex) { it.take(index) + it.drop(index + 1) }
}

/**
 * The JSON of this document with [filters] (contract 02 §3, as JSON) as its whole filter list and, when given,
 * [filterGroups] as its whole list of groups; not validated.
 */
internal fun DashboardDocument.withFilters(filters: JsonElement, filterGroups: JsonElement?): JsonElement =
    JsonObject(
        DocumentJson.encodeToJsonElement(DashboardDocument.serializer(), this).jsonObject + ("filters" to filters) +
            listOfNotNull(filterGroups?.let { "filter_groups" to it }),
    )

/** The JSON of this document with [tab] (contract 02 §1, as JSON) after its tabs; not validated. */
internal fun DashboardDocument.withTab(tab: JsonElement): JsonElement {
    val document = DocumentJson.encodeToJsonElement(DashboardDocument.serializer(), this).jsonObject
    return JsonObject(document + ("tabs" to JsonArray(document.getValue("tabs").jsonArray + tab)))
}

/** Tab index and panel index of the panel [panelId]. */
private fun DashboardDocument.locate(panelId: String): Pair<Int, Int>? =
    tabs.withIndex().firstNotNullOfOrNull { (tabIndex, tab) ->
        tab.panels.indexOfFirst { it.id == panelId }.takeIf { it >= 0 }?.let { tabIndex to it }
    }

private fun DashboardDocument.withPanels(tabIndex: Int, change: (List<JsonElement>) -> List<JsonElement>): JsonElement {
    val document = DocumentJson.encodeToJsonElement(DashboardDocument.serializer(), this).jsonObject
    val tabsJson = document.getValue("tabs").jsonArray
    val tab = tabsJson[tabIndex].jsonObject
    val changed = JsonObject(tab + ("panels" to JsonArray(change(tab["panels"]?.jsonArray.orEmpty()))))
    return JsonObject(document + ("tabs" to JsonArray(tabsJson.take(tabIndex) + changed + tabsJson.drop(tabIndex + 1))))
}

/**
 * An id made from [title]: lower case, diacritics dropped, every run of other characters one `_`; `panel` stands in
 * for an empty result and prefixes one that starts with a digit. `_2`, `_3`, … is appended until it is not in [taken].
 */
internal fun panelId(title: String?, taken: Set<String>): String {
    val slug = Normalizer.normalize(title.orEmpty(), Normalizer.Form.NFD).replace(DIACRITICS, "").lowercase()
        .replace(NOT_ID_CHARACTERS, "_").trim('_')
    val base = when {
        slug.isEmpty() -> "panel"
        slug.first().isDigit() -> "panel_$slug"
        else -> slug
    }
    return generateSequence(1) { it + 1 }.map { if (it == 1) base else "${base}_$it" }.first { it !in taken }
}
