package ikken.store

import ikken.core.auth.User
import ikken.core.dashboard.Dashboard
import ikken.core.dashboard.DashboardVersion
import ikken.core.dashboard.VersionInfo
import ikken.core.share.PanelShare
import ikken.core.share.PngImage
import ikken.core.share.ShareState
import ikken.shared.DashboardDocument
import ikken.shared.Layout
import ikken.shared.Panel
import ikken.shared.Preferences
import ikken.shared.Role
import ikken.shared.Tab
import ikken.shared.TextView
import ikken.shared.TimeDefault
import ikken.shared.TimeRange
import ikken.shared.TimeSettings
import ikken.shared.VersionSource
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

class SqlShareStoreOnSqliteTest : SqlShareStoreTest(TestDatabase.Sqlite())

class SqlShareStoreOnPostgresTest : SqlShareStoreTest(TestDatabase.Postgres())

abstract class SqlShareStoreTest(private val database: TestDatabase) {
    private val store = database.open()
    private val now = Instant.parse("2026-11-17T10:15:30.123Z")

    private fun test(body: suspend () -> Unit) = runBlocking {
        store.users.insert(User("u1", "a@example.com", "A", "hash", Role.VIEWER, false, Preferences(), now, now))
        for (id in listOf("d1", "d2")) {
            val document = DashboardDocument(
                schema = 1, title = "Title $id", time = TimeSettings(TimeDefault(last = "7d")),
                tabs = listOf(Tab("main", "Main", panels = listOf(Panel("notes", layout = Layout(0, 0, 12, 2), view = TextView("# $id"))))),
            )
            store.dashboards.insert(
                Dashboard(id, null, "Title $id", currentVersion = 1, createdBy = "u1", createdAt = now, deletedAt = null, deletedBy = null, tabs = emptyList()),
                DashboardVersion(VersionInfo(id, 1, "u1", now, VersionSource.API, message = null, restoredFrom = null), document),
            )
        }
        body()
    }

    @AfterTest
    fun close() = database.close()

    /** Bytes that are not all text, a 0 among them, to see the column keeps them as they are. */
    private val bytes = ByteArray(300) { (it * 7).toByte() }

    private fun share(hash: String, dashboardId: String = "d1", expiresAt: Instant = now + 365.days, panelTitle: String? = "Signups") = PanelShare(
        tokenHash = hash,
        dashboardId = dashboardId,
        panelId = "notes",
        dashboardVersion = 1,
        dashboardTitle = "Revenue",
        panelTitle = panelTitle,
        state = ShareState(
            tabId = "main",
            timeRange = TimeRange.Absolute(now - 1.days, now),
            filterValues = mapOf("plan" to JsonArray(listOf(JsonPrimitive("pro"), JsonPrimitive("ent"))), "country" to JsonNull, "seats" to JsonPrimitive(3)),
            timezone = "Europe/Rome",
        ),
        image = PngImage(bytes, 1200, 630),
        createdBy = "u1",
        createdAt = now,
        expiresAt = expiresAt,
    )

    @Test
    fun aShareRoundTripsWholeByItsHash() = test {
        val share = share("h1")
        store.shares.insert(share)
        val relative = share("h2", panelTitle = null).let { it.copy(state = it.state.copy(timeRange = TimeRange.Last("7d"), filterValues = emptyMap())) }
        store.shares.insert(relative)

        assertEquals(share, store.shares.findByHash("h1"))
        assertEquals(relative, store.shares.findByHash("h2"))
        assertNull(store.shares.findByHash("missing"))
    }

    @Test
    fun expiredSharesAreDeletedAtTheirExpiry() = test {
        store.shares.insert(share("past", expiresAt = now - 1.milliseconds))
        store.shares.insert(share("now", expiresAt = now))
        store.shares.insert(share("later", expiresAt = now + 1.milliseconds))

        assertEquals(2, store.shares.deleteExpired(now))
        assertEquals(listOf(null, null), listOf(store.shares.findByHash("past"), store.shares.findByHash("now")))
        assertEquals("later", store.shares.findByHash("later")?.tokenHash)
        assertEquals(0, store.shares.deleteExpired(now))
    }

    @Test
    fun purgingADashboardDeletesItsShares() = test {
        store.shares.insert(share("of_d1"))
        store.shares.insert(share("of_d2", dashboardId = "d2"))
        store.dashboards.purge("d1")
        assertNull(store.shares.findByHash("of_d1"))
        assertEquals("d2", store.shares.findByHash("of_d2")?.dashboardId)
    }
}
