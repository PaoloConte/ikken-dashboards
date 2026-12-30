package ikken.store

import org.flywaydb.core.Flyway
import org.sqlite.SQLiteDataSource
import java.nio.file.Files
import java.sql.Connection
import kotlin.test.Test
import kotlin.test.assertEquals

/** V12 gives the connections of an instance that was installed before slugs one each (ADR 0024). */
class ConnectionSlugMigrationTest {
    private val file = Files.createTempDirectory("ikken-slug-migration").resolve("ikken.db")
    private val dataSource = SQLiteDataSource().apply { url = "jdbc:sqlite:$file" }

    private fun flyway(target: String) =
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration/sqlite").target(target).load()

    private fun insert(connection: Connection, id: String, name: String, type: String, createdAt: Long) {
        connection.prepareStatement(
            "INSERT INTO connections (id, name, type, settings, secret, created_at, updated_at) VALUES (?, ?, ?, '{}', 'x', ?, ?)",
        ).use {
            it.setString(1, id)
            it.setString(2, name)
            it.setString(3, type)
            it.setLong(4, createdAt)
            it.setLong(5, createdAt)
            it.executeUpdate()
        }
    }

    @Test
    fun `every connection gets a slug of its type and name, and collisions are numbered`() {
        flyway("11").migrate()
        dataSource.connection.use { connection ->
            insert(connection, "79265083-9453-4dbe-bdc0-19e5ebb2791b", "Acme", "clickhouse", createdAt = 1)
            insert(connection, "c2", "Orders (EU west)", "postgres", createdAt = 2)
            // Two names that make the same slug: the older one keeps it, the newer is numbered.
            insert(connection, "c3", "acme", "clickhouse", createdAt = 3)
            // A name with nothing to keep leaves the type alone.
            insert(connection, "c4", "!!!", "postgres", createdAt = 4)
        }

        flyway("12").migrate()

        dataSource.connection.use { connection ->
            val slugs = connection.createStatement().executeQuery("SELECT id, slug FROM connections ORDER BY created_at").use { rows ->
                buildList { while (rows.next()) add(rows.getString(1) to rows.getString(2)) }
            }
            assertEquals(
                listOf(
                    "79265083-9453-4dbe-bdc0-19e5ebb2791b" to "clickhouse-acme",
                    "c2" to "postgres-orders-eu-west",
                    "c3" to "clickhouse-acme-2",
                    "c4" to "postgres",
                ),
                slugs,
            )
        }
    }
}
