package ikken.store

import ikken.core.auth.User
import ikken.core.dashboard.Dashboard
import ikken.core.dashboard.DashboardEntry
import ikken.core.dashboard.DashboardVersion
import ikken.core.dashboard.Folder
import ikken.core.dashboard.VersionInfo
import ikken.core.dashboard.VersionedDashboard
import ikken.shared.DashboardDocument
import ikken.shared.Layout
import ikken.shared.Panel
import ikken.shared.Preferences
import ikken.shared.Role
import ikken.shared.Tab
import ikken.shared.TabRef
import ikken.shared.TextView
import ikken.shared.TimeDefault
import ikken.shared.TimeSettings
import ikken.shared.VersionSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

class SqlDashboardStoreOnSqliteTest : SqlDashboardStoreTest(TestDatabase.Sqlite())

class SqlDashboardStoreOnPostgresTest : SqlDashboardStoreTest(TestDatabase.Postgres())

private val MAIN_TAB = listOf(TabRef("main", "Main"))

abstract class SqlDashboardStoreTest(private val database: TestDatabase) {
    private val store = database.open()
    private val now = Instant.parse("2026-09-19T10:15:30.123Z")

    private fun test(body: suspend () -> Unit) = runBlocking {
        store.users.insert(User("u1", "a@example.com", "A", "hash", Role.EDITOR, false, Preferences(), now, now))
        body()
    }

    @AfterTest
    fun close() = database.close()

    private fun document(title: String) = DashboardDocument(
        schema = 1,
        title = title,
        time = TimeSettings(TimeDefault(last = "7d")),
        tabs = listOf(Tab("main", "Main", panels = listOf(Panel("notes", layout = Layout(0, 0, 12, 2), view = TextView("# $title"))))),
    )

    private fun version(dashboardId: String, number: Int, title: String = "Title $number") = DashboardVersion(
        VersionInfo(dashboardId, number, "u1", now + number.days, VersionSource.API, message = null, restoredFrom = null),
        document(title),
    )

    private fun dashboard(id: String, title: String = "Title 1", folderId: String? = null) =
        Dashboard(id, folderId, title, currentVersion = 1, createdBy = "u1", createdAt = now, deletedAt = null, deletedBy = null, tabs = listOf(TabRef("main", "Main")))

    private suspend fun insert(id: String, title: String = "Title 1", folderId: String? = null) =
        store.dashboards.insert(dashboard(id, title, folderId), version(id, 1, title))

    @Test
    fun foldersRoundTripWithUniqueNamesAndAreDeletedOnlyWhenEmpty() = test {
        val sales = Folder("f1", "Sales", now)
        assertTrue(store.folders.insert(sales))
        assertFalse(store.folders.insert(sales.copy(id = "f2")))
        assertTrue(store.folders.insert(Folder("f2", "Ops", now)))
        assertEquals(sales, store.folders.findById("f1"))
        assertEquals(listOf("Ops", "Sales"), store.folders.list().map { it.name })
        assertFalse(store.folders.rename("f2", "Sales"))
        assertTrue(store.folders.rename("f2", "Operations"))
        assertTrue(store.folders.rename("f1", "Sales"))
        assertEquals("Operations", store.folders.findById("f2")?.name)

        insert("d1", folderId = "f1")
        store.dashboards.setDeleted("d1", now, "u1")
        assertFalse(store.folders.deleteIfEmpty("f1"))
        store.dashboards.move("d1", "f2")
        assertTrue(store.folders.deleteIfEmpty("f1"))
        assertNull(store.folders.findById("f1"))
        assertEquals("f2", store.dashboards.findById("d1")?.folderId)
        assertFailsWith<Exception> { store.dashboards.move("d1", "no such folder") }
    }

    @Test
    fun dashboardsRoundTripWithTheirFirstVersion() = test {
        val first = DashboardVersion(
            VersionInfo("d1", 1, "u1", now, VersionSource.RESTORE, message = "note", restoredFrom = 1), document("Revenue"),
        )
        store.dashboards.insert(dashboard("d1", "Revenue"), first)
        insert("d2", "Churn")

        assertEquals(dashboard("d1", "Revenue"), store.dashboards.findById("d1"))
        assertEquals(first, store.dashboards.findVersion("d1", 1))
        assertNull(store.dashboards.findById("missing") ?: store.dashboards.findVersion("d1", 2))

        // The message is the one field that changes afterwards, and only on the version named.
        assertTrue(store.dashboards.setVersionMessage("d1", 1, "described later"))
        assertEquals(first.copy(info = first.info.copy(message = "described later")), store.dashboards.findVersion("d1", 1))
        assertTrue(store.dashboards.setVersionMessage("d1", 1, null))
        assertNull(store.dashboards.findVersion("d1", 1)?.info?.message)
        assertFalse(store.dashboards.setVersionMessage("d1", 2, "none") || store.dashboards.setVersionMessage("missing", 1, "none"))
        assertEquals(listOf("Churn", "Revenue"), store.dashboards.list(deleted = false).map { it.dashboard.title })

        // A list entry says who saved the current version, and when.
        store.users.insert(User("u2", "b@example.com", "B", "hash", Role.EDITOR, false, Preferences(), now, now))
        val second = version("d2", 2, "Churn").let { it.copy(info = it.info.copy(authorId = "u2")) }
        // The tabs given with a version are the dashboard's from then on.
        val tabs = listOf(TabRef("overview", "Overview"), TabRef("by_region", "By region"))
        assertTrue(store.dashboards.appendVersion(second, "Churn", tabs, retention = 200))
        assertEquals(tabs, store.dashboards.findById("d2")?.tabs)
        assertEquals(
            listOf(DashboardEntry(dashboard("d2", "Churn").copy(currentVersion = 2, tabs = tabs), now + 2.days, "B"), DashboardEntry(dashboard("d1", "Revenue"), now, "A")),
            store.dashboards.list(deleted = false),
        )

        store.dashboards.setDeleted("d2", now + 1.days, "u1")
        assertEquals(listOf("Revenue"), store.dashboards.list(deleted = false).map { it.dashboard.title })
        assertEquals(
            listOf(dashboard("d2", "Churn").copy(currentVersion = 2, deletedAt = now + 1.days, deletedBy = "u1", tabs = tabs)),
            store.dashboards.list(deleted = true).map { it.dashboard },
        )
        assertEquals(
            setOf("d1", "d2"),
            store.dashboards.listCurrentVersions().map { it.dashboard.id }.toSet(),
        )
        store.dashboards.setDeleted("d2", null, null)
        assertEquals(dashboard("d2", "Churn").copy(currentVersion = 2, tabs = tabs), store.dashboards.findById("d2"))
    }

    @Test
    fun theDocumentIsStoredAsCanonicalJson() = test {
        insert("d1")
        val raw = transaction(store.database) { exec("SELECT document FROM dashboard_versions") { it.next(); it.getString(1) } }
        assertEquals(
            """{"schema":1,"title":"Title 1","time":{"default":{"last":"7d"}},"tabs":[{"id":"main","title":"Main","panels":""" +
                """[{"id":"notes","layout":{"x":0,"y":0,"w":12,"h":2},"view":{"type":"text","markdown":"# Title 1"}}]}]}""",
            raw,
        )
    }

    @Test
    fun aVersionIsAppendedOnlyOnTheCurrentOneOfALiveDashboard() = test {
        insert("d1")
        assertTrue(store.dashboards.appendVersion(version("d1", 2), "Title 2", MAIN_TAB, retention = 200))
        assertEquals(dashboard("d1", "Title 2").copy(currentVersion = 2), store.dashboards.findById("d1"))
        assertEquals(VersionedDashboard(store.dashboards.findById("d1")!!, version("d1", 2)), store.dashboards.listCurrentVersions().single())

        // Stale, ahead, deleted and unknown: nothing changes.
        assertFalse(store.dashboards.appendVersion(version("d1", 2, "Stale"), "Stale", MAIN_TAB, 200))
        assertFalse(store.dashboards.appendVersion(version("d1", 4), "Ahead", MAIN_TAB, 200))
        store.dashboards.setDeleted("d1", now, "u1")
        assertFalse(store.dashboards.appendVersion(version("d1", 3), "Deleted", MAIN_TAB, 200))
        assertFalse(store.dashboards.appendVersion(version("missing", 2), "Missing", MAIN_TAB, 200))
        assertEquals("Title 2", store.dashboards.findById("d1")?.title)
        assertEquals(version("d1", 2), store.dashboards.findVersion("d1", 2))
        assertEquals(listOf(2, 1), store.dashboards.listVersions("d1", before = null, limit = 10).map { it.version })
    }

    @Test
    fun ofConcurrentSavesOnTheSameBaseExactlyOneWins() = test {
        insert("d1")
        // Two stores on one database: each has its own writer thread, so their transactions really run concurrently.
        val stores = listOf(store, database.open())
        val outcomes = coroutineScope {
            (1..20).map { writer ->
                async(Dispatchers.Default) {
                    stores[writer % 2].dashboards.appendVersion(version("d1", 2, "Writer $writer"), "Writer $writer", MAIN_TAB, 200)
                }
            }.awaitAll()
        }
        assertEquals(1, outcomes.count { it })
        val current = store.dashboards.findById("d1")!!
        assertEquals(2, current.currentVersion)
        assertEquals(current.title, store.dashboards.findVersion("d1", 2)?.document?.title)

        // Writers that retry on the new current version lose nothing: every save becomes its own version.
        coroutineScope {
            (1..10).map { writer ->
                async(Dispatchers.Default) {
                    val own = stores[writer % 2].dashboards
                    do {
                        val next = own.findById("d1")!!.currentVersion + 1
                    } while (!own.appendVersion(version("d1", next, "Retry $writer"), "Retry $writer", MAIN_TAB, 200))
                }
            }.awaitAll()
        }
        val versions = store.dashboards.listVersions("d1", null, 100)
        assertEquals((12 downTo 1).toList(), versions.map { it.version })
        assertEquals((1..10).map { "Retry $it" }.toSet(), (3..12).map { store.dashboards.findVersion("d1", it)!!.document.title }.toSet())
    }

    @Test
    fun retentionPrunesTheOldestVersionsAndNeverTheCurrentOne() = test {
        insert("d1")
        insert("d2")
        for (number in 2..6) assertTrue(store.dashboards.appendVersion(version("d1", number), "Title $number", MAIN_TAB, retention = 3))
        assertEquals(listOf(6, 5, 4), store.dashboards.listVersions("d1", null, 10).map { it.version })
        assertEquals(listOf(5, 4), store.dashboards.listVersions("d1", before = 6, limit = 2).map { it.version })
        assertNull(store.dashboards.findVersion("d1", 3))

        assertTrue(store.dashboards.appendVersion(version("d1", 7), "Title 7", MAIN_TAB, retention = 1))
        assertEquals(listOf(7), store.dashboards.listVersions("d1", null, 10).map { it.version })
        assertEquals(version("d1", 7), store.dashboards.listCurrentVersions().single { it.dashboard.id == "d1" }.version)
        // Other dashboards are untouched.
        assertEquals(listOf(1), store.dashboards.listVersions("d2", null, 10).map { it.version })
    }

    @Test
    fun purgeRemovesTheDashboardAndItsVersions() = test {
        insert("d1")
        insert("d2")
        store.dashboards.appendVersion(version("d1", 2), "Title 2", MAIN_TAB, 200)
        store.dashboards.purge("d1")
        assertNull(store.dashboards.findById("d1") ?: store.dashboards.findVersion("d1", 1) ?: store.dashboards.findVersion("d1", 2))
        assertEquals(listOf("d2"), store.dashboards.listCurrentVersions().map { it.dashboard.id })
    }

    @Test
    fun aViewIsOneRowPerUserAndDashboardAndTheLatestComesFirst() = test {
        store.users.insert(User("u2", "b@example.com", "B", "hash", Role.VIEWER, false, Preferences(), now, now))
        listOf("d1", "d2", "d3").forEach { insert(it) }
        store.dashboards.recordView("u1", "d1", now)
        store.dashboards.recordView("u1", "d2", now + 1.days)
        store.dashboards.recordView("u1", "d3", now + 2.days)
        store.dashboards.recordView("u1", "d1", now + 3.days)
        store.dashboards.recordView("u2", "d2", now)

        assertEquals(listOf("d1", "d3", "d2"), store.dashboards.listRecentlyViewed("u1", 10).map { it.id })
        assertEquals(listOf("d1", "d3"), store.dashboards.listRecentlyViewed("u1", 2).map { it.id })
        assertEquals(listOf("d2"), store.dashboards.listRecentlyViewed("u2", 10).map { it.id })

        // A deleted dashboard is left out and comes back with its restore; a purge removes its views.
        store.dashboards.setDeleted("d3", now, "u1")
        assertEquals(listOf("d1", "d2"), store.dashboards.listRecentlyViewed("u1", 10).map { it.id })
        store.dashboards.setDeleted("d3", null, null)
        store.dashboards.purge("d1")
        assertEquals(listOf("d3", "d2"), store.dashboards.listRecentlyViewed("u1", 10).map { it.id })
    }

    @Test
    fun aFavoriteIsOneRowPerUserAndDashboardListedByTitle() = test {
        store.users.insert(User("u2", "b@example.com", "B", "hash", Role.VIEWER, false, Preferences(), now, now))
        mapOf("d1" to "Alpha", "d2" to "Beta", "d3" to "Gamma").forEach { (id, title) -> insert(id, title) }
        store.dashboards.setFavorite("u1", "d3", true)
        store.dashboards.setFavorite("u1", "d1", true)
        store.dashboards.setFavorite("u1", "d1", true)
        store.dashboards.setFavorite("u2", "d2", true)

        assertEquals(listOf("d1", "d3"), store.dashboards.listFavorites("u1").map { it.id })
        assertEquals(listOf("d2"), store.dashboards.listFavorites("u2").map { it.id })
        store.dashboards.setFavorite("u1", "d3", false)
        store.dashboards.setFavorite("u1", "d3", false)
        assertEquals(listOf("d1"), store.dashboards.listFavorites("u1").map { it.id })

        // A deleted dashboard is left out and comes back with its restore; a purge removes its rows.
        store.dashboards.setDeleted("d2", now, "u1")
        assertEquals(emptyList(), store.dashboards.listFavorites("u2"))
        store.dashboards.setDeleted("d2", null, null)
        assertEquals(listOf("d2"), store.dashboards.listFavorites("u2").map { it.id })
        store.dashboards.purge("d2")
        assertEquals(emptyList(), store.dashboards.listFavorites("u2"))
    }

    @Test
    fun authorsAndFoldersMustExist() = test {
        assertFailsWith<Exception> { store.dashboards.insert(dashboard("d1").copy(createdBy = "nobody"), version("d1", 1)) }
        assertFailsWith<Exception> { insert("d1", folderId = "no such folder") }
        // The failed insert left nothing behind.
        assertEquals(emptyList(), store.dashboards.listCurrentVersions())
    }
}
