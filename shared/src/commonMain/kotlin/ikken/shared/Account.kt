package ikken.shared

import kotlin.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

const val MIN_PASSWORD_LENGTH = 10

@Serializable
enum class Role {
    @SerialName("admin") ADMIN,
    @SerialName("editor") EDITOR,
    @SerialName("viewer") VIEWER,
}

@Serializable
enum class Theme {
    @SerialName("light") LIGHT,
    @SerialName("dark") DARK,
    @SerialName("system") SYSTEM,
}

@Serializable
enum class Language {
    @SerialName("en") EN,
    @SerialName("it") IT,
}

/** A null field means "not chosen": the client falls back to its own default. */
@Serializable
data class Preferences(
    val timezone: String? = null,
    val theme: Theme? = null,
    val language: Language? = null,
)

@Serializable
data class SetupStatus(val required: Boolean)

@Serializable
data class SetupRequest(
    val email: String,
    @SerialName("display_name") val displayName: String,
    val password: String,
)

@Serializable
data class LoginRequest(val email: String, val password: String)

@Serializable
data class UserDto(
    val id: String,
    val email: String,
    @SerialName("display_name") val displayName: String,
    val role: Role,
    val disabled: Boolean,
    @SerialName("created_at") val createdAt: Instant,
    @SerialName("updated_at") val updatedAt: Instant,
    /** False for someone who signs in through the identity provider only (ADR 0035). */
    @SerialName("has_password") val hasPassword: Boolean = true,
    /** Linked to an account of the identity provider (ADR 0035). */
    @SerialName("sso_linked") val ssoLinked: Boolean = false,
)

@Serializable
data class MeResponse(val user: UserDto, val preferences: Preferences)

@Serializable
data class ChangePasswordRequest(
    @SerialName("current_password") val currentPassword: String,
    @SerialName("new_password") val newPassword: String,
)

@Serializable
data class CreateUserRequest(
    val email: String,
    @SerialName("display_name") val displayName: String,
    /** May be left out only on an install with an identity provider (ADR 0035). */
    val password: String? = null,
    val role: Role,
)

@Serializable
data class UpdateUserRequest(
    @SerialName("display_name") val displayName: String,
    val role: Role,
    val disabled: Boolean,
)

@Serializable
data class ResetPasswordRequest(val password: String)

@Serializable
data class CreateTokenRequest(
    val name: String,
    @SerialName("expires_at") val expiresAt: Instant? = null,
)

@Serializable
data class TokenDto(
    val id: String,
    val name: String,
    val prefix: String,
    @SerialName("created_at") val createdAt: Instant,
    @SerialName("last_used_at") val lastUsedAt: Instant? = null,
    @SerialName("expires_at") val expiresAt: Instant? = null,
)

/** Answer of token creation: the only time the clear token is returned. */
@Serializable
data class CreatedTokenResponse(val token: String, val info: TokenDto)

/** What the OAuth consent page shows (milestone M12). [mayAllow] is false for a viewer: MCP is editor+. */
@Serializable
data class OAuthRequestDto(
    @SerialName("client_name") val clientName: String,
    @SerialName("client_host") val clientHost: String,
    @SerialName("redirect_host") val redirectHost: String,
    /** The answer goes to a program on the person's own machine: the page warns. */
    @SerialName("loopback_redirect") val loopbackRedirect: Boolean,
    @SerialName("may_allow") val mayAllow: Boolean,
)

/** Answer of approving or denying an OAuth request: where the browser must go next. */
@Serializable
data class OAuthRedirectResponse(@SerialName("redirect_url") val redirectUrl: String)

/** A connected app: a client the user allowed through OAuth. */
@Serializable
data class OAuthGrantDto(
    val id: String,
    @SerialName("client_name") val clientName: String,
    @SerialName("client_host") val clientHost: String,
    @SerialName("created_at") val createdAt: Instant,
    @SerialName("last_used_at") val lastUsedAt: Instant? = null,
)
