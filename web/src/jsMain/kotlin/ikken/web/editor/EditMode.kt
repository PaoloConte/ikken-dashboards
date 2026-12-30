package ikken.web.editor

import androidx.compose.runtime.Composable
import ikken.shared.DashboardDocument
import ikken.shared.Panel
import ikken.shared.Tab
import ikken.shared.tabOf
import ikken.shared.withPanelDuplicated
import ikken.shared.withPanelMovedToTab
import ikken.shared.withTabMoved
import ikken.shared.withoutPanel
import ikken.shared.withoutTab
import ikken.web.LocalMessages
import ikken.web.ui.ConfirmDialog
import ikken.web.ui.Glyph
import ikken.web.ui.MenuItem
import ikken.web.ui.MenuSeparator
import ikken.web.ui.RowMenu

/** The dialog of edit mode that is open. Tabs and panels are named by id: the document may change underneath. */
sealed interface EditDialog {
    data object Settings : EditDialog
    data object Filters : EditDialog
    data object AddTab : EditDialog
    class EditTab(val tabId: String) : EditDialog
    class DeleteTab(val tabId: String) : EditDialog
    class PanelLayout(val panelId: String) : EditDialog
    class MovePanel(val panelId: String) : EditDialog
    class DeletePanel(val panelId: String) : EditDialog
}

/** [onChange] gets the changed document and, when the change should open one, the id of the tab to show. */
@Composable
fun EditDialogHost(dialog: EditDialog?, document: DashboardDocument, timezone: String, onChange: (DashboardDocument, showTab: String?) -> Unit, onClose: () -> Unit) {
    val messages = LocalMessages.current
    val change = { changed: DashboardDocument -> onChange(changed, null) }
    fun panel(id: String): Panel? = document.panels.find { it.id == id }
    fun tab(id: String): Tab? = document.tabs.find { it.id == id }
    when (dialog) {
        null -> {}
        EditDialog.Settings -> DashboardSettingsDialog(document, timezone, change, onClose)
        EditDialog.Filters -> FiltersDialog(document, timezone, change, onClose)
        EditDialog.AddTab -> TabDialog(document, null, { changed -> onChange(changed, changed.tabs.last().id) }, onClose)
        is EditDialog.EditTab -> tab(dialog.tabId)?.let { TabDialog(document, it, change, onClose) }
        is EditDialog.DeleteTab -> tab(dialog.tabId)?.let { tab ->
            ConfirmDialog(
                messages.deleteTabTitle, messages.deleteTabText(tab.title, tab.panels.size), messages.deleteTab, danger = true,
                onConfirm = {
                    change(document.withoutTab(tab.id))
                    onClose()
                },
                onDismiss = onClose,
            )
        }
        is EditDialog.PanelLayout -> panel(dialog.panelId)?.let { PanelLayoutDialog(document, it, change, onClose) }
        is EditDialog.MovePanel -> panel(dialog.panelId)?.let { MovePanelDialog(document, it, change, onClose) }
        is EditDialog.DeletePanel -> panel(dialog.panelId)?.let { panel ->
            ConfirmDialog(
                messages.deletePanelTitle, messages.deletePanelText(panel.title ?: panel.id), messages.delete, danger = true,
                onConfirm = {
                    change(document.withoutPanel(panel.id))
                    onClose()
                },
                onDismiss = onClose,
            )
        }
    }
}

/** The entries edit mode adds to the menu of [panel]; [onEdit] opens the panel workbench. */
@Composable
fun PanelEditMenu(document: DashboardDocument, panel: Panel, onChange: (DashboardDocument) -> Unit, onEdit: () -> Unit, open: (EditDialog) -> Unit) {
    val messages = LocalMessages.current
    MenuItem(messages.edit, Glyph.EDIT, onClick = onEdit)
    MenuItem(messages.positionAndSize, Glyph.DASHBOARDS) { open(EditDialog.PanelLayout(panel.id)) }
    MenuItem(messages.duplicate, Glyph.COPY) { onChange(document.withPanelDuplicated(panel.id)) }
    // One entry, whatever the number of tabs: the tab is chosen in a dialog.
    if (document.tabs.size > 1) MenuItem(messages.moveToTabChoice, Glyph.CHEVRON_RIGHT) { open(EditDialog.MovePanel(panel.id)) }
    MenuSeparator()
    MenuItem(messages.delete, Glyph.TRASH, danger = true) { open(EditDialog.DeletePanel(panel.id)) }
}

/** The actions on the tab that is shown, after the tabs. A tab without panels is deleted without asking. */
@Composable
fun TabActionsMenu(document: DashboardDocument, tab: Tab, onChange: (DashboardDocument) -> Unit, open: (EditDialog) -> Unit) {
    val messages = LocalMessages.current
    val index = document.tabs.indexOfFirst { it.id == tab.id }
    RowMenu(messages.tabActions) {
        MenuItem(messages.editTab, Glyph.EDIT) { open(EditDialog.EditTab(tab.id)) }
        if (index > 0) MenuItem(messages.moveTabLeft, Glyph.CHEVRON_LEFT) { onChange(document.withTabMoved(tab.id, -1)) }
        if (index < document.tabs.lastIndex) MenuItem(messages.moveTabRight, Glyph.CHEVRON_RIGHT) { onChange(document.withTabMoved(tab.id, 1)) }
        MenuSeparator()
        MenuItem(messages.deleteTab, Glyph.TRASH, danger = true, unavailable = messages.onlyTab.takeIf { document.tabs.size == 1 }) {
            if (tab.panels.isEmpty()) onChange(document.withoutTab(tab.id)) else open(EditDialog.DeleteTab(tab.id))
        }
    }
}
