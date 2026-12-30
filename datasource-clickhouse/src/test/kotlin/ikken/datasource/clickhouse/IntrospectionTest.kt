package ikken.datasource.clickhouse

import ikken.core.auth.QueryError
import ikken.shared.ColumnInfo
import ikken.shared.ColumnType
import ikken.shared.SchemaInfo
import ikken.shared.TableDetails
import ikken.shared.TableInfo
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/** Contract 04 §3, including what a user sees of `system.databases`, `system.tables` and `system.columns`. */
class IntrospectionTest {
    private val server = ClickHouseServer
    private val admin = server.dataSource("admin")
    private val reader = server.dataSource("sel")
    private val narrow = server.dataSource("narrow")

    @Test
    fun `schemas exclude the system databases`() =
        assertEquals(listOf("default", "hidden", "shop").map(::SchemaInfo), runBlocking { admin.listSchemas() }.orFail())

    @Test
    fun `system tables show only what the user's grants cover`() {
        assertEquals(listOf(SchemaInfo("shop")), runBlocking { reader.listSchemas() }.orFail())
        assertEquals(emptyList(), runBlocking { reader.listTables("hidden") }.orFail())
        assertKind<QueryError.DatabaseError>(runBlocking { reader.describeTable("hidden", "secrets") })

        assertEquals(listOf("orders"), runBlocking { narrow.listTables("shop") }.orFail().map { it.name })
        assertEquals(listOf("id", "day"), runBlocking { narrow.describeTable("shop", "orders") }.orFail().columns.map { it.name })
    }

    @Test
    fun `tables carry engine, comment and approximate rows`() {
        server.admin("TRUNCATE TABLE shop.orders")
        assertEquals(
            listOf(TableInfo("events", "Memory", null, 0), TableInfo("orders", "MergeTree", "all orders", 0)),
            runBlocking { reader.listTables("shop") }.orFail(),
        )
    }

    @Test
    fun `columns carry native and normalized type, nullability, comment and key flags`() {
        val expected = TableDetails(
            comment = "all orders",
            columns = listOf(
                ColumnInfo("id", "UInt64", ColumnType.INT, false, "order id", listOf("primary_key", "sorting_key", "sampling_key")),
                ColumnInfo("customer", "LowCardinality(String)", ColumnType.STRING, false),
                ColumnInfo("note", "Nullable(String)", ColumnType.STRING, true),
                ColumnInfo("created", "DateTime", ColumnType.DATETIME, false, null, listOf("sorting_key")),
                ColumnInfo("created_ms", "DateTime64(3)", ColumnType.DATETIME, false),
                ColumnInfo("created_rome", "DateTime('Europe/Rome')", ColumnType.DATETIME, false),
                ColumnInfo("day", "Date", ColumnType.DATE, false, null, listOf("partition_key")),
            ),
        )
        assertEquals(expected, runBlocking { reader.describeTable("shop", "orders") }.orFail())
        assertEquals(TableDetails(listOf(ColumnInfo("a", "Int32", ColumnType.INT, false))), runBlocking { reader.describeTable("shop", "events") }.orFail())
    }

    @Test
    fun `the facet candidates are the LowCardinality text columns, nullable or not`() {
        // Asked of the native types introspection really reports, not of names written by hand (contract 08 §3c).
        server.admin(
            """
            CREATE TABLE IF NOT EXISTS shop.facets (
                app LowCardinality(String), office LowCardinality(Nullable(String)), message String,
                note Nullable(String), day Date
            ) ENGINE = MergeTree ORDER BY day
            """,
        )
        val columns = runBlocking { admin.describeTable("shop", "facets") }.orFail().columns

        assertEquals(listOf("app", "office"), columns.filter { ClickHouseSqlWriter.facetCandidate(it) }.map { it.name })
    }

    @Test
    fun `an unknown table is a database error and names are values, not SQL`() {
        assertKind<QueryError.DatabaseError>(runBlocking { reader.describeTable("shop", "nothing") })
        assertEquals(emptyList(), runBlocking { reader.listTables("shop' OR '1' = '1") }.orFail())
    }
}
