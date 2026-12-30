package ikken.datasource.postgres

import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Prototype tests (b), (c), (e) of contract 03 §10 against plain pgjdbc, without the datasource: they record the
 * behaviour the datasource is built on.
 */
class PgjdbcPrototypeTest {
    /** autocommit off + read-only = pgjdbc opens the transaction with BEGIN READ ONLY. */
    private fun <T> readOnlyTransaction(block: (Connection) -> T): T =
        DriverManager.getConnection(Postgres.container.jdbcUrl, Postgres.SUPERUSER, Postgres.PASSWORD).use {
            it.autoCommit = false
            it.isReadOnly = true
            try {
                block(it)
            } finally {
                it.rollback()
            }
        }

    private fun Connection.run(sql: String) = createStatement().use { it.execute(sql) }
    private fun Connection.sqlStateOf(sql: String) = assertFailsWith<SQLException> { run(sql) }.sqlState
    private fun protoRows() = Postgres.adminValue("SELECT count(*) FROM proto") { it.getLong(1) }

    init {
        Postgres.admin("DROP TABLE IF EXISTS proto", "CREATE TABLE proto (id int)", "CREATE SEQUENCE IF NOT EXISTS proto_seq")
    }

    @Test
    fun `b - SET TRANSACTION READ WRITE is accepted while only SET commands ran`() {
        readOnlyTransaction {
            it.run("SET LOCAL statement_timeout = 1000")
            it.run("SET TRANSACTION READ WRITE")
            assertEquals(1, it.createStatement().use { s -> s.executeUpdate("INSERT INTO proto VALUES (1)") })
        }
    }

    @Test
    fun `b - SET TRANSACTION READ WRITE is refused after the first query, set_config included`() {
        for (first in listOf("SELECT 1", "SELECT set_config('statement_timeout', '1000', true)")) {
            readOnlyTransaction {
                it.run(first)
                assertEquals("25001", it.sqlStateOf("SET TRANSACTION READ WRITE"))
            }
        }
    }

    @Test
    fun `c - nextval, INSERT and CREATE TEMP TABLE are refused in a read-only transaction`() {
        for (sql in listOf("SELECT nextval('proto_seq')", "INSERT INTO proto VALUES (2)", "CREATE TEMP TABLE tt (x int)")) {
            readOnlyTransaction { assertEquals("25006", it.sqlStateOf(sql)) }
        }
    }

    @Test
    fun `e - pgjdbc runs every statement of a string and a COMMIT among them lets the rest write`() {
        val before = protoRows()
        readOnlyTransaction { c -> c.prepareStatement("SELECT 1; COMMIT; INSERT INTO proto VALUES (3)").use { it.execute() } }
        assertEquals(before + 1, protoRows())
    }
}
