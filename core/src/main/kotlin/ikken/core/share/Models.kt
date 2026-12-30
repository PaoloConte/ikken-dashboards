package ikken.core.share

import ikken.shared.TimeRange
import io.paoloconte.itsok.ItsOk
import kotlinx.serialization.json.JsonElement
import kotlin.time.Instant

/**
 * The view a shared picture shows (ADR 0034): the panel's tab, the time range, the filter values (filter name → wire
 * value, as in `PanelQueryRequest`) and the sharer's time zone. Kept to open the dashboard as it was; never re-run.
 */
data class ShareState(
    val tabId: String,
    val timeRange: TimeRange,
    val filterValues: Map<String, JsonElement>,
    val timezone: String,
)

/** A PNG whose signature and `IHDR` were read: [width] and [height] in pixels. */
class PngImage(val bytes: ByteArray, val width: Int, val height: Int) {
    override fun equals(other: Any?) =
        other is PngImage && width == other.width && height == other.height && bytes.contentEquals(other.bytes)

    override fun hashCode() = bytes.contentHashCode()

    override fun toString() = "PngImage(${width}x$height, ${bytes.size} bytes)"

    companion object {
        private val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        private const val IHDR_LENGTH = 13

        /**
         * [bytes] when they start with the PNG signature and an `IHDR` chunk (PNG specification §5.2, §11.2.2); null
         * otherwise. The rest of the file is not decoded.
         */
        fun read(bytes: ByteArray): PngImage? {
            if (bytes.size < SIGNATURE.size + 8 + IHDR_LENGTH) return null
            if (!bytes.copyOfRange(0, SIGNATURE.size).contentEquals(SIGNATURE)) return null
            if (bytes.int(8) != IHDR_LENGTH || bytes.decodeToString(12, 16) != "IHDR") return null
            val width = bytes.int(16)
            val height = bytes.int(20)
            // Zero, or over 2^31 - 1 (negative as an Int), is not a valid PNG dimension.
            return if (width <= 0 || height <= 0) null else PngImage(bytes, width, height)
        }

        private fun ByteArray.int(at: Int): Int =
            (this[at].toInt() and 0xFF shl 24) or (this[at + 1].toInt() and 0xFF shl 16) or
                (this[at + 2].toInt() and 0xFF shl 8) or (this[at + 3].toInt() and 0xFF)
    }
}

/**
 * One panel snapshot shared by link (ADR 0034). [tokenHash] is the SHA-256 of the token; the titles are those of the
 * time of sharing ([panelTitle] null for a panel without one).
 */
data class PanelShare(
    val tokenHash: String,
    val dashboardId: String,
    val panelId: String,
    val dashboardVersion: Int,
    val dashboardTitle: String,
    val panelTitle: String?,
    val state: ShareState,
    val image: PngImage,
    val createdBy: String,
    val createdAt: Instant,
    val expiresAt: Instant,
) : ItsOk<PanelShare>

/** The answer to a share: [url] carries the token, told only here. */
data class CreatedShare(val url: String, val expiresAt: Instant) : ItsOk<CreatedShare>

/** What the browser sends to share a panel of [version]; [image] is the decoded PNG. */
class ShareRequest(
    val version: Int,
    val image: ByteArray,
    val timeRange: TimeRange,
    val filterValues: Map<String, JsonElement>,
    val timezone: String,
)

interface ShareStore {
    suspend fun insert(share: PanelShare)
    suspend fun findByHash(tokenHash: String): PanelShare?

    /** Deletes the shares that expired at or before [now]; returns how many. */
    suspend fun deleteExpired(now: Instant): Int
}
