package ikken.datasource.clickhouse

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

/** The SQL shown to people gives the rows of the bound query when pasted into ClickHouse. */
class InlineTest {
    private val dataSource = ClickHouseServer.dataSource("sel")

    private val scalars: List<ScalarValue> = listOf(
        StringValue("it's a \\ \"test\"\twith\ttabs\nand lines\r, {braces}, ünïcödé and ${Char(0)} nul"),
        IntValue(-42),
        FloatValue(-1.0E-5),
        BoolValue(true),
        DateValue(LocalDate.of(2026, 9, 19)),
        DateTimeValue(Instant.parse("2026-09-19T10:11:12.345678Z")),
    )

    @Test
    fun `inlined scalars, lists and NULL give the rows of the bound query`() {
        val values = scalars + scalars.map { ListValue(it.type, listOf(it, it)) } + scalars.map { ListValue(it.type, emptyList()) } +
            scalars.map { NullValue(it.type) }
        for (value in values) {
            val sql = if (value is IntValue) "SELECT {{v}} AS v, 1 -{{v}} AS n" else "SELECT {{v}} AS v"
            val inlined = dataSource.inline(boundQuery(sql, "v" to value))
            assertEquals(dataSource.run(sql, "v" to value).orFail().rows, dataSource.run(inlined).orFail().rows, inlined)
        }
    }

    @Test
    fun `a column variable selects the chosen column, not its name`() {
        // If the value were bound as a parameter, SELECT {c:String} would return the literal "customer" on every row.
        val sql = "SELECT {{c}} FROM shop.orders ORDER BY id LIMIT 3"
        val bound = dataSource.run(sql, "c" to IdentifierValue("customer")).orFail()
        val inlined = dataSource.inline(boundQuery(sql, "c" to IdentifierValue("customer")))
        // A simple name needs no quoting; SqlWriterTest covers the names that do.
        assertEquals("SELECT customer FROM shop.orders ORDER BY id LIMIT 3", inlined)
        assertEquals("customer", bound.columns.single().name)
        assertEquals(dataSource.run("SELECT customer FROM shop.orders ORDER BY id LIMIT 3").orFail().rows, bound.rows)
        assertEquals(bound.rows, dataSource.run(inlined).orFail().rows)
    }

    @Test
    fun `lists work where authors use them`() {
        for (value in listOf(ListValue(IntValue(1).type, listOf(IntValue(1), IntValue(3))), ListValue(IntValue(1).type, emptyList()))) {
            val sql = "SELECT number FROM numbers(5) WHERE number IN {{v}} OR has({{v}}, toInt64(number)) ORDER BY number"
            val inlined = dataSource.inline(boundQuery(sql, "v" to value))
            assertEquals(dataSource.run(sql, "v" to value).orFail().rows, dataSource.run(inlined).orFail().rows, inlined)
        }
    }
}
