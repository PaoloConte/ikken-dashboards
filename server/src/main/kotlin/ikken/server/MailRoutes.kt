package ikken.server

import ikken.core.auth.CoreError
import ikken.core.auth.User
import ikken.core.mail.MailForm
import ikken.core.mail.MailService
import ikken.core.mail.MailSettings
import ikken.shared.MailSettingsDto
import ikken.shared.MailTestResult
import ikken.shared.SaveMailSettingsRequest
import ikken.shared.SendTestMailRequest
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.paoloconte.itsok.getErrorOrNull

/** Email settings of the instance, for admins (ADR 0023). */
internal fun Route.mailRoutes(mail: MailService, authenticated: (suspend RoutingContext.(User) -> Unit) -> Handler) {
    route("/admin/email") {
        get(authenticated { admin -> call.respondResult(mail.settings(admin)) { it.toDto() } })
        put(authenticated { admin ->
            val request = call.receive<SaveMailSettingsRequest>()
            call.respondResult(mail.save(admin, request.toForm(), request.enabled)) { it.toDto() }
        })
        // The mail server's refusal is the answer of a test, not a failure of this API.
        post("/test", authenticated { admin ->
            val request = call.receive<SendTestMailRequest>()
            when (val error = mail.test(admin, request.settings.toForm(), request.recipient).getErrorOrNull()) {
                null -> call.respond(MailTestResult(ok = true))
                is CoreError.MailFailed -> call.respond(MailTestResult(ok = false, error.message))
                else -> call.respondError(error)
            }
        })
    }
}

private fun SaveMailSettingsRequest.toForm() = MailForm(provider, host, port, security, username, password, fromAddress, fromName)

private fun MailSettings.toDto() =
    MailSettingsDto(provider, host, port, security, username, hasPassword = encryptedPassword != null, fromAddress, fromName, enabled, updatedAt)
