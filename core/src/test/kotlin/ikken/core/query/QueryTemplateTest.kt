package ikken.core.query

import ikken.core.auth.QueryError
import ikken.core.auth.orFail
import ikken.core.connection.CLICKHOUSE_SYNTAX
import ikken.core.connection.POSTGRES_SYNTAX
import ikken.core.datasource.BoundQuery
import ikken.core.datasource.IntValue
import ikken.core.datasource.SqlSyntax
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

private val LABELS =
    mapOf(SegmentKind.CODE to "C", SegmentKind.STRING to "S", SegmentKind.QUOTED_IDENTIFIER to "Q", SegmentKind.COMMENT to "#")

class QueryTemplateTest {
    private fun segments(sql: String, syntax: SqlSyntax = POSTGRES_SYNTAX): List<String> =
        SqlLexer(sql, syntax).segments().orFail().map { "${LABELS.getValue(it.kind)}:${sql.substring(it.range)}" }

    private fun names(sql: String, syntax: SqlSyntax = POSTGRES_SYNTAX) =
        QueryTemplate.parse(sql, syntax).orFail().placeholders.map { it.name }

    private fun assertInvalid(sql: String, syntax: SqlSyntax = POSTGRES_SYNTAX) =
        assertIs<QueryError.InvalidTemplate>(QueryTemplate.parse(sql, syntax))

    @Test
    fun splitsStringsIdentifiersAndComments() {
        assertEquals(
            listOf("C:SELECT ", "S:'it''s'", "C:, ", "Q:\"a\"\"b\"", "C: ", "#:-- note", "C:\nFROM t ", "#:/* x /* nested */ y */", "C: z"),
            segments("SELECT 'it''s', \"a\"\"b\" -- note\nFROM t /* x /* nested */ y */ z"),
        )
    }

    @Test
    fun backslashEscapesDependOnTheDialect() {
        // PostgreSQL: a backslash is an ordinary character, except in E'…' strings.
        assertEquals(listOf("C:SELECT ", "S:'a\\'", "C:, ", "S:'b'"), segments("""SELECT 'a\', 'b'"""))
        assertEquals(listOf("C:SELECT E", "S:'a\\'b'", "C: x"), segments("""SELECT E'a\'b' x"""))
        assertEquals(listOf("C:SELECT namee", "S:'a\\'", "C:b"), segments("""SELECT namee'a\'b"""))
        // ClickHouse: a backslash escapes the quote in strings and quoted identifiers.
        assertEquals(listOf("C:SELECT ", "S:'a\\'b'", "C:, ", "Q:`c\\`d`", "C:, ", "Q:\"e\\\"f\""), segments("""SELECT 'a\'b', `c\`d`, "e\"f"""", CLICKHOUSE_SYNTAX))
        assertEquals(listOf("C:SELECT ", "S:'a\\\\'", "C: b"), segments("""SELECT 'a\\' b""", CLICKHOUSE_SYNTAX))
    }

    @Test
    fun commentStylesDependOnTheDialect() {
        assertEquals(listOf("C:SELECT 1 # 2 // 3 ` 4"), segments("SELECT 1 # 2 // 3 ` 4"))
        assertEquals(
            listOf("C:SELECT 1 ", "#:# a", "C:\n+ 2 ", "#:#!b", "C:\n+ 3 ", "#:// c", "C:\n#d"),
            segments("SELECT 1 # a\n+ 2 #!b\n+ 3 // c\n#d", CLICKHOUSE_SYNTAX),
        )
    }

    @Test
    fun dollarQuoting() {
        assertEquals(listOf("C:SELECT ", "S:$$ it's {{x}} $$", "C: a"), segments("SELECT $$ it's {{x}} $$ a"))
        assertEquals(listOf("C:SELECT ", "S:\$fn$ a $$ ' \$fn$", "C:;"), segments("SELECT \$fn$ a $$ ' \$fn$;"))
        // Positional parameters and dollars inside identifiers open nothing.
        assertEquals(listOf("C:SELECT $1, a$\$b, $2"), segments("SELECT $1, a$\$b, $2"))
    }

    @Test
    fun googleSqlHasItsOwnStringsAndComments() {
        val syntax = SqlSyntax(backslashEscapes = true, backtickIdentifiers = true, hashComments = true, slashSlashComments = false, googleSql = true)
        assertEquals(listOf("C:SELECT ", "S:\"a;\"", "C:, ", "Q:`p.d.t`", "C:, ", "S:'a'", "S:'b'"), segments("SELECT \"a;\", `p.d.t`, 'a''b'", syntax))
        assertEquals(listOf("C:SELECT ", "S:'''it's; ok'''", "C:, r", "S:'\\''", "C:, 1 ", "#:#x"), segments("SELECT '''it's; ok''', r'\\'', 1 #x", syntax))
        // Block comments do not nest, and a dollar quotes nothing: what follows is code the gate must see.
        assertEquals(listOf("C:SELECT 1 ", "#:/* /* */", "C:; DROP"), segments("SELECT 1 /* /* */; DROP", syntax))
        assertEquals(listOf("C:SELECT $$ ; DROP $$"), segments("SELECT $$ ; DROP $$", syntax))
        assertInvalid("SELECT \"{{a}}\"", syntax)
    }

    @Test
    fun unterminatedRegionsAreInvalid() {
        for (sql in listOf("SELECT 'abc", "SELECT \"abc", "SELECT /* /* */", "SELECT \$a$ x \$b$")) assertInvalid(sql)
        assertInvalid("SELECT `abc", CLICKHOUSE_SYNTAX)
        assertInvalid("""SELECT 'abc\'""", CLICKHOUSE_SYNTAX)
    }

    @Test
    fun placeholdersAreLocatedInOrderIncludingRepeatedNames() {
        val sql = "SELECT {{a}} WHERE x > {{ b_2 }} AND y < {{a}}"
        val template = QueryTemplate.parse(sql, POSTGRES_SYNTAX).orFail()
        assertEquals(listOf("a", "b_2", "a"), template.placeholders.map { it.name })
        assertEquals(listOf("{{a}}", "{{ b_2 }}", "{{a}}"), template.placeholders.map { sql.substring(it.range) })

        val query = BoundQuery(sql, template.placeholders, mapOf("a" to IntValue(1), "b_2" to IntValue(2)))
        assertEquals("SELECT ? WHERE x > ? AND y < ?", query.render { _, _ -> "?" })
        assertEquals(
            "SELECT {a:1} WHERE x > {b_2:2} AND y < {a:1}",
            query.render { placeholder, value -> "{${placeholder.name}:${(value as IntValue).value}}" },
        )
    }

    @Test
    fun placeholdersInCommentsAreIgnored() {
        assertEquals(listOf("b"), names("SELECT 1 -- {{a}}\n/* {{a}} */ + {{b}}"))
        assertEquals(listOf("b"), names("SELECT 1 # {{a}}\n+ {{b}}", CLICKHOUSE_SYNTAX))
    }

    @Test
    fun placeholdersThatCannotBeBoundAreInvalid() {
        assertInvalid("SELECT '{{a}}'")
        assertInvalid("SELECT 1 AS \"{{a}}\"")
        assertInvalid("SELECT $$ {{a}} $$")
        assertInvalid("SELECT `{{a}}`", CLICKHOUSE_SYNTAX)
        // The same text is a string in ClickHouse but ends the string in PostgreSQL.
        assertInvalid("""SELECT 'x\' || {{a}} || '""", CLICKHOUSE_SYNTAX)
        assertEquals(listOf("a"), names("""SELECT 'x\' || {{a}} || '\'"""))
    }

    @Test
    fun malformedPlaceholdersAreInvalid() {
        for (sql in listOf("SELECT {{A}}", "SELECT {{1a}}", "SELECT {{a b}}", "SELECT {{a}", "SELECT {{}}")) assertInvalid(sql)
        assertEquals(emptyList(), names("SELECT '{{ not a placeholder'"))
    }
}
