package ikken.server

import ikken.core.ai.AiService
import ikken.core.ai.AiSettings
import ikken.core.auth.CoreError
import ikken.core.auth.User
import ikken.shared.AiModelsResponse
import ikken.shared.AiSettingsDto
import ikken.shared.AiTestResult
import ikken.shared.ChatStatus
import ikken.shared.SaveAiSettingsRequest
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.paoloconte.itsok.getErrorOrNull

/** AI settings of the instance, for admins, and what everyone else may know of them (ADR 0021). */
internal fun Route.aiRoutes(ai: AiService, authenticated: (suspend RoutingContext.(User) -> Unit) -> Handler) {
    route("/admin/ai") {
        get(authenticated { admin -> call.respondResult(ai.settings(admin)) { it.toDto() } })
        put(authenticated { admin ->
            val request = call.receive<SaveAiSettingsRequest>()
            val saved = ai.save(
                admin, request.provider, request.baseUrl, request.apiKey, request.model, request.enabled, request.knowledge, request.fallbackModel,
            )
            call.respondResult(saved) { it.toDto() }
        })
        // Both work on what the form holds, saved or not (`enabled` and `knowledge` are ignored). A provider without a
        // models endpoint answers `ai_provider_error`: the form then takes the model as free text.
        post("/models", authenticated { admin ->
            val form = call.receive<SaveAiSettingsRequest>()
            call.respondResult(ai.models(admin, form.provider, form.baseUrl, form.apiKey)) { AiModelsResponse(it) }
        })
        // The provider's refusal is the answer of a test, not a failure of this API.
        post("/test", authenticated { admin ->
            val form = call.receive<SaveAiSettingsRequest>()
            when (val error = ai.test(admin, form.provider, form.baseUrl, form.apiKey, form.model).getErrorOrNull()) {
                null -> call.respond(AiTestResult(ok = true))
                is CoreError.AiProviderFailed -> call.respond(AiTestResult(ok = false, error.message))
                else -> call.respondError(error)
            }
        })
    }
    get("/chat/status", authenticated { user -> call.respondResult(ai.chatEnabled(user)) { ChatStatus(it) } })
}

private fun AiSettings.toDto() =
    AiSettingsDto(provider, baseUrl, hasApiKey = encryptedApiKey != null, model, fallbackModel, enabled, knowledge, updatedAt)
