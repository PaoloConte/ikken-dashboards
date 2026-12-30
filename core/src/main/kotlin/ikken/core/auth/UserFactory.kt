package ikken.core.auth

import ikken.shared.Preferences
import ikken.shared.Role
import io.paoloconte.itsok.Result
import java.util.UUID
import kotlin.time.Clock

/** Validates the input of setup and of user creation and builds the user to insert. */
internal class UserFactory(private val hasher: PasswordHasher, private val clock: Clock) {
    /** A null [password] makes a user who signs in through the identity provider only (ADR 0035). */
    suspend fun create(email: String, displayName: String, password: String?, role: Role): Result<User, CoreError> {
        val normalizedEmail = normalizeEmail(email)
        val errors = emailErrors(normalizedEmail) + nameErrors("display_name", displayName) +
            password?.let { passwordErrors("password", it) }.orEmpty()
        if (errors.isNotEmpty()) return CoreError.Invalid(errors)

        val now = clock.now()
        return User(
            id = UUID.randomUUID().toString(),
            email = normalizedEmail,
            displayName = displayName.trim(),
            passwordHash = password?.let { hasher.hash(it) },
            role = role,
            disabled = false,
            preferences = Preferences(),
            createdAt = now,
            updatedAt = now,
        )
    }
}
