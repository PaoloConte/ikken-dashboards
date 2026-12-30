package ikken.server

import ikken.shared.AiModelsResponse
import ikken.shared.AiProvider
import ikken.shared.AiSettingsDto
import ikken.shared.AiTestResult
import ikken.shared.ChatStatus
import ikken.shared.ConnectionDto
import ikken.shared.ErrorKind
import ikken.shared.SaveAiSettingsRequest
import ikken.shared.SaveConnectionRequest
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.request.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AiSettingsTest {
    @Test
    fun adminsManageTheSettingsTheKeyIsNeverReturnedAndTheOthersLearnOnlyWhetherTheChatIsOn() = testApplication {
        val world = world()
        val defaults = world.admin.get("/api/admin/ai").body<AiSettingsDto>()
        assertEquals(AiSettingsDto(AiProvider.ANTHROPIC, null, hasApiKey = false, model = "", enabled = false, knowledge = ""), defaults)
        assertEquals(ChatStatus(false), world.editor.get("/api/chat/status").body<ChatStatus>())

        val request = SaveAiSettingsRequest(AiProvider.ANTHROPIC, apiKey = "sk-very-secret", model = "claude-x", enabled = true, knowledge = "Weeks start on Monday.")
        val saved = world.admin.send(HttpMethod.Put, "/api/admin/ai", request)
        assertFalse("sk-very-secret" in saved.bodyAsText())
        assertNotNull(saved.body<AiSettingsDto>().updatedAt)
        val read = world.admin.get("/api/admin/ai")
        assertFalse("sk-very-secret" in read.bodyAsText())
        assertEquals(saved.body<AiSettingsDto>(), read.body<AiSettingsDto>())
        assertEquals(listOf(true, true), read.body<AiSettingsDto>().let { listOf(it.hasApiKey, it.enabled) })

        // Without api_key the stored one stays.
        assertTrue(world.admin.send(HttpMethod.Put, "/api/admin/ai", request.copy(apiKey = null, model = "claude-y")).body<AiSettingsDto>().hasApiKey)

        assertEquals(ChatStatus(true), world.editor.get("/api/chat/status").body<ChatStatus>())
        assertEquals(ChatStatus(true), world.viewer.get("/api/chat/status").body<ChatStatus>())
        for (browser in listOf(world.editor, world.viewer)) {
            browser.get("/api/admin/ai").assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
            browser.send(HttpMethod.Put, "/api/admin/ai", request).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
            browser.send(HttpMethod.Post, "/api/admin/ai/models", SaveAiSettingsRequest(AiProvider.OPENAI, apiKey = "k")).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
            browser.send(HttpMethod.Post, "/api/admin/ai/test", SaveAiSettingsRequest(AiProvider.OPENAI, apiKey = "k", model = "m")).assertError(HttpStatusCode.Forbidden, ErrorKind.FORBIDDEN)
        }

        world.admin.send(HttpMethod.Put, "/api/admin/ai", SaveAiSettingsRequest(AiProvider.OPENAI, baseUrl = "https://x.example/v1"))
            .assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)
    }

    @Test
    fun modelsAndTestTalkToTheConfiguredProvider() = testApplication {
        val world = world()
        world.admin.send(HttpMethod.Post, "/api/admin/ai/models", SaveAiSettingsRequest(AiProvider.OPENAI)).assertError(HttpStatusCode.BadRequest, ErrorKind.VALIDATION)

        var keyIsRight = true
        val seenKeys = mutableListOf<String?>()
        val provider = embeddedServer(Netty, port = 0, host = "127.0.0.1") {
            routing {
                get("/v1/models") {
                    seenKeys += call.request.header("Authorization")
                    call.respondText("""{"data":[{"id":"llama-a"},{"id":"llama-b"}]}""", ContentType.Application.Json)
                }
                post("/v1/chat/completions") {
                    if (keyIsRight) call.respondText("""{"choices":[{"message":{"role":"assistant","content":"OK"},"finish_reason":"stop"}]}""", ContentType.Application.Json)
                    else call.respondText("""{"error":{"message":"Incorrect API key provided"}}""", ContentType.Application.Json, HttpStatusCode.Unauthorized)
                }
            }
        }.start(wait = false)
        try {
            val port = runBlocking { provider.engine.resolvedConnectors().first().port }
            val settings = SaveAiSettingsRequest(AiProvider.CUSTOM, baseUrl = "http://127.0.0.1:$port/v1", apiKey = "local-key", model = "llama-a")
            // Before anything is saved: the form's own values, the typed key included.
            assertEquals(AiModelsResponse(listOf("llama-a", "llama-b")), world.admin.send(HttpMethod.Post, "/api/admin/ai/models", settings).body<AiModelsResponse>())
            assertEquals(listOf<String?>("Bearer local-key"), seenKeys)
            assertEquals(false, world.admin.get("/api/admin/ai").body<AiSettingsDto>().hasApiKey)

            // Saved: a form without a key uses the stored one.
            world.admin.send(HttpMethod.Put, "/api/admin/ai", settings).body<AiSettingsDto>()
            val keyless = settings.copy(apiKey = null)
            world.admin.send(HttpMethod.Post, "/api/admin/ai/models", keyless).body<AiModelsResponse>()
            assertEquals(listOf<String?>("Bearer local-key", "Bearer local-key"), seenKeys)
            assertEquals(AiTestResult(ok = true), world.admin.send(HttpMethod.Post, "/api/admin/ai/test", keyless).body<AiTestResult>())

            keyIsRight = false
            assertEquals(
                AiTestResult(ok = false, "HTTP 401: Incorrect API key provided"),
                world.admin.send(HttpMethod.Post, "/api/admin/ai/test", keyless).body<AiTestResult>(),
            )

            // A server without a models endpoint: the form falls back to free text. Another base URL never gets the stored key.
            seenKeys.clear()
            world.admin.send(HttpMethod.Post, "/api/admin/ai/models", keyless.copy(baseUrl = "http://127.0.0.1:$port/other"))
                .assertError(HttpStatusCode.BadGateway, ErrorKind.AI_PROVIDER_ERROR)
        } finally {
            provider.stop(gracePeriodMillis = 0, timeoutMillis = 500)
        }
    }

    @Test
    fun theKnowledgeOfAConnectionIsForAdminsOnly() = testApplication {
        val world = world()
        assertNull(world.connection.knowledge)
        val request = SaveConnectionRequest(world.connection.name, world.connection.type, world.connection.settings!!, knowledge = "orders.amount is in cents.")
        val updated = world.admin.send(HttpMethod.Put, "/api/connections/${world.connection.id}", request).body<ConnectionDto>()
        assertEquals("orders.amount is in cents.", updated.knowledge)
        assertEquals(listOf(updated), world.admin.get("/api/connections").body<List<ConnectionDto>>())

        val forEditors = world.editor.get("/api/connections")
        assertFalse("cents" in forEditors.bodyAsText())
        assertEquals(listOf(ConnectionDto(updated.id, updated.name, updated.slug, updated.type)), forEditors.body<List<ConnectionDto>>())

        // A save without the field removes it, like every other field of the body.
        assertNull(world.admin.send(HttpMethod.Put, "/api/connections/${world.connection.id}", request.copy(knowledge = null)).body<ConnectionDto>().knowledge)
    }
}
