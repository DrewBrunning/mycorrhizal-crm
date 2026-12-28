package com.mycorrhizal.crm.data.queue

import android.database.sqlite.SQLiteConstraintException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PendingWriteDaoTest {

    private lateinit var db: QueueDatabase
    private lateinit var dao: PendingWriteDao

    @Before
    fun setUp() {
        db = inMemoryQueueDatabase()
        dao = db.pendingWriteDao()
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `an inserted row is read back with every column`() = runBlocking {
        val row = pendingWrite().copy(
            kind = QueueKind.ACTIVITY,
            entryDate = "2026-12-27",
            firstSentAt = 5,
            keyWindowHours = 24,
            serverErrors = 3,
            nextAttemptAt = 9,
            failure = """{"status":404}"""
        )
        dao.insert(row)

        assertEquals(row, dao.getById("p1:1", "w1"))
    }

    @Test
    fun `inserting a second row with the same local id fails instead of replacing the first`() {
        runBlocking { dao.insert(pendingWrite()) }

        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking { dao.insert(pendingWrite().copy(body = "other")) }
        }
        runBlocking { assertEquals("""{"content":"hello"}""", dao.getById("p1:1", "w1")?.body) }
    }

    @Test
    fun `rows of another owner are not read, listed or counted`() = runBlocking {
        dao.insert(pendingWrite("w1", "p1:1", createdAt = 2))
        dao.insert(pendingWrite("w0", "p1:1", createdAt = 1))
        dao.insert(pendingWrite("w2", "p1:2"))

        assertNull(dao.getById("p1:1", "w2"))
        assertEquals(listOf("w0", "w1"), dao.observeByOwner("p1:1").first().map { it.localId })
        assertEquals(2, dao.countByOwner("p1:1"))
    }

    @Test
    fun `the state changes only for the owner's row in the expected state`() = runBlocking {
        dao.insert(pendingWrite("w1", "p1:1"))

        assertEquals(
            0,
            dao.changeState("p1:2", "w1", PendingWriteState.PENDING, PendingWriteState.SENDING)
        )
        assertEquals(
            0,
            dao.changeState("p1:1", "w1", PendingWriteState.FAILED, PendingWriteState.SENDING)
        )
        assertEquals(PendingWriteState.PENDING, dao.getById("p1:1", "w1")?.state)

        assertEquals(
            1,
            dao.changeState("p1:1", "w1", PendingWriteState.PENDING, PendingWriteState.SENDING)
        )
        assertEquals(PendingWriteState.SENDING, dao.getById("p1:1", "w1")?.state)
    }

    @Test
    fun `delete by id does not remove another owner's row`() = runBlocking {
        dao.insert(pendingWrite("w1", "p1:1"))

        assertEquals(0, dao.deleteById("p1:2", "w1"))
        assertEquals(1, dao.countByOwner("p1:1"))
        assertEquals(1, dao.deleteById("p1:1", "w1"))
        assertEquals(0, dao.countByOwner("p1:1"))
    }

    @Test
    fun `other owners are listed with counts and can be removed`() = runBlocking {
        dao.insert(pendingWrite("a", "p1:1"))
        dao.insert(pendingWrite("b", "p1:2"))
        dao.insert(pendingWrite("c", "p1:2"))
        dao.insert(pendingWrite("d", "p2:1"))

        assertEquals(listOf(OwnerCount("p1:2", 2), OwnerCount("p2:1", 1)), dao.otherOwners("p1:1"))
        assertEquals(
            listOf(OwnerCount("p1:1", 1), OwnerCount("p1:2", 2), OwnerCount("p2:1", 1)),
            dao.countsByOwner()
        )

        assertEquals(3, dao.deleteOtherOwners("p1:1"))
        assertEquals(listOf(OwnerCount("p1:1", 1)), dao.countsByOwner())
    }
}
