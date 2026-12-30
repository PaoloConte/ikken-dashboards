package ikken.shared

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlin.test.Test
import kotlin.test.assertEquals

class CsvTest {
    private fun result(columns: List<String>, vararg rows: List<kotlinx.serialization.json.JsonElement>) =
        QueryResult(columns.map { QueryColumn(it, ColumnType.STRING) }, rows.toList(), truncated = false, durationMs = 1)

    @Test
    fun `a header of the column names, then the rows with raw values, CRLF after each line`() {
        // Parsed, as the browser has them: a number is written as the server wrote it.
        val rows = Json.parseToJsonElement("""[["2026-11-19T10:00:00Z", 1200, 0.5, true], ["2026-11-20", -3, 1e-7, false]]""")
        val csv = resultCsv(result(listOf("day", "n", "ratio", "ok"), *rows.jsonArray.map { it.jsonArray.toList() }.toTypedArray()))
        assertEquals("day,n,ratio,ok\r\n2026-11-19T10:00:00Z,1200,0.5,true\r\n2026-11-20,-3,1e-7,false\r\n", csv)
    }

    @Test
    fun `a null is an empty field, an empty string is quoted`() {
        assertEquals("a,b\r\n,\"\"\r\n", resultCsv(result(listOf("a", "b"), listOf(JsonNull, JsonPrimitive("")))))
    }

    @Test
    fun `separators, quotes and line breaks are quoted, quotes doubled`() {
        val csv = resultCsv(
            result(
                listOf("a,b", "say \"hi\""),
                listOf(JsonPrimitive("x,y"), JsonPrimitive("he said \"no\"")),
                listOf(JsonPrimitive("line\nbreak"), JsonPrimitive("cr\rhere")),
            ),
        )
        assertEquals(
            "\"a,b\",\"say \"\"hi\"\"\"\r\n\"x,y\",\"he said \"\"no\"\"\"\r\n\"line\nbreak\",\"cr\rhere\"\r\n",
            csv,
        )
    }

    @Test
    fun `an array is written as its JSON`() {
        assertEquals("tags\r\n\"[\"\"a\"\",1]\"\r\n", resultCsv(result(listOf("tags"), listOf(JsonArray(listOf(JsonPrimitive("a"), JsonPrimitive(1)))))))
    }

    @Test
    fun `no rows is the header alone`() {
        assertEquals("a\r\n", resultCsv(result(listOf("a"))))
    }
}
