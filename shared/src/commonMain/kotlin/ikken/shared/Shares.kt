package ikken.shared

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlin.time.Instant

/**
 * `POST /api/dashboards/{id}/panels/{panelId}/shares` (contract 06 §4d, ADR 0034): the panel of [version] as captured
 * in the browser. [image] is the PNG, base64 (standard alphabet, padded). [timeRange], [filterValues] and [timezone]
 * are the view the picture shows, in the form of [PanelQueryRequest]; they open the dashboard as it was shared.
 */
@Serializable
data class CreatePanelShareRequest(
    val version: Int,
    val image: String,
    @SerialName("time_range") val timeRange: TimeRange,
    @SerialName("filter_values") val filterValues: Map<String, JsonElement> = emptyMap(),
    val timezone: String,
)

/** [url] is the link to paste, `{IKKEN_PUBLIC_URL}/s/{token}`; the token is told only here. */
@Serializable
data class PanelShareResponse(val url: String, @SerialName("expires_at") val expiresAt: Instant)
