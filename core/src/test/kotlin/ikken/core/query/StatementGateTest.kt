package ikken.core.query

import ikken.core.auth.QueryError
import ikken.core.auth.orFail
import ikken.core.connection.POSTGRES_SYNTAX
import io.paoloconte.itsok.isOk
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

class StatementGateTest {
    private fun check(sql: String, adHoc: Boolean = false) =
        QueryTemplate.parse(sql, POSTGRES_SYNTAX).orFail().checkStatement(adHoc)

    private fun assertRefused(sql: String, adHoc: Boolean = false) =
        assertIs<QueryError.StatementNotAllowed>(check(sql, adHoc), sql)

    @Test
    fun selectAndWithAreAllowed() {
        for (sql in listOf("SELECT 1", "  select 1;", "-- c\nWITH a AS (SELECT 1) SELECT * FROM a ; -- done\n /* end */")) {
            assertTrue(check(sql).isOk(), sql)
        }
    }

    @Test
    fun otherStatementsAreRefused() {
        for (sql in listOf("", "-- nothing", ";", "INSERT INTO t VALUES (1)", "SET x = 1", "SELECTED", "(SELECT 1)", "'SELECT' 1")) {
            assertRefused(sql)
        }
    }

    @Test
    fun onlyOneStatementIsAllowed() {
        for (sql in listOf("SELECT 1; SELECT 2", "SELECT 1;;", "SELECT 1; 'x'", "SELECT 1; COMMIT; DROP TABLE t")) assertRefused(sql)
        // A backslash does not escape the quote in PostgreSQL: the text after it is a second statement.
        assertRefused("""SELECT '\'; COMMIT; DROP TABLE t; --'""")
        assertTrue(check("SELECT ';' AS \";\" /* ; */ -- ;").isOk())
    }

    @Test
    fun adHocQueriesMayAlsoExplainShowAndDescribe() {
        for (sql in listOf("EXPLAIN SELECT 1", "explain (verbose) select 1", "SHOW TABLES", "DESCRIBE t", "DESC t")) {
            assertRefused(sql)
            assertTrue(check(sql, adHoc = true).isOk(), sql)
        }
        for (sql in listOf("EXPLAIN ANALYZE SELECT 1", "EXPLAIN (analyse, buffers) SELECT 1", "INSERT INTO t VALUES (1)")) {
            assertRefused(sql, adHoc = true)
        }
        assertTrue(check("EXPLAIN SELECT 'ANALYZE'", adHoc = true).isOk())
    }
}
