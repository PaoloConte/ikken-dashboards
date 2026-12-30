package ikken.web.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import ikken.shared.AiModelsResponse
import ikken.shared.AiProvider
import ikken.shared.AiSettingsDto
import ikken.shared.AiTestResult
import ikken.shared.ErrorKind
import ikken.shared.SaveAiSettingsRequest
import ikken.web.Api
import ikken.web.ApiResult
import ikken.web.FormErrorBanner
import ikken.web.FormState
import ikken.web.LocalMessages
import ikken.web.Messages
import ikken.web.ui.Banner
import ikken.web.ui.Button
import ikken.web.ui.ButtonVariant
import ikken.web.ui.Field
import ikken.web.ui.FormActions
import ikken.web.ui.FormColumn
import ikken.web.ui.InputKind
import ikken.web.ui.Page
import ikken.web.ui.PageHeader
import ikken.web.ui.Panel
import ikken.web.ui.Row
import ikken.web.ui.Select
import ikken.web.ui.SelectOption
import ikken.web.ui.Stack
import ikken.web.ui.SubmitForm
import ikken.web.ui.Switch
import ikken.web.ui.Text
import ikken.web.ui.TextArea
import ikken.web.ui.TextInput
import ikken.web.ui.TextStyle
import ikken.web.ui.Toasts
import ikken.web.ui.Tone
import kotlinx.coroutines.launch

/** `/admin/ai` (admin): provider, key and model of the chat, and the domain knowledge of the instance (ADR 0021). */
@Composable
fun AiSettingsPage() {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    var settings by remember { mutableStateOf<ApiResult<AiSettingsDto>?>(null) }
    LaunchedEffect(Unit) { settings = Api.aiSettings() }

    Page {
        PageHeader(messages.ai, messages.aiIntro)
        LoadedContent(settings, onRetry = {
            settings = null
            scope.launch { settings = Api.aiSettings() }
        }) { loaded -> AiSettingsForm(loaded) { settings = ApiResult.Success(it) } }
    }
}

/** The provider's own words, verbatim (contract 07 §7), for the failure that carries them. */
private fun Messages.providerText(failure: ApiResult.Failure): String =
    failure.message?.takeIf { failure.kind == ErrorKind.AI_PROVIDER_ERROR } ?: error(failure.kind)

/** What "Load models" or "Test" answered; both ask the provider with what the form holds, saved or not. */
private sealed interface ProviderAnswer {
    class Models(val count: Int) : ProviderAnswer
    class NoModels(val failure: ApiResult.Failure) : ProviderAnswer
    class Tested(val result: AiTestResult) : ProviderAnswer
    class NotTested(val failure: ApiResult.Failure) : ProviderAnswer
}

private enum class ProviderCall { MODELS, TEST }

@Composable
private fun AiSettingsForm(saved: AiSettingsDto, onSaved: (AiSettingsDto) -> Unit) {
    val messages = LocalMessages.current
    val scope = rememberCoroutineScope()
    val form = remember { FormState("provider", "base_url", "api_key", "model", "fallback_model", "knowledge") }
    var provider by remember(saved) { mutableStateOf(saved.provider) }
    var baseUrl by remember(saved) { mutableStateOf(saved.baseUrl.orEmpty()) }
    var apiKey by remember(saved) { mutableStateOf("") }
    var model by remember(saved) { mutableStateOf(saved.model) }
    var fallbackModel by remember(saved) { mutableStateOf(saved.fallbackModel.orEmpty()) }
    var enabled by remember(saved) { mutableStateOf(saved.enabled) }
    var knowledge by remember(saved) { mutableStateOf(saved.knowledge) }
    var models by remember { mutableStateOf(emptyList<String>()) }
    var calling by remember { mutableStateOf<ProviderCall?>(null) }
    var answer by remember { mutableStateOf<ProviderAnswer?>(null) }

    val custom = provider == AiProvider.CUSTOM
    // Only what the visible controls say: a base URL typed before another provider was chosen is not sent.
    fun visibleBaseUrl() = baseUrl.trim().takeIf { custom && it.isNotEmpty() }

    fun request() =
        SaveAiSettingsRequest(provider, visibleBaseUrl(), apiKey.takeIf { it.isNotEmpty() }, model, fallbackModel.takeIf { it.isNotEmpty() }, enabled, knowledge)

    fun save() {
        answer = null
        scope.launch {
            form.submit({ Api.saveAiSettings(request()) }) {
                // The models offered belong to the provider they were loaded from.
                if (it.provider != saved.provider || it.baseUrl != saved.baseUrl) models = emptyList()
                Toasts.show(messages.changesSaved)
                onSaved(it)
            }
        }
    }

    fun ask(call: ProviderCall) {
        calling = call
        answer = null
        scope.launch {
            val result = if (call == ProviderCall.MODELS) Api.aiModels(request()) else Api.testAi(request())
            if (result is ApiResult.Failure && result.kind == ErrorKind.VALIDATION) {
                // A missing key, base URL or model: shown at its field, like a refused save.
                form.submit({ result }) {}
            } else {
                answer = when (call) {
                    ProviderCall.MODELS -> when (result) {
                        is ApiResult.Success -> (result.value as AiModelsResponse).models.let { models = it; ProviderAnswer.Models(it.size) }
                        is ApiResult.Failure -> ProviderAnswer.NoModels(result)
                    }
                    ProviderCall.TEST -> when (result) {
                        is ApiResult.Success -> ProviderAnswer.Tested(result.value as AiTestResult)
                        is ApiResult.Failure -> ProviderAnswer.NotTested(result)
                    }
                }
            }
            calling = null
        }
    }

    SubmitForm(::save) {
        Stack {
            Banner(Tone.WARNING, messages.aiPrivacyText, messages.aiPrivacyTitle)
            Panel(messages.aiProviderPanel) {
                FormColumn {
                    Field(messages.aiProvider, hint = messages.aiProviderHint, error = form.fieldError("provider")) { field ->
                        Select(field, provider.name, AiProvider.entries.map { SelectOption(it.name, messages.aiProviderName(it)) }) { provider = AiProvider.valueOf(it) }
                    }
                    if (custom) {
                        Field(messages.aiBaseUrl, hint = messages.aiBaseUrlHint, error = form.fieldError("base_url")) { field ->
                            TextInput(field, baseUrl, autocomplete = "off", required = true) { baseUrl = it }
                        }
                    }
                    Field(messages.aiApiKey, hint = messages.aiApiKeyHint, error = form.fieldError("api_key")) { field ->
                        TextInput(
                            field, apiKey, InputKind.PASSWORD, autocomplete = "new-password",
                            placeholder = messages.aiApiKeyStored.takeIf { saved.hasApiKey && provider == saved.provider && visibleBaseUrl() == saved.baseUrl },
                        ) { apiKey = it }
                    }
                    Field(messages.aiModel, hint = messages.aiModelHint, error = form.fieldError("model")) { field ->
                        TextInput(field, model, autocomplete = "off", suggestions = models) { model = it }
                    }
                    Field(messages.aiFallbackModel, hint = messages.aiFallbackModelHint, error = form.fieldError("fallback_model")) { field ->
                        TextInput(field, fallbackModel, autocomplete = "off", suggestions = models) { fallbackModel = it }
                    }
                    Row {
                        Button(messages.aiLoadModels, loading = calling == ProviderCall.MODELS, disabled = form.submitting || calling != null) { ask(ProviderCall.MODELS) }
                        Button(messages.aiTest, loading = calling == ProviderCall.TEST, disabled = form.submitting || calling != null) { ask(ProviderCall.TEST) }
                    }
                    when (val got = answer) {
                        null -> {}
                        is ProviderAnswer.Models -> Banner(Tone.SUCCESS, messages.aiModelsLoaded(got.count))
                        is ProviderAnswer.NoModels -> Banner(Tone.DANGER, messages.providerText(got.failure), messages.aiModelsFailed)
                        is ProviderAnswer.Tested ->
                            if (got.result.ok) Banner(Tone.SUCCESS, messages.aiTestOk)
                            else Banner(Tone.DANGER, got.result.message.orEmpty(), messages.aiTestFailed)
                        is ProviderAnswer.NotTested -> Banner(Tone.DANGER, messages.providerText(got.failure), messages.aiTestFailed)
                    }
                    Switch(messages.aiEnabled, enabled, hint = messages.aiEnabledHint) { enabled = it }
                }
            }
            Panel(messages.aiKnowledgePanel, messages.aiKnowledgeIntro) {
                Field(messages.aiKnowledge, error = form.fieldError("knowledge")) { field -> TextArea(field, knowledge, rows = 12, mono = true) { knowledge = it } }
            }
            FormErrorBanner(form)
            FormActions {
                Button(messages.save, ButtonVariant.PRIMARY, submit = true, loading = form.submitting, disabled = calling != null)
            }
        }
    }
}
