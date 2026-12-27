package com.mycorrhizal.crm.data.queue

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RecoveryDaoTest {

    private lateinit var db: QueueDatabase
    private lateinit var dao: RecoveryDao

    @Before
    fun setUp() {
        db = inMemoryQueueDatabase()
        dao = db.recoveryDao()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `recording the same loss twice keeps the first entry only`() = runBlocking {
        dao.insert(recoveryEntry("r1", content = "first"))

        assertEquals(-1L, dao.insert(recoveryEntry("r2", content = "second")))
        assertEquals(1, dao.countByOwner("p1:1"))
        assertEquals("first", dao.getById("p1:1", "r1")?.content)
    }

    @Test
    fun `the same source id from the other source is a different loss`() = runBlocking {
        dao.insert(recoveryEntry("r1", source = RecoverySource.INTERACTION))
        dao.insert(recoveryEntry("r2", source = RecoverySource.QUEUE))

        assertEquals(2, dao.countByOwner("p1:1"))
    }

    @Test
    fun `entries of another owner are invisible and unchangeable`() = runBlocking {
        dao.insert(recoveryEntry("old", "p1:1", sourceId = "a", lostAt = 1))
        dao.insert(recoveryEntry("new", "p1:1", sourceId = "b", lostAt = 2))
        dao.insert(recoveryEntry("other", "p1:2", sourceId = "c"))

        assertNull(dao.getById("p1:1", "other"))
        assertEquals(listOf("new", "old"), dao.observeByOwner("p1:1").first().map { it.id })
        assertEquals(2, dao.countByOwner("p1:1"))
        assertEquals(0, dao.markSeen("p1:1", "other"))
        assertEquals(0, dao.deleteById("p1:1", "other"))
        assertEquals(false, dao.getById("p1:2", "other")?.seen)
    }

    @Test
    fun `an entry is marked seen once and can be removed`() = runBlocking {
        dao.insert(recoveryEntry("r1"))

        assertEquals(1, dao.markSeen("p1:1", "r1"))
        assertEquals(0, dao.markSeen("p1:1", "r1"))
        assertTrue(dao.getById("p1:1", "r1")!!.seen)
        assertEquals(1, dao.deleteById("p1:1", "r1"))
    }

    @Test
    fun `the dropped count accumulates per owner`() = runBlocking {
        assertEquals(0, dao.droppedCount("p1:1"))

        dao.addDropped("p1:1", 2)
        dao.addDropped("p1:1", 3)
        dao.addDropped("p1:2", 1)

        assertEquals(5, dao.droppedCount("p1:1"))
        assertEquals(1, dao.droppedCount("p1:2"))
    }

    @Test
    fun `removing other owners removes their entries and dropped counts`() = runBlocking {
        dao.insert(recoveryEntry("a", "p1:1", sourceId = "a"))
        dao.insert(recoveryEntry("b", "p1:2", sourceId = "b"))
        dao.insert(recoveryEntry("c", "p1:2", sourceId = "c"))
        dao.addDropped("p1:1", 1)
        dao.addDropped("p1:2", 4)

        assertEquals(listOf(OwnerCount("p1:2", 2)), dao.otherOwners("p1:1"))
        assertEquals(listOf(OwnerCount("p1:1", 1), OwnerCount("p1:2", 2)), dao.countsByOwner())

        assertEquals(2, dao.deleteOtherOwners("p1:1"))
        assertEquals(listOf(OwnerCount("p1:1", 1)), dao.countsByOwner())
        assertEquals(1, dao.droppedCount("p1:1"))
        assertEquals(0, dao.droppedCount("p1:2"))
    }
}
