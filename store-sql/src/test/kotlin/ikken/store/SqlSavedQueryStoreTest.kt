package ikken.store

import ikken.core.auth.User
import ikken.core.savedquery.SavedQuery
import ikken.core.savedquery.SavedQueryContent
import ikken.shared.BarView
import ikken.shared.LineView
import ikken.shared.ResultView
import ikken.shared.TimeRange
import ikken.shared.ValueFormat
import ikken.shared.DonutView
import ikken.shared.FormatKind
import ikken.shared.Legend
import ikken.shared.LegendPosition
import ikken.shared.Preferences
import ikken.shared.Role
import ikken.shared.TableView
import ikken.shared.VariableType
import ikken.shared.VariableValue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.flywaydb.core.Flyway
import org.sqlite.SQLiteDataSource
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

class SqlSavedQueryStoreOnSqliteTest : SqlSavedQueryStoreTest(TestDatabase.Sqlite()) {
    @Test
    fun queriesSavedBeforeVersion7KeepTheirViewAndGetTheDefaultRange() = runBlocking {
        val file = Files.createTempDirectory("ikken-saved-query-migration-test").resolve("ikken.db")
        val dataSource = SQLiteDataSource().apply { url = "jdbc:sqlite:$file" }
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration/sqlite").target("6").load().migrate()
        dataSource.connection.use { connection ->
            connection.createStatement().use {
                it.executeUpdate("INSERT INTO users (id, email, display_name, password_hash, role, disabled, created_at, updated_at) VALUES ('u1', 'a@example.com', 'A', 'h', 'editor', 0, 0, 0)")
                for ((id, view) in listOf("q1" to """{"type":"table","page_size":50}""", "q2" to """{"type":"bar","x":"plan","y":["n"],"stacked":true}""")) {
                    it.executeUpdate("INSERT INTO saved_queries (id, owner_id, name, connection_id, sql, variables, view, created_at, updated_at) VALUES ('$id', 'u1', '$id', 'c1', 'SELECT 1', '[]', '$view', 0, 0)")
                }
            }
        }

        val migrated = SqlStore.openSqlite(file).savedQueries.listByOwner("u1").map { it.content }
        assertEquals(listOf(TimeRange.Last("7d"), TimeRange.Last("7d")), migrated.map { it.timeRange })
        assertEquals(listOf(TableView(pageSize = 50), TableView()), migrated.map { it.table })
        assertEquals(listOf(null, BarView("plan", listOf("n"), stacked = true)), migrated.map { it.chart })
        assertEquals(listOf(TableView(pageSize = 50), BarView("plan", listOf("n"), stacked = true)), migrated.map { it.view })
    }
}

class SqlSavedQueryStoreOnPostgresTest : SqlSavedQueryStoreTest(TestDatabase.Postgres())

abstract class SqlSavedQueryStoreTest(private val database: TestDatabase) {
    private val store = database.open()
    private val queries = store.savedQueries
    private val now = Instant.parse("2026-09-19T10:15:30.123Z")

    private val content = SavedQueryContent(
        name = "Signups",
        connectionId = "c1",
        sql = "SELECT plan, count(*) AS n\nFROM signups WHERE plan = ANY({{plan}}) AND seats > {{seats}}\n",
        variables = listOf(
            VariableValue("plan", VariableType.STRING, list = true, JsonArray(listOf(JsonPrimitive("pro"), JsonPrimitive("ent")))),
            VariableValue("seats", VariableType.INT, value = JsonNull),
        ),
        timeRange = TimeRange.Absolute(now, now + 1.days),
        shown = ResultView.TABLE,
        table = TableView(pageSize = 10),
        chart = BarView(x = "plan", y = listOf("n"), stacked = true, legend = Legend(position = LegendPosition.TOP)),
    )

    private fun test(body: suspend () -> Unit) = runBlocking {
        for (id in listOf("u1", "u2")) store.users.insert(User(id, "$id@example.com", id, "hash", Role.EDITOR, false, Preferences(), now, now))
        body()
    }

    @AfterTest
    fun close() = database.close()

    @Test
    fun queriesRoundTripPerOwner() = test {
        val query = SavedQuery("q1", "u1", content, now, now)
        assertTrue(queries.insert(query))
        assertTrue(queries.insert(SavedQuery("q2", "u1", content.copy(name = "Accounts", variables = emptyList(), chart = null), now, now)))
        assertTrue(queries.insert(query.copy(id = "q3", ownerId = "u2")))

        assertEquals(query, queries.findById("q1"))
        assertNull(queries.findById("missing"))
        assertEquals(listOf("q2", "q1"), queries.listByOwner("u1").map { it.id })
        assertEquals(listOf("q3"), queries.listByOwner("u2").map { it.id })
        assertEquals(mapOf("u1" to 2, "u2" to 1), queries.countByOwner(setOf("c1", "postgres-one")))
        assertEquals(emptyMap(), queries.countByOwner(setOf("c2")))

        queries.delete("q1")
        assertNull(queries.findById("q1"))
        assertEquals(listOf("q3"), queries.listByOwner("u2").map { it.id })
    }

    @Test
    fun aNameIsUniquePerOwnerAndAnUpdateReplacesTheContent() = test {
        val query = SavedQuery("q1", "u1", content, now, now)
        queries.insert(query)
        queries.insert(query.copy(id = "q2", content = content.copy(name = "Accounts")))
        assertFalse(queries.insert(query.copy(id = "q3")))
        assertTrue(queries.insert(query.copy(id = "q3", ownerId = "u2")))

        val later = now + 1.days
        assertFalse(queries.update("q2", content, later))
        assertEquals("Accounts", queries.findById("q2")?.content?.name)

        val changed = SavedQueryContent("Signups", "c2", "SELECT 1", emptyList(), TimeRange.Last("30d"), ResultView.CHART, TableView(pageSize = 50), LineView("t", listOf("n")))
        assertTrue(queries.update("q1", changed, later))
        assertEquals(query.copy(content = changed, updatedAt = later), queries.findById("q1"))
        assertTrue(queries.update("missing", changed, later))
        assertNull(queries.findById("missing"))
    }

    @Test
    fun aDonutIsKeptLikeTheOtherCharts() = test {
        val donut = content.copy(shown = ResultView.CHART, chart = DonutView("plan", "n", colors = mapOf("pro" to "teal"), format = ValueFormat(FormatKind.NUMBER, decimals = 0)))
        assertTrue(queries.insert(SavedQuery("q1", "u1", donut, now, now)))
        assertEquals(donut, queries.findById("q1")?.content)
    }

    @Test
    fun theOwnerMustExist() = test {
        assertFailsWith<Exception> { queries.insert(SavedQuery("q1", "nobody", content, now, now)) }
    }
}
