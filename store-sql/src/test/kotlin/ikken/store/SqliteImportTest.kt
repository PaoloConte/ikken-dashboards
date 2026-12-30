package ikken.store

import io.paoloconte.itsok.getErrorOrNull
import io.paoloconte.itsok.getOrNull
import org.jetbrains.exposed.v1.core.BasicBinaryColumnType
import org.jetbrains.exposed.v1.core.BooleanColumnType
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.ColumnWithTransform
import org.jetbrains.exposed.v1.core.DoubleColumnType
import org.jetbrains.exposed.v1.core.IntegerColumnType
import org.jetbrains.exposed.v1.core.LongColumnType
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.sqlite.SQLiteDataSource
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.time.Instant

/** `import-sqlite` (ADR 0026): an existing SQLite store moves into an empty PostgreSQL one whole, or not at all. */
class SqliteImportTest {
    private val sqlite = TestDatabase.Sqlite()
    private val postgres = TestDatabase.Postgres()
    private val source = sqlite.open()
    private val target = postgres.open()
    private val tables = SchemaUtils.sortTablesByReferences(allTables.toList())
    private val now = Instant.parse("2026-09-22T10:15:30.123Z")

    @AfterTest
    fun close() {
        sqlite.close()
        postgres.close()
    }

    /**
     * One row in every table, every column set. Every text is `x`, so every foreign key finds its row: the tables are
     * filled in the order of their references, and every id is `x` too.
     */
    private fun fillEveryTable() = transaction(source.database) {
        tables.forEach { table -> table.insert { row -> table.columns.forEach { row[it as Column<Any?>] = sample(it) } } }
    }

    private fun sample(column: Column<*>): Any = when (val type = column.columnType) {
        // The one transformed column type of the tables: instants kept as epoch milliseconds.
        is ColumnWithTransform<*, *> -> now
        is TextColumnType -> "x"
        is LongColumnType -> 7L
        is IntegerColumnType -> 7
        is BooleanColumnType -> true
        is DoubleColumnType -> 7.5
        // A shared panel's PNG (ADR 0034); a 0 among the bytes, so the copy is seen to keep them as they are.
        is BasicBinaryColumnType -> byteArrayOf(0, 7, -1)
        else -> error("No sample value for ${column.name}: $type")
    }

    private fun rows(store: SqlStore, table: Table) = transaction(store.database) {
        table.selectAll().map { row -> table.columns.associate { column -> column.name to row[column].let { if (it is ByteArray) it.toList() else it } } }.sortedBy { it.toString() }
    }

    @Test
    fun copiesEveryRowOfEveryTable() {
        fillEveryTable()
        // More than one batch of the copy.
        transaction(source.database) {
            (1..1200).forEach { n ->
                SessionsTable.insert {
                    it[idHash] = "session-$n"
                    it[userId] = "x"
                    it[createdAt] = now
                    it[lastSeenAt] = now
                    it[expiresAt] = now
                }
            }
        }

        val copied = importSqlite(sqlite.file, target).getOrNull()

        assertEquals(tables.associate { it.tableName to if (it == SessionsTable) 1201L else 1L }, copied)
        tables.forEach { assertEquals(rows(source, it), rows(target, it), it.tableName) }
    }

    @Test
    fun aTargetThatIsNotEmptyIsRefusedAndLeftAlone() {
        fillEveryTable()
        transaction(target.database) { FoldersTable.insert { it[id] = "f"; it[name] = "Kept"; it[createdAt] = now } }

        assertEquals(ImportError.TargetNotEmpty("folders"), importSqlite(sqlite.file, target).getErrorOrNull())
        assertEquals(listOf(mapOf("id" to "f", "name" to "Kept", "created_at" to now)), rows(target, FoldersTable))
    }

    @Test
    fun aMissingFileIsNotCreated() {
        val missing = Files.createTempDirectory("ikken-import-test").resolve("ikken.db")
        assertEquals(ImportError.NoSuchFile(missing), importSqlite(missing, target).getErrorOrNull())
        assertFalse(Files.exists(missing))
    }

    @Test
    fun aCopyThatFailsHalfwayLeavesTheTargetEmpty() {
        fillEveryTable()
        // Written behind the store's back, with SQLite's foreign keys off: PostgreSQL refuses it after users are copied.
        SQLiteDataSource().apply { url = "jdbc:sqlite:${sqlite.file}" }.connection.use { connection ->
            connection.createStatement().use {
                it.executeUpdate("INSERT INTO sessions (id_hash, user_id, created_at, last_seen_at, expires_at) VALUES ('orphan', 'nobody', 0, 0, 0)")
            }
        }

        assertFailsWith<Exception> { importSqlite(sqlite.file, target) }
        tables.forEach { assertEquals(emptyList(), rows(target, it), it.tableName) }
    }
}
