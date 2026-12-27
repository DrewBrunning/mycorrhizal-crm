package com.mycorrhizal.crm.data.queue

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The queue holds the only copy of typed text, so unlike the cache it may never be wiped to get
 * past a schema change: every version step needs a hand-written migration.
 */
class QueueDatabaseConfigTest {

    @Test
    fun `every version pair up to the current version has a migration`() {
        val steps = QUEUE_MIGRATIONS.map { it.startVersion to it.endVersion }

        assertEquals((1 until QUEUE_DB_VERSION).map { it to it + 1 }, steps.sortedBy { it.first })
    }

    @Test
    fun `no destructive fallback is configured`() {
        val sources = File("src/main/kotlin/com/mycorrhizal/crm/data/queue")
            .walk()
            .filter { it.extension == "kt" }
            .toList()

        assertTrue("queue sources not found", sources.any { "databaseBuilder" in it.readText() })
        sources.forEach { source ->
            assertTrue(
                "${source.name} must not configure a destructive fallback",
                ".fallbackToDestructive" !in source.readText(),
            )
        }
    }
}
