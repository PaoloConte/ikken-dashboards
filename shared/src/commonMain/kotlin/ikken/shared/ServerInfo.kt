package ikken.shared

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The header of every `/api` answer that names the release of the server (contract 06 §1): a page built from another
 * release learns from it that the server was updated and it should be reloaded.
 */
const val VERSION_HEADER = "X-Ikken-Version"

/** `GET /api/info` for an anonymous caller. [ssoDisplayName]: the identity provider of the login page, if any (ADR 0035). */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ProductInfo(
    val name: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("sso_display_name") val ssoDisplayName: String? = null,
)

/**
 * `GET /api/info` for an authenticated caller. [versionRetention]: how many versions of a dashboard are kept (ADR 0018),
 * for the version history. [panelSharing]: whether panels can be shared by link, which needs an https public URL
 * (ADR 0034).
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ServerInfo(
    val name: String,
    val version: String,
    @SerialName("version_retention") val versionRetention: Int,
    @SerialName("panel_sharing") val panelSharing: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("sso_display_name") val ssoDisplayName: String? = null,
)
