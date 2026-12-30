package ikken.datasource.postgres

import ikken.core.auth.QueryError
import ikken.shared.ColumnInfo
import ikken.shared.ColumnType
import ikken.shared.SchemaInfo
import ikken.shared.TableDetails
import ikken.shared.TableInfo
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Contract 04 §3. */
class IntrospectionTest {
    init {
        Postgres.admin(
            "DROP SCHEMA IF EXISTS shop CASCADE", "DROP SCHEMA IF EXISTS hidden CASCADE",
            "CREATE SCHEMA shop", "CREATE SCHEMA hidden", "CREATE TABLE hidden.secret (id int)",
            "CREATE DOMAIN shop.quantity AS int",
            """CREATE TABLE shop.items (
                   id bigint, variant int, name varchar(40) NOT NULL, price numeric(10,2), qty shop.quantity,
                   created timestamptz DEFAULT now(), tags text[], dropped int, PRIMARY KEY (id, variant))""",
            "ALTER TABLE shop.items DROP COLUMN dropped",
            "COMMENT ON TABLE shop.items IS 'Things for sale'", "COMMENT ON COLUMN shop.items.name IS 'Display name'",
            "INSERT INTO shop.items (id, variant, name) SELECT x, 1, 'n' FROM generate_series(1, 500) x",
            "ANALYZE shop.items",
            "CREATE VIEW shop.cheap AS SELECT * FROM shop.items WHERE price < 10",
            "CREATE MATERIALIZED VIEW shop.totals AS SELECT count(*) AS n FROM shop.items",
            "COMMENT ON MATERIALIZED VIEW shop.totals IS 'Refreshed nightly'",
            "CREATE TABLE shop.by_day (day date) PARTITION BY RANGE (day)",
            "CREATE TABLE shop.no_columns ()", "CREATE TABLE shop.private (id int)",
            "CREATE INDEX items_name ON shop.items (name)", "CREATE SEQUENCE shop.counter",
            "DROP ROLE IF EXISTS browser", "CREATE ROLE browser LOGIN PASSWORD 'pw'", "GRANT USAGE ON SCHEMA shop TO browser",
            "GRANT SELECT ON shop.items, shop.totals TO browser",
        )
    }

    private val db = Postgres.superuser

    @Test
    fun `schemas exclude the system ones`() {
        val schemas = runBlocking { db.listSchemas() }.ok()
        assertEquals(true, schemas.containsAll(listOf(SchemaInfo("public"), SchemaInfo("shop"), SchemaInfo("hidden"))))
        assertEquals(emptyList(), schemas.filter { it.name.startsWith("pg_") || it.name == "information_schema" })
    }

    @Test
    fun `tables, views, materialized views and partitioned tables with comments and approximate rows`() {
        val expected = listOf(
            TableInfo("by_day", "partitioned table"),
            TableInfo("cheap", "view"),
            TableInfo("items", "table", "Things for sale", 500),
            TableInfo("no_columns", "table"),
            TableInfo("private", "table"),
            TableInfo("totals", "materialized view", "Refreshed nightly"),
        )
        // Never analysed relations report no row count.
        assertEquals(expected, runBlocking { db.listTables("shop") }.ok().map { if (it.name == "items") it else it.copy(approxRows = null) })
        assertEquals(emptyList(), runBlocking { db.listTables("no_such_schema") }.ok())
    }

    @Test
    fun `columns with native and normalised types, nullability, comments and the primary key`() {
        val expected = TableDetails(
            listOf(
                ColumnInfo("id", "bigint", ColumnType.INT, false, null, listOf("primary_key")),
                ColumnInfo("variant", "integer", ColumnType.INT, false, null, listOf("primary_key")),
                ColumnInfo("name", "character varying(40)", ColumnType.STRING, false, "Display name"),
                ColumnInfo("price", "numeric(10,2)", ColumnType.FLOAT, true),
                ColumnInfo("qty", "shop.quantity", ColumnType.INT, true),
                ColumnInfo("created", "timestamp with time zone", ColumnType.DATETIME, true),
                ColumnInfo("tags", "text[]", ColumnType.OTHER, true),
            ),
            "Things for sale",
        )
        assertEquals(expected, runBlocking { db.describeTable("shop", "items") }.ok())
        assertEquals(
            TableDetails(listOf(ColumnInfo("n", "bigint", ColumnType.INT, true)), "Refreshed nightly"),
            runBlocking { db.describeTable("shop", "totals") }.ok(),
        )
        assertEquals(TableDetails(emptyList()), runBlocking { db.describeTable("shop", "no_columns") }.ok())
    }

    @Test
    fun `an unknown table, an index and a sequence are database errors`() {
        for (name in listOf("missing", "items_name", "counter", "items'; DROP TABLE shop.items; --")) {
            assertIs<QueryError.DatabaseError>(runBlocking { db.describeTable("shop", name) }.error(), name)
        }
    }

    @Test
    fun `a role sees only what its grants allow`() {
        Postgres.open("browser", "pw").use { browser ->
            val schemas = runBlocking { browser.listSchemas() }.ok().map { it.name }
            assertEquals(true to false, ("shop" in schemas) to ("hidden" in schemas))
            assertEquals(listOf("items", "totals"), runBlocking { browser.listTables("shop") }.ok().map { it.name })
            assertIs<QueryError.DatabaseError>(runBlocking { browser.describeTable("shop", "private") }.error())
            assertEquals(7, runBlocking { browser.describeTable("shop", "items") }.ok().columns.size)
        }
    }
}
