package ikken.datasource.postgres

import ikken.core.datasource.BoolValue
import ikken.core.datasource.DateTimeValue
import ikken.core.datasource.DateValue
import ikken.core.datasource.FloatValue
import ikken.core.datasource.IdentifierValue
import ikken.core.datasource.IntValue
import ikken.core.datasource.ListValue
import ikken.core.datasource.NullValue
import ikken.core.datasource.ScalarValue
import ikken.core.datasource.StringValue
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/** The SQL shown to people gives the rows of the bound query when pasted into PostgreSQL. */
class InlineTest {
    private val db = Postgres.superuser

    private val scalars: List<ScalarValue> = listOf(
        StringValue("it's a \\ \"test\"; -- ?\n"),
        IntValue(-42),
        FloatValue(-1.0E-5),
        BoolValue(true),
        DateValue(LocalDate.of(2026, 2, 28)),
        DateTimeValue(Instant.parse("2026-02-28T23:30:00.123456Z")),
    )

    @Test
    fun `inlined scalars, lists and NULL give the rows of the bound query`() {
        val values = scalars + scalars.map { ListValue(it.type, listOf(it, it)) } + scalars.map { ListValue(it.type, emptyList()) } +
            scalars.map { NullValue(it.type) }
        for (value in values) {
            val query = bound(if (value is IntValue) "SELECT {{v}} AS v, 1 -{{v}} AS n" else "SELECT {{v}} AS v", "v" to value)
            val inlined = db.inline(query)
            assertEquals(db.run(query.sql, "v" to value).ok().rows, db.run(inlined).ok().rows, inlined)
        }
    }

    @Test
    fun `a column variable selects the chosen column, not its name`() {
        // A bound parameter here would be SELECT ? and return the literal "x"; the column value must be substituted.
        val query = bound("SELECT {{c}} AS v FROM generate_series(1, 3) x ORDER BY x", "c" to IdentifierValue("x"))
        val inlined = db.inline(query)
        // A simple lowercase name needs no quoting; SqlWriterTest covers the names that do.
        assertEquals("SELECT x AS v FROM generate_series(1, 3) x ORDER BY x", inlined)
        assertEquals(listOf(1L, 2L, 3L).map { it.toString() }, db.run(query.sql, "c" to IdentifierValue("x")).ok().rows.map { it.single().toString() })
        assertEquals(db.run(query.sql, "c" to IdentifierValue("x")).ok().rows, db.run(inlined).ok().rows)
    }

    @Test
    fun `the author's text is unchanged around the literals`() {
        val query = bound("SELECT '{\"a\": 1}'::jsonb ? 'a' AS has, x FROM generate_series(1, 3) x WHERE x = ANY({{ids}})", "ids" to ListValue(IntValue(1).type, listOf(IntValue(1), IntValue(3))))
        assertEquals(
            "SELECT '{\"a\": 1}'::jsonb ? 'a' AS has, x FROM generate_series(1, 3) x WHERE x = ANY(ARRAY[1, 3]::int8[])",
            db.inline(query),
        )
    }
}
