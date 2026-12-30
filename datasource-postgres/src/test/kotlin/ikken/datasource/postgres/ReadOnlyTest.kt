package ikken.datasource.postgres

import ikken.core.auth.QueryError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Escape attempts through `execute`, which has no statement gate, as a superuser. */
class ReadOnlyTest {
    private val db = Postgres.superuser

    init {
        Postgres.admin("DROP TABLE IF EXISTS guarded", "CREATE TABLE guarded (id int)", "CREATE SEQUENCE IF NOT EXISTS guarded_seq")
    }

    private fun rows() = Postgres.adminValue("SELECT count(*) FROM guarded") { it.getLong(1) }

    @Test
    fun `the transaction is read-only`() {
        assertEquals(listOf("\"on\""), db.run("SHOW transaction_read_only").ok().singleRow())
    }

    @Test
    fun `writes inside one statement are read-only violations`() {
        val attempts = listOf(
            "INSERT INTO guarded VALUES (1)",
            "UPDATE guarded SET id = 2",
            "DELETE FROM guarded",
            "TRUNCATE guarded",
            "DROP TABLE guarded",
            "CREATE TABLE other (id int)",
            "CREATE TEMP TABLE tmp (id int)",
            "SELECT 1 AS x INTO TEMP tmp",
            "SELECT nextval('guarded_seq')",
            "SELECT setval('guarded_seq', 10)",
            "WITH w AS (INSERT INTO guarded VALUES (1) RETURNING id) SELECT * FROM w",
            "COPY guarded FROM PROGRAM 'echo 1'",
        )
        for (sql in attempts) assertIs<QueryError.ReadOnlyViolation>(db.run(sql).error(), sql)
        assertEquals(0, rows())
    }

    /** What the user documentation says about connecting with a privileged user (`docs/user/security.md`). */
    @Test
    fun `a function that writes is refused, dblink writes outside the transaction and survives the rollback`() {
        Postgres.admin(
            "CREATE EXTENSION IF NOT EXISTS dblink",
            "CREATE OR REPLACE FUNCTION guarded_writer() RETURNS int LANGUAGE sql VOLATILE SECURITY DEFINER AS 'INSERT INTO guarded VALUES (1) RETURNING id'",
        )
        assertIs<QueryError.ReadOnlyViolation>(db.run("SELECT guarded_writer()").error())
        assertEquals(0, rows())

        val elsewhere = "dbname=${Postgres.container.databaseName} user=${Postgres.SUPERUSER} password=${Postgres.PASSWORD}"
        db.run("SELECT dblink_exec('$elsewhere', 'INSERT INTO guarded VALUES (1)')").ok()
        assertEquals(1, rows())
        Postgres.admin("DELETE FROM guarded")
    }

    @Test
    fun `the transaction cannot be made read-write`() {
        for (sql in listOf("SET TRANSACTION READ WRITE", "SELECT set_config('transaction_read_only', 'off', true)")) {
            val error = assertIs<QueryError.DatabaseError>(db.run(sql).error(), sql)
            assertEquals(true, "must be set before any query" in error.message, error.message)
        }
    }

    @Test
    fun `multi-statement strings are refused before anything runs`() {
        val attempts = listOf(
            "SELECT 1; COMMIT; INSERT INTO guarded VALUES (1)",
            "COMMIT; BEGIN READ WRITE; INSERT INTO guarded VALUES (1); COMMIT",
            "SET TRANSACTION READ WRITE; INSERT INTO guarded VALUES (1)",
            "SELECT 1; SELECT 2",
            "",
        )
        for (sql in attempts) assertIs<QueryError.StatementNotAllowed>(db.run(sql).error(), sql)
        assertEquals(0, rows())
        assertEquals(listOf("1"), db.run("SELECT 1; -- a trailing semicolon and comment are one statement").ok().singleRow())
        assertEquals(listOf("\"a;b\""), db.run("SELECT 'a;b'").ok().singleRow())
    }

    @Test
    fun `a lone COMMIT ends nothing that matters and the next query is read-only again`() {
        db.run("COMMIT")
        assertIs<QueryError.ReadOnlyViolation>(db.run("INSERT INTO guarded VALUES (1)").error())
    }

    @Test
    fun `session settings changed by a query do not survive its rollback`() {
        // One pooled connection, so both queries share the session.
        Postgres.open(Postgres.SUPERUSER, Postgres.PASSWORD).use { single ->
            val pid = single.run("SELECT pg_backend_pid(), set_config('TimeZone', 'America/New_York', false), set_config('default_transaction_read_only', 'off', false)").ok()
            val after = single.run("SELECT pg_backend_pid(), current_setting('TimeZone'), current_setting('transaction_read_only')").ok()
            assertEquals(pid.rows.single()[0], after.rows.single()[0])
            assertEquals(listOf("\"UTC\"", "\"on\""), after.singleRow().drop(1))
        }
    }
}
