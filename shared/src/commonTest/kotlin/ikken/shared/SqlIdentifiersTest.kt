package ikken.shared

import kotlin.test.Test
import kotlin.test.assertEquals

class SqlIdentifiersTest {
    @Test
    fun `a plain name is written bare`() {
        assertEquals("ts", quoteIdentifier(SqlQuoting.POSTGRESQL, "ts"))
        assertEquals("log_id", quoteIdentifier(SqlQuoting.POSTGRESQL, "log_id"))
        assertEquals("ts", quoteIdentifier(SqlQuoting.CLICKHOUSE, "ts"))
    }

    @Test
    fun `PostgreSQL quotes a keyword, a capital and anything else`() {
        assertEquals("\"user\"", quoteIdentifier(SqlQuoting.POSTGRESQL, "user"))
        assertEquals("\"select\"", quoteIdentifier(SqlQuoting.POSTGRESQL, "select"))
        // An unquoted name folds to lower case there, so a capital must be quoted to survive.
        assertEquals("\"Qty\"", quoteIdentifier(SqlQuoting.POSTGRESQL, "Qty"))
        assertEquals("\"order items\"", quoteIdentifier(SqlQuoting.POSTGRESQL, "order items"))
        assertEquals("\"a\"\"b\"", quoteIdentifier(SqlQuoting.POSTGRESQL, "a\"b"))
    }

    @Test
    fun `ClickHouse keeps capitals bare and quotes only the words its parser takes`() {
        assertEquals("Qty", quoteIdentifier(SqlQuoting.CLICKHOUSE, "Qty"))
        // Not reserved there, so a name like `user` needs no quoting.
        assertEquals("user", quoteIdentifier(SqlQuoting.CLICKHOUSE, "user"))
        assertEquals("`all`", quoteIdentifier(SqlQuoting.CLICKHOUSE, "all"))
        assertEquals("`NULL`", quoteIdentifier(SqlQuoting.CLICKHOUSE, "NULL"))
        assertEquals("`Page Views`", quoteIdentifier(SqlQuoting.CLICKHOUSE, "Page Views"))
        assertEquals("`a\\`b`", quoteIdentifier(SqlQuoting.CLICKHOUSE, "a`b"))
        assertEquals("`a\\\\b`", quoteIdentifier(SqlQuoting.CLICKHOUSE, "a\\b"))
    }

    @Test
    fun `BigQuery is always quoted`() {
        assertEquals("`Qty`", quoteIdentifier(SqlQuoting.BIGQUERY, "Qty"))
        assertEquals("`a\\`b`", quoteIdentifier(SqlQuoting.BIGQUERY, "a`b"))
    }

    @Test
    fun `the quoting of a connection type is its own, and an unknown type is treated as PostgreSQL`() {
        assertEquals(SqlQuoting.CLICKHOUSE, sqlQuotingOf("clickhouse"))
        assertEquals(SqlQuoting.BIGQUERY, sqlQuotingOf("bigquery"))
        assertEquals(SqlQuoting.POSTGRESQL, sqlQuotingOf("postgres"))
        assertEquals(SqlQuoting.POSTGRESQL, sqlQuotingOf("fake"))
    }
}
