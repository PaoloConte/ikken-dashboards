package ikken.web

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ikken.shared.ErrorKind
import ikken.shared.FieldError
import ikken.web.ui.Banner
import ikken.web.ui.Tone

/**
 * Submission state of one form. [fieldPaths] are the `errors[].path` values of the API that the form shows on its
 * own fields; a failure that none of them explains is shown by [FormErrorBanner].
 */
class FormState(private vararg val fieldPaths: String) {
    var submitting by mutableStateOf(false)
        private set
    private var failure by mutableStateOf<ApiResult.Failure?>(null)

    /** The text for the error of [path]. */
    @Composable
    fun fieldError(path: String): String? = find(path)?.let { LocalMessages.current.fieldErrorText(it) }

    private fun find(path: String) = failure?.details?.errors?.find { it.path == path }

    /** The error of [path] as the server sent it, for a form that words it in units of its own. */
    fun error(path: String): FieldError? = find(path)

    val errorKind: String?
        get() = failure?.takeIf { fieldPaths.none { path -> find(path) != null } }?.kind

    /** The database's own words for the failure, shown verbatim (contract 07 §7); null for other kinds. */
    val databaseMessage: String?
        get() = failure?.takeIf { it.kind in DATABASE_MESSAGE_KINDS }?.message

    suspend fun <T> submit(call: suspend () -> ApiResult<T>, onSuccess: (T) -> Unit) = submit(call, { false }, onSuccess)

    /** As [submit]; a failure that [handled] answers true for is the caller's (a request to confirm), not the form's. */
    suspend fun <T> submit(call: suspend () -> ApiResult<T>, handled: (ApiResult.Failure) -> Boolean, onSuccess: (T) -> Unit) {
        submitting = true
        when (val result = call()) {
            is ApiResult.Success -> {
                failure = null
                onSuccess(result.value)
            }
            is ApiResult.Failure -> if (handled(result)) failure = null else failure = result
        }
        submitting = false
    }
}

/** Kinds whose `message` is what the database said: shown verbatim (contract 07 §7). */
val DATABASE_MESSAGE_KINDS = setOf(ErrorKind.CONNECTION_FAILED, ErrorKind.CONNECTION_BUSY, ErrorKind.DATABASE_ERROR, ErrorKind.READ_ONLY_VIOLATION)

/** The catalog's text for [error]; the server's English message for a code the catalog lacks. */
fun Messages.fieldErrorText(error: FieldError): String = fieldError(error.code, error.params.mapValues { it.value.content }) ?: error.message

/** What went wrong in the user's language, or in the database's own words for the kinds that carry them. */
fun Messages.failureText(failure: ApiResult.Failure): String =
    failure.message?.takeIf { failure.kind in DATABASE_MESSAGE_KINDS } ?: error(failure.kind)

/** [conflict] replaces the generic text of `409 conflict`, whose meaning depends on the form. */
@Composable
fun FormErrorBanner(form: FormState, conflict: String? = null) {
    val kind = form.errorKind ?: return
    val text = conflict?.takeIf { kind == ErrorKind.CONFLICT } ?: LocalMessages.current.error(kind)
    val databaseMessage = form.databaseMessage
    Banner(
        Tone.DANGER,
        text = databaseMessage ?: text,
        title = text.takeIf { databaseMessage != null },
    )
}
