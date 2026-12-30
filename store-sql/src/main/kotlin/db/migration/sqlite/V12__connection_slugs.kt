package db.migration.sqlite

import ikken.shared.connectionSlug
import org.flywaydb.core.api.migration.BaseJavaMigration
import org.flywaydb.core.api.migration.Context

/**
 * The slug of every connection that exists, made from its type and its name with the same function the form uses
 * (ADR 0024). SQLite cannot add a unique column, so the column is added, filled, and only then indexed.
 */
class V12__connection_slugs : BaseJavaMigration() {
    override fun migrate(context: Context) {
        val connection = context.connection
        connection.createStatement().use { it.executeUpdate("ALTER TABLE connections ADD COLUMN slug TEXT") }

        val existing = mutableListOf<Triple<String, String, String>>()
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT id, type, name FROM connections ORDER BY created_at, id").use { rows ->
                while (rows.next()) existing += Triple(rows.getString(1), rows.getString(2), rows.getString(3))
            }
        }

        val taken = existing.mapTo(mutableSetOf()) { it.first }
        connection.prepareStatement("UPDATE connections SET slug = ? WHERE id = ?").use { statement ->
            existing.forEach { (id, type, name) ->
                val slug = connectionSlug(type, name, taken)
                taken += slug
                statement.setString(1, slug)
                statement.setString(2, id)
                statement.executeUpdate()
            }
        }

        connection.createStatement().use { it.executeUpdate("CREATE UNIQUE INDEX connections_slug_unique ON connections (slug)") }
    }
}
