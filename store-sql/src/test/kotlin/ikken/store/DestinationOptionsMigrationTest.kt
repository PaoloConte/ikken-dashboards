package ikken.store

import ikken.core.alert.DestinationOption
import kotlinx.coroutines.runBlocking
import org.flywaydb.core.Flyway
import org.postgresql.ds.PGSimpleDataSource
import org.sqlite.SQLiteDataSource
import javax.sql.DataSource
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class DestinationOptionsMigrationOnSqliteTest : DestinationOptionsMigrationTest(TestDatabase.Sqlite()) {
    override val location = "sqlite"
    override fun dataSource(): DataSource = SQLiteDataSource().apply { url = "jdbc:sqlite:${(database as TestDatabase.Sqlite).file}" }
}

class DestinationOptionsMigrationOnPostgresTest : DestinationOptionsMigrationTest(TestDatabase.Postgres()) {
    override val location = "postgres"
    override fun dataSource(): DataSource = PGSimpleDataSource().apply {
        setUrl((database as TestDatabase.Postgres).jdbcUrl)
        user = TestDatabase.Postgres.server.username
        password = TestDatabase.Postgres.server.password
    }
}

/**
 * V28 turns the Slack IDs a destination tagged into its options, and has every policy sending there choose them all:
 * who is tagged does not change.
 */
abstract class DestinationOptionsMigrationTest(protected val database: TestDatabase) {
    protected abstract val location: String
    protected abstract fun dataSource(): DataSource

    @AfterTest
    fun close() = database.close()

    @Test
    fun mentionsBecomeOptionsThatPoliciesChoose() = runBlocking {
        val source = dataSource()
        Flyway.configure().dataSource(source).locations("classpath:db/migration/$location").target("27").load().migrate()
        val yes = if (location == "sqlite") "1" else "TRUE"
        source.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate(
                    "INSERT INTO alert_destinations (id, name, kind, settings, secret, created_at, updated_at) VALUES " +
                        "('d1', 'Ops', 'slack', '{\"channel_id\":\"C1\",\"mentions\":[\"U1\",\"S2\"]}', 'enc', 1, 1), " +
                        "('d2', 'Plain', 'slack', '{\"channel_id\":\"C2\"}', 'enc', 1, 1)",
                )
                statement.executeUpdate(
                    "INSERT INTO alert_policies (id, name, grouping, close_on_recovery, max_age_seconds, enabled, created_at, updated_at) " +
                        "VALUES ('p1', 'Servers', 'per_signal', $yes, NULL, $yes, 1, 1)",
                )
                statement.executeUpdate("INSERT INTO alert_policy_destinations (policy_id, destination_id) VALUES ('p1', 'd1'), ('p1', 'd2')")
            }
        }

        val alerts = database.open().alerts

        assertEquals(listOf(DestinationOption("U1", "U1", "U1"), DestinationOption("S2", "S2", "S2")), alerts.findDestination("d1")?.options)
        assertEquals("C1", alerts.findDestination("d1")?.slackChannelId)
        assertEquals(emptyList(), alerts.findDestination("d2")?.options)
        assertEquals(mapOf("d1" to listOf("U1", "S2")), alerts.findPolicy("p1")?.options)
    }
}
