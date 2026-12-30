package ikken.web.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import ikken.shared.ServerInfo
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.LocalMessages
import ikken.web.ui.Dialog
import ikken.web.ui.ProductName
import ikken.web.ui.Stack
import ikken.web.ui.Text
import ikken.web.ui.TextStyle

/** Version of the server and the origin of the name (contract 07 §9, same text as README.md). */
@Composable
fun AboutDialog(onDismiss: () -> Unit) {
    val messages = LocalMessages.current
    var info by remember { mutableStateOf<ServerInfo?>(null) }
    LaunchedEffect(Unit) { info = (Api.info() as? ApiResult.Success)?.value }
    Dialog(messages.aboutTitle, messages.close, onDismiss) {
        Stack {
            ProductName()
            // The line keeps its height while the version loads.
            Text(info?.let { messages.version(it.version) } ?: " ", TextStyle.MONO)
            Text(messages.nameOrigin, TextStyle.SECONDARY)
        }
    }
}
