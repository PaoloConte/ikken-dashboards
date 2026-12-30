package ikken.store

import ikken.core.source.Source
import ikken.core.source.SourceSaved
import ikken.shared.SourceDataType
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

class SqlSourceStoreOnSqliteTest : SqlSourceStoreTest(TestDatabase.Sqlite())

class SqlSourceStoreOnPostgresTest : SqlSourceStoreTest(TestDatabase.Postgres())

abstract class SqlSourceStoreTest(private val database: TestDatabase) {
    private val store = database.open()
    private val sources = store.sources
    private val now = Instant.parse("2026-09-20T10:15:30.123Z")

    private val logs = Source(
        id = "s1",
        name = "App logs",
        slug = "app-logs",
        connection = "clickhouse-telemetry",
        dataType = SourceDataType.LOG,
        schema = "telemetry",
        table = "logs",
        timestampColumn = "timestamp",
        defaultSelect = listOf("timestamp", "message", "attrs['host'] AS host"),
        bodyColumn = "message",
        severityColumn = "level",
        serviceColumn = "app",
        facetColumns = listOf("app", "level"),
        createdAt = now,
        updatedAt = now,
    )

    private fun test(body: suspend () -> Unit) = runBlocking { body() }

    @AfterTest
    fun close() = database.close()

    @Test
    fun aSourceRoundTripsAndIsFoundByItsIdAndByItsSlug() = test {
        assertEquals(SourceSaved.OK, sources.insert(logs))

        assertEquals(logs, sources.findByReference("s1"))
        assertEquals(logs, sources.findByReference("app-logs"))
        assertNull(sources.findByReference("missing"))
    }

    @Test
    fun onlyOneSourceIsTheDefaultAtATime() = test {
        val other = logs.copy(id = "s2", name = "Other", slug = "other")
        assertEquals(SourceSaved.OK, sources.insert(logs.copy(isDefault = true)))
        assertEquals(SourceSaved.OK, sources.insert(other.copy(isDefault = true)))

        // The one saved last has it, and it was taken from the one that had it.
        assertEquals(listOf("s2"), sources.list().filter { it.isDefault }.map { it.id })

        // Back on the first, by an update this time.
        assertEquals(SourceSaved.OK, sources.update(logs.copy(isDefault = true)))
        assertEquals(listOf("s1"), sources.list().filter { it.isDefault }.map { it.id })

        // Saving one that is not the default leaves the one that is alone.
        assertEquals(SourceSaved.OK, sources.update(other.copy(name = "Other, renamed")))
        assertEquals(listOf("s1"), sources.list().filter { it.isDefault }.map { it.id })

        // And it can be given up without another taking it.
        assertEquals(SourceSaved.OK, sources.update(logs))
        assertTrue(sources.list().none { it.isDefault })
    }

    @Test
    fun everyOptionalColumnMayBeAbsent() = test {
        val bare = logs.copy(
            id = "s2",
            name = "Bare",
            slug = "bare",
            defaultSelect = listOf("timestamp"),
            bodyColumn = null,
            severityColumn = null,
            serviceColumn = null,
            facetColumns = null,
        )
        assertEquals(SourceSaved.OK, sources.insert(bare))
        assertEquals(bare, sources.findByReference("s2"))

        // No facets at all is not the same as the automatic ones (contract 08 §3c).
        val noFacets = logs.copy(id = "s3", name = "No facets", slug = "no-facets", facetColumns = emptyList())
        assertEquals(SourceSaved.OK, sources.insert(noFacets))
        assertEquals(noFacets, sources.findByReference("s3"))
    }

    @Test
    fun theNameAndTheSlugAreUnique_andASlugMayNotTakeAnotherSourcesId() = test {
        assertEquals(SourceSaved.OK, sources.insert(logs))

        assertEquals(SourceSaved.NAME_TAKEN, sources.insert(logs.copy(id = "s2", slug = "other")))
        assertEquals(SourceSaved.SLUG_TAKEN, sources.insert(logs.copy(id = "s2", name = "Other")))
        // A reference is looked up by id first, so a slug that is another source's id would shadow it (ADR 0024).
        assertEquals(SourceSaved.SLUG_TAKEN, sources.insert(logs.copy(id = "s2", name = "Other", slug = "s1")))
    }

    @Test
    fun updatingReplacesEveryFieldButTheIdAndTheCreationInstant() = test {
        sources.insert(logs)
        val renamed = logs.copy(
            name = "Renamed",
            table = "logs_v2",
            defaultSelect = listOf("timestamp", "level"),
            severityColumn = null,
            updatedAt = now + 1.days,
        )

        assertEquals(SourceSaved.OK, sources.update(renamed))

        assertEquals(renamed, sources.findByReference("s1"))
        assertEquals(now, sources.findByReference("s1")!!.createdAt)
    }

    @Test
    fun theSourcesOfAConnectionAreFoundByEveryNameItHas() = test {
        sources.insert(logs)
        sources.insert(logs.copy(id = "s2", name = "Traces", slug = "traces", connection = "3f1c-uuid"))
        sources.insert(logs.copy(id = "s3", name = "Other db", slug = "other-db", connection = "postgres-billing"))

        // A source names its connection by id or by slug, so the caller passes both (ADR 0024).
        assertEquals(listOf("App logs", "Traces"), sources.listByConnection(setOf("3f1c-uuid", "clickhouse-telemetry")).map { it.name })
        assertEquals(emptyList(), sources.listByConnection(emptySet()))
        assertEquals(emptyList(), sources.listByConnection(setOf("nothing")))
    }

    @Test
    fun sourcesAreListedByNameAndDeletedById() = test {
        sources.insert(logs.copy(id = "s2", name = "Zeta", slug = "zeta"))
        sources.insert(logs)

        assertEquals(listOf("App logs", "Zeta"), sources.list().map { it.name })
        assertTrue(sources.delete("s1"))
        assertFalse(sources.delete("s1"))
        assertEquals(listOf("Zeta"), sources.list().map { it.name })
    }
}
