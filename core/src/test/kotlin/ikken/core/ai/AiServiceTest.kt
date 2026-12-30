package ikken.core.ai

import ikken.core.auth.AuditLog
import ikken.core.auth.Authorizer
import ikken.core.auth.CoreError
import ikken.core.auth.Fixture
import ikken.core.auth.assertError
import ikken.core.auth.orFail
import ikken.core.auth.test
import ikken.core.connection.Connection
import ikken.core.connection.FakeCipher
import ikken.shared.AiProvider
import ikken.shared.ConnectionSettings
import ikken.shared.FieldErrors
import ikken.shared.MAX_KNOWLEDGE_LENGTH
import ikken.shared.Role
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FakeAiSettingsStore : AiSettingsStore {
    var saved: AiSettings? = null
    override suspend fun find() = saved
    override suspend fun save(settings: AiSettings) {
        saved = settings
    }
}

private class FakeGateway : AiProviderGateway {
    val calls = mutableListOf<AiProviderAccess>()
    var modelsResult: Result<List<String>, CoreError> = Ok(listOf("model-a", "model-b"))
    var testResult: Result<Unit, CoreError> = Ok

    override suspend fun models(access: AiProviderAccess) = modelsResult.also { calls += access }
    override suspend fun test(access: AiProviderAccess) = testResult.also { calls += access }
}

private class FieldAudit : AuditLog {
    val lines = mutableListOf<String>()
    override fun record(event: String, vararg fields: Pair<String, Any?>) {
        lines += "$event ${fields.toList()}"
    }
}

class AiServiceTest {
    private val fixture = Fixture()
    private val cipher = FakeCipher()
    private val gateway = FakeGateway()
    private val audit = FieldAudit()
    private val store = fixture.store.aiSettings
    private val service = AiService(store, fixture.store.connections, cipher, gateway, fixture.clock, Authorizer(), audit)

    @Test
    fun onlyAdminsSeeAndChangeTheSettingsAndEditorsLearnOnlyWhetherTheChatIsOn() = test {
        val admin = fixture.admin()
        val editor = fixture.user(Role.EDITOR)
        val viewer = fixture.user(Role.VIEWER)
        assertEquals(AiSettings.DEFAULT, service.settings(admin).orFail())
        service.settings(editor).assertError(CoreError.Forbidden)
        service.save(editor, AiProvider.ANTHROPIC, null, "sk-1", "m", true, "").assertError(CoreError.Forbidden)
        service.models(editor, AiProvider.OPENAI, null, "k").assertError(CoreError.Forbidden)
        service.test(editor, AiProvider.OPENAI, null, "k", "m").assertError(CoreError.Forbidden)

        assertFalse(service.chatEnabled(editor).orFail())
        service.save(admin, AiProvider.ANTHROPIC, null, "sk-1", "claude-x", enabled = true, knowledge = "").orFail()
        assertTrue(service.chatEnabled(editor).orFail())
        assertTrue(service.chatEnabled(viewer).orFail())
    }

    @Test
    fun theKeyIsStoredEncryptedKeptWhenLeftOutAndNeverLogged() = test {
        val admin = fixture.admin()
        val saved = service.save(admin, AiProvider.OPENAI, null, "sk-secret", " gpt-x ", enabled = true, knowledge = "Revenue is net.").orFail()
        assertEquals(AiSettings(AiProvider.OPENAI, null, "k1:sk-secret", "gpt-x", null, true, "Revenue is net.", fixture.clock.now()), saved)
        assertEquals(saved, store.find())

        val kept = service.save(admin, AiProvider.OPENAI, null, apiKey = null, "gpt-y", enabled = true, knowledge = "").orFail()
        assertEquals("k1:sk-secret", kept.encryptedApiKey)

        assertEquals(2, audit.lines.size)
        assertTrue(audit.lines.all { it.startsWith("ai_settings_updated") && "sk-secret" !in it }, "${audit.lines}")
        assertTrue("(api_key_changed, true)" in audit.lines[0] && "(api_key_changed, false)" in audit.lines[1], "${audit.lines}")
    }

    @Test
    fun aKeyNeverMovesToAnotherProviderOrServer() = test {
        val admin = fixture.admin()
        service.save(admin, AiProvider.OPENAI, null, "sk-openai", "gpt-x", enabled = true, knowledge = "").orFail()
        // Enabled on another provider without a new key: refused, and nothing changed.
        service.save(admin, AiProvider.OPENROUTER, null, null, "gpt-x", enabled = true, knowledge = "")
            .assertError(CoreError.Invalid(listOf(FieldErrors.requiredWhen("api_key", "enabled", "true"))))
        assertEquals(AiProvider.OPENAI, store.find()!!.provider)

        assertNull(service.save(admin, AiProvider.OPENROUTER, null, null, "gpt-x", enabled = false, knowledge = "").orFail().encryptedApiKey)

        service.save(admin, AiProvider.CUSTOM, "http://a.example/v1/", "key-a", "m", enabled = true, knowledge = "").orFail()
        val moved = service.save(admin, AiProvider.CUSTOM, "http://b.example/v1", null, "m", enabled = true, knowledge = "").orFail()
        assertEquals("http://b.example/v1" to null, moved.baseUrl to moved.encryptedApiKey)
    }

    @Test
    fun invalidSettingsAreRefused() = test {
        val admin = fixture.admin()
        suspend fun errors(provider: AiProvider, baseUrl: String?, apiKey: String?, model: String, enabled: Boolean, knowledge: String = "") =
            (service.save(admin, provider, baseUrl, apiKey, model, enabled, knowledge) as CoreError.Invalid).errors

        assertEquals(listOf(FieldErrors.requiredWhen("base_url", "provider", "custom")), errors(AiProvider.CUSTOM, " ", null, "m", false))
        assertEquals(listOf(FieldErrors.invalidUrl("base_url")), errors(AiProvider.CUSTOM, "ftp://x", null, "m", false))
        assertEquals(listOf(FieldErrors.invalidUrl("base_url")), errors(AiProvider.CUSTOM, "not a url", null, "m", false))
        assertEquals(listOf(FieldErrors.notAllowedWhen("base_url", "provider", "anthropic")), errors(AiProvider.ANTHROPIC, "https://x.example", null, "m", false))
        assertEquals(listOf(FieldErrors.blank("api_key")), errors(AiProvider.ANTHROPIC, null, " ", "m", false))
        assertEquals(
            listOf(FieldErrors.requiredWhen("model", "enabled", "true"), FieldErrors.requiredWhen("api_key", "enabled", "true")),
            errors(AiProvider.ANTHROPIC, null, null, " ", true),
        )
        assertEquals(listOf(FieldErrors.tooLong("knowledge", MAX_KNOWLEDGE_LENGTH)), errors(AiProvider.ANTHROPIC, null, null, "", false, "x".repeat(MAX_KNOWLEDGE_LENGTH + 1)))
        assertNull(store.find())

        // A custom server may have no key; the knowledge alone can be saved with the chat off.
        service.save(admin, AiProvider.CUSTOM, "http://localhost:11434/v1", null, "llama", enabled = true, knowledge = "").orFail()
        service.save(admin, AiProvider.ANTHROPIC, null, null, "", enabled = false, knowledge = "x".repeat(MAX_KNOWLEDGE_LENGTH)).orFail()
    }

    @Test
    fun modelsAndTestCallTheProviderOfTheFormAndTheStoredKeyOnlyGoesToItsOwnServer() = test {
        val admin = fixture.admin()
        // Nothing saved: what the form holds is enough, and a provider other than custom needs a key.
        service.models(admin, AiProvider.OPENROUTER, null, null).assertError(CoreError.Invalid(listOf(FieldErrors.required("api_key"))))
        assertEquals(listOf("model-a", "model-b"), service.models(admin, AiProvider.OPENROUTER, null, "sk-typed").orFail())
        assertEquals(listOf(AiProvider.OPENROUTER, "sk-typed"), gateway.calls.single().let { listOf(it.provider, it.apiKey?.value) })
        assertNull(store.find())
        service.models(admin, AiProvider.CUSTOM, null, null).assertError(CoreError.Invalid(listOf(FieldErrors.requiredWhen("base_url", "provider", "custom"))))

        // Saved: without a typed key the stored one is used — for the same provider and base URL only.
        service.save(admin, AiProvider.OPENROUTER, null, "sk-or", "", enabled = false, knowledge = "").orFail()
        service.models(admin, AiProvider.OPENROUTER, null, null).orFail()
        assertEquals("sk-or", gateway.calls.last().apiKey?.value)
        service.models(admin, AiProvider.OPENAI, null, null).assertError(CoreError.Invalid(listOf(FieldErrors.required("api_key"))))
        service.models(admin, AiProvider.CUSTOM, "http://localhost:11434/v1", null).orFail()
        assertNull(gateway.calls.last().apiKey)

        service.test(admin, AiProvider.OPENROUTER, null, null, " ").assertError(CoreError.Invalid(listOf(FieldErrors.required("model"))))
        service.test(admin, AiProvider.OPENROUTER, null, null, "vendor/model").orFail()
        assertEquals(listOf("vendor/model", "sk-or"), gateway.calls.last().let { listOf(it.model, it.apiKey?.value) })

        gateway.testResult = CoreError.AiProviderFailed("HTTP 401: No auth credentials found")
        service.test(admin, AiProvider.OPENROUTER, null, null, "vendor/model").assertError(CoreError.AiProviderFailed("HTTP 401: No auth credentials found"))

        cipher.key = "k2"
        assertTrue((service.models(admin, AiProvider.OPENROUTER, null, null) as CoreError.AiProviderFailed).message.startsWith("The stored API key cannot be decrypted"))
    }

    @Test
    fun domainKnowledgeIsTheInstanceTextAndThatOfTheConnectionsThatHaveOne() = test {
        val admin = fixture.admin()
        val editor = fixture.user(Role.EDITOR)
        assertEquals(DomainKnowledge("", emptyList()), service.domainKnowledge(editor).orFail())

        service.save(admin, AiProvider.ANTHROPIC, null, null, "", enabled = false, knowledge = "Weeks start on Monday.").orFail()
        val now = fixture.clock.now()
        fun connection(id: String, name: String, knowledge: String?) =
            Connection(id, name, "fake-$id", "fake", ConnectionSettings("h", 1, "d", "u"), "k1:pw", null, null, now, now, knowledge)
        fixture.store.connections.insert(connection("c1", "Warehouse", "orders.amount is in cents."))
        fixture.store.connections.insert(connection("c2", "Events", null))

        assertEquals(
            DomainKnowledge("Weeks start on Monday.", listOf(ConnectionKnowledge("fake-c1", "Warehouse", "orders.amount is in cents."))),
            service.domainKnowledge(editor).orFail(),
        )
        val viewer = fixture.user(Role.VIEWER)
        service.domainKnowledge(viewer).assertError(CoreError.Forbidden)

        // The chat gives every role the knowledge of the connections of the dashboard they look at, named by a slug
        // or by an id, as a document may do either (ADR 0024).
        fixture.store.connections.insert(connection("c3", "Billing", "Invoices are monthly."))
        val billing = DomainKnowledge("Weeks start on Monday.", listOf(ConnectionKnowledge("fake-c3", "Billing", "Invoices are monthly.")))
        assertEquals(billing, service.chatKnowledge(viewer, setOf("c2", "c3")).orFail())
        assertEquals(billing, service.chatKnowledge(viewer, setOf("fake-c2", "fake-c3")).orFail())
    }

    @Test
    fun theChatGetsTheProviderAccessOnlyWhileItIsOn() = test {
        val admin = fixture.admin()
        val viewer = fixture.user(Role.VIEWER)
        service.chatAccess(viewer).assertError(CoreError.ChatUnavailable(CoreError.ChatUnavailable.Reason.NOT_CONFIGURED))
        service.save(admin, AiProvider.ANTHROPIC, null, "sk-1", "claude-x", enabled = false, knowledge = "").orFail()
        service.chatAccess(viewer).assertError(CoreError.ChatUnavailable(CoreError.ChatUnavailable.Reason.NOT_CONFIGURED))

        service.save(admin, AiProvider.ANTHROPIC, null, null, "claude-x", enabled = true, knowledge = "").orFail()
        assertEquals(listOf(AiProvider.ANTHROPIC, "sk-1", "claude-x"), service.chatAccess(viewer).orFail().let { listOf(it.provider, it.apiKey?.value, it.model) })
    }
}
