package ikken.web.pages

import androidx.compose.runtime.Composable
import ikken.web.LocalMessages
import ikken.web.Route
import ikken.web.Router
import ikken.web.ui.Button
import ikken.web.ui.Page
import ikken.web.ui.PageHeader
import ikken.web.ui.Row

@Composable
fun NotFoundPage() {
    val messages = LocalMessages.current
    Page {
        PageHeader(messages.notFoundTitle, messages.notFoundText)
        Row { Button(messages.backToDashboards) { Router.navigate(Route.HOME.path) } }
    }
}
