package ikken.store

import ikken.core.share.PanelShare
import ikken.core.share.PngImage
import ikken.core.share.ShareState
import ikken.core.share.ShareStore
import ikken.shared.TimeRange
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import kotlin.time.Instant

class SqlShareStore internal constructor(private val store: SqlStore) : ShareStore {
    override suspend fun insert(share: PanelShare) {
        store.transaction {
            PanelSharesTable.insert {
                it[tokenHash] = share.tokenHash
                it[dashboardId] = share.dashboardId
                it[panelId] = share.panelId
                it[dashboardVersion] = share.dashboardVersion
                it[dashboardTitle] = share.dashboardTitle
                it[panelTitle] = share.panelTitle
                it[state] = encode(share.state)
                it[image] = share.image.bytes
                it[imageWidth] = share.image.width
                it[imageHeight] = share.image.height
                it[createdBy] = share.createdBy
                it[createdAt] = share.createdAt
                it[expiresAt] = share.expiresAt
            }
        }
    }

    override suspend fun findByHash(tokenHash: String): PanelShare? = store.transaction {
        PanelSharesTable.selectAll().where { PanelSharesTable.tokenHash eq tokenHash }.singleOrNull()?.toShare()
    }

    override suspend fun deleteExpired(now: Instant): Int = store.transaction {
        PanelSharesTable.deleteWhere { expiresAt lessEq now }
    }
}

private fun ResultRow.toShare() = PanelShare(
    tokenHash = this[PanelSharesTable.tokenHash],
    dashboardId = this[PanelSharesTable.dashboardId],
    panelId = this[PanelSharesTable.panelId],
    dashboardVersion = this[PanelSharesTable.dashboardVersion],
    dashboardTitle = this[PanelSharesTable.dashboardTitle],
    panelTitle = this[PanelSharesTable.panelTitle],
    state = decode(this[PanelSharesTable.state]),
    image = PngImage(this[PanelSharesTable.image], this[PanelSharesTable.imageWidth], this[PanelSharesTable.imageHeight]),
    createdBy = this[PanelSharesTable.createdBy],
    createdAt = this[PanelSharesTable.createdAt],
    expiresAt = this[PanelSharesTable.expiresAt],
)

private fun encode(state: ShareState): String = JsonObject(
    mapOf(
        "tab_id" to JsonPrimitive(state.tabId),
        "time_range" to Json.encodeToJsonElement(TimeRange.serializer(), state.timeRange),
        "filter_values" to JsonObject(state.filterValues),
        "timezone" to JsonPrimitive(state.timezone),
    ),
).toString()

private fun decode(text: String): ShareState {
    val json = Json.parseToJsonElement(text).jsonObject
    return ShareState(
        tabId = json.getValue("tab_id").jsonPrimitive.content,
        timeRange = Json.decodeFromJsonElement(TimeRange.serializer(), json.getValue("time_range")),
        filterValues = json.getValue("filter_values").jsonObject.toMap<String, JsonElement>(),
        timezone = json.getValue("timezone").jsonPrimitive.content,
    )
}
