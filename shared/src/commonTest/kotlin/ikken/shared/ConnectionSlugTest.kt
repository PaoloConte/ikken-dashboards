package ikken.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConnectionSlugTest {
    @Test
    fun `the slug is the type and the name, lowercase, hyphenated and folded`() {
        assertEquals("clickhouse-acme", connectionSlug("clickhouse", "Acme"))
        assertEquals("postgres-orders-eu-west", connectionSlug("postgres", "Orders (EU west)"))
        assertEquals("clickhouse-cafe-munchen", connectionSlug("clickhouse", "Café München"))
        assertEquals("postgres-analytics", connectionSlug("postgres", "  analytics  "))
    }

    @Test
    fun `a name with nothing to keep leaves the type alone`() {
        assertEquals("clickhouse", connectionSlug("clickhouse", "!!!"))
        assertEquals("clickhouse", connectionSlug("clickhouse", ""))
        assertEquals("connection", connectionSlug("", ""))
    }

    @Test
    fun `a taken slug or id is not proposed again`() {
        assertEquals("clickhouse-acme-2", connectionSlug("clickhouse", "Acme", setOf("clickhouse-acme")))
        assertEquals(
            "clickhouse-acme-4",
            connectionSlug("clickhouse", "Acme", setOf("clickhouse-acme", "clickhouse-acme-2", "clickhouse-acme-3")),
        )
        // Ids count too: a reference is looked up by id first, so a slug equal to one would never be reached.
        assertEquals("postgres-orders-2", connectionSlug("postgres", "Orders", setOf("postgres-orders")))
    }

    @Test
    fun `slugs are capped, hyphen and all`() {
        val long = connectionSlug("clickhouse", "a".repeat(100))
        assertEquals(MAX_SLUG_LENGTH, long.length)
        assertTrue(isConnectionSlug(long))
        // The number still fits inside the cap, and what comes before it never ends with a hyphen.
        val numbered = connectionSlug("clickhouse", "a".repeat(100), setOf(long))
        assertEquals(MAX_SLUG_LENGTH, numbered.length)
        assertTrue(numbered.endsWith("-2"), numbered)
        assertTrue(isConnectionSlug(numbered), numbered)
        assertTrue(isConnectionSlug(connectionSlug("clickhouse", "one two ".repeat(20), setOf("clickhouse"))))
    }

    @Test
    fun `what is a slug and what is not`() {
        assertTrue(isConnectionSlug("clickhouse-acme"))
        assertTrue(isConnectionSlug("a1"))
        // A connection id is itself shaped like a slug: both are accepted as a reference, so both must stay unique.
        assertTrue(isConnectionSlug("79265083-9453-4dbe-bdc0-19e5ebb2791b"))
        assertFalse(isConnectionSlug(""))
        assertFalse(isConnectionSlug("-acme"))
        assertFalse(isConnectionSlug("acme-"))
        assertFalse(isConnectionSlug("click--house"))
        assertFalse(isConnectionSlug("ClickHouse"))
        assertFalse(isConnectionSlug("click house"))
        assertFalse(isConnectionSlug("a".repeat(MAX_SLUG_LENGTH + 1)))
    }
}
