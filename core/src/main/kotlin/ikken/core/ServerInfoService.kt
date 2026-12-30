package ikken.core

import ikken.shared.ProductInfo
import ikken.shared.ServerInfo

/**
 * [panelSharing]: whether the install can share panels by link (ADR 0034). [ssoDisplayName]: the name of the identity
 * provider people can sign in with, if any (ADR 0035).
 */
class ServerInfoService(
    private val version: String,
    private val versionRetention: Int,
    private val panelSharing: Boolean = false,
    private val ssoDisplayName: String? = null,
) {
    /** What anyone may know. */
    fun productInfo() = ProductInfo(NAME, ssoDisplayName)

    fun info(): ServerInfo = ServerInfo(
        name = NAME, version = version, versionRetention = versionRetention, panelSharing = panelSharing, ssoDisplayName = ssoDisplayName,
    )

    private companion object {
        const val NAME = "Ikken"
    }
}
