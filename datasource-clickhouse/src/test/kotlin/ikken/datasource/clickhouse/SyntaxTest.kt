package ikken.datasource.clickhouse

import ikken.core.auth.QueryError
import kotlin.test.Test
import kotlin.test.assertEquals

/** The lexical rules behind `ClickHouseDataSource.syntax`, asked to the real server. */
class SyntaxTest {
    private val dataSource = ClickHouseServer.dataSource("sel")

    private fun value(sql: String) = dataSource.run(sql).orFail().cells().single().single()

    private fun columnName(sql: String) = dataSource.run(sql).orFail().columns.single().name

    @Test
    fun `a backslash escapes the quote in strings and in both kinds of quoted identifiers`() {
        assertEquals("\"a'b\"", value("""SELECT 'a\'b'"""))
        assertEquals("a\"b", columnName("""SELECT 1 AS "a\"b""""))
        assertEquals("a`b", columnName("""SELECT 1 AS `a\`b`"""))
    }

    @Test
    fun `a doubled quote is one quote`() = assertEquals("\"a'b\"", value("SELECT 'a''b'"))

    @Test
    fun `backticks quote an identifier`() = assertEquals("a\"b", columnName("SELECT 1 AS `a\"b`"))

    @Test
    fun `hash starts a line comment only when followed by a space or a bang`() {
        assertEquals("2", value("SELECT 1 # it's a comment\n + 1"))
        assertEquals("2", value("SELECT 1 #! it's a comment\n + 1"))
        assertKind<QueryError.DatabaseError>(dataSource.run("SELECT 1 #comment\n + 1"))
    }

    @Test
    fun `double slash and double dash start a line comment`() {
        assertEquals("2", value("SELECT 1 // it's a comment\n + 1"))
        assertEquals("2", value("SELECT 1 -- it's a comment\n + 1"))
    }

    @Test
    fun `block comments nest`() = assertEquals("2", value("SELECT 1 /* a /* b */ it's still a comment */ + 1"))

    @Test
    fun `heredoc is a string literal`() = assertEquals("\"a'b\"", value("SELECT \$tag\$a'b\$tag\$"))
}
