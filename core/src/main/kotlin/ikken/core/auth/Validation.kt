package ikken.core.auth

import ikken.shared.FieldErrors
import ikken.shared.FieldError
import ikken.shared.MAX_NAME_LENGTH
import ikken.shared.MIN_PASSWORD_LENGTH

internal fun normalizeEmail(email: String): String = email.trim().lowercase()

private val EMAIL = Regex("""[^@\s]+@[^@\s]+""")

internal fun emailErrors(normalizedEmail: String, path: String = "email"): List<FieldError> =
    if (EMAIL.matches(normalizedEmail)) emptyList() else listOf(FieldErrors.invalidEmail(path))

/** Names are stored trimmed. */
internal fun nameErrors(path: String, name: String): List<FieldError> =
    if (name.isBlank()) listOf(FieldErrors.blank(path)) else lengthErrors(path, name.trim(), MAX_NAME_LENGTH)

internal fun lengthErrors(path: String, text: String?, max: Int): List<FieldError> =
    if (text != null && text.length > max) listOf(FieldErrors.tooLong(path, max)) else emptyList()

internal fun passwordErrors(path: String, password: String): List<FieldError> =
    if (password.length >= MIN_PASSWORD_LENGTH) emptyList()
    else listOf(FieldErrors.tooShort(path, MIN_PASSWORD_LENGTH))

/** The error of a non-empty list. */
internal fun List<FieldError>.asInvalid(): CoreError.Invalid? = takeIf { it.isNotEmpty() }?.let(CoreError::Invalid)
