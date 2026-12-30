package com.mycorrhizal.crm.data.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.data.local.AppDatabase
import com.mycorrhizal.crm.data.local.PendingInteraction
import com.mycorrhizal.crm.data.queue.PendingWrite
import com.mycorrhizal.crm.data.queue.PendingWriteState
import com.mycorrhizal.crm.data.queue.QueueDatabase
import com.mycorrhizal.crm.data.queue.QueueDatabaseHolder
import com.mycorrhizal.crm.data.queue.QueueHolds
import com.mycorrhizal.crm.data.queue.inMemoryQueueDatabase
import com.mycorrhizal.crm.data.queue.pendingWrite
import com.mycorrhizal.crm.data.queue.recoveryEntry
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import com.mycorrhizal.crm.domain.repository.SessionState
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Issue #4326: [SessionManager.dataAtRisk] over real databases. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DataAtRiskTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val database =
        Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val queueDatabase = inMemoryQueueDatabase()
    private val holds = QueueHolds()
    private val now = Instant.parse("2026-03-04T10:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    @After
    fun close() {
        database.close()
        queueDatabase.close()
    }

    private fun manager(opener: () -> QueueDatabase = { queueDatabase }) = DefaultSessionManager(
        tokenStorage = FakeTokenStorage(),
        prefsStorage = FakeSessionPrefsStorage(),
        dataAtRiskSource = DatabaseDataAtRiskSource(
            database,
            QueueDatabaseHolder(File(context.cacheDir, "risk.db"), opener, Dispatchers.IO),
            holds,
            clock
        ),
        newProfileId = { "p1" }
    )

    private fun row(owner: String? = null, synced: Boolean = false, failed: Boolean = false) =
        PendingInteraction(
            timestampMillis = 1,
            kind = "call",
            synced = synced,
            ownerKey = owner,
            failedPermanently = failed
        )

    @Test
    fun `nothing stored is nothing at risk`() = runTest {
        val risk = manager().dataAtRisk()

        assertEquals(DataAtRisk(0, 0, 0), risk)
        assertFalse(risk.any)
    }

    @Test
    fun `every owner is counted, tagged and parked rows included, synced rows not`() = runTest {
        val interactions = database.pendingInteractionDao()
        interactions.insert(row())
        interactions.insert(row(owner = "p1:1"))
        interactions.insert(row(owner = "p2:9", failed = true))
        interactions.insert(row(failed = true))
        interactions.insert(row(synced = true))
        queueDatabase.pendingWriteDao().insert(pendingWrite("w1", ownerKey = "p1:1"))
        queueDatabase.pendingWriteDao().insert(pendingWrite("w2", ownerKey = "p2:9"))
        queueDatabase.recoveryDao().insert(recoveryEntry("r1", ownerKey = "p1:1", sourceId = "a"))
        queueDatabase.recoveryDao().insert(recoveryEntry("r2", ownerKey = "p3:2", sourceId = "b"))
        queueDatabase.recoveryDao().insert(recoveryEntry("r3", ownerKey = "p3:2", sourceId = "c"))

        assertEquals(
            DataAtRisk(unsentItems = 2, interactions = 4, possibleLosses = 3),
            manager().dataAtRisk().copy(sendable = 0)
        )
    }

    @Test
    fun `a queue that cannot be opened is at risk although it cannot be counted`() = runTest {
        database.pendingInteractionDao().insert(row())

        val risk = manager { error("not a database") }.dataAtRisk()

        assertEquals(DataAtRisk(0, 1, 0, unreadable = true), risk.copy(sendable = 0))
        assertTrue(DataAtRisk(0, 0, 0, unreadable = true).any)
    }

    @Test
    fun `a switch with only queued items asks before wiping`() = runTest {
        val manager = manager()
        manager.addRemoteProfile("b", "https://b.example")
        val other = manager.profiles().single().id
        queueDatabase.pendingWriteDao().insert(pendingWrite("w1"))

        val result = manager.switchProfile(other)

        assertEquals(SwitchProfileResult.NeedsConfirmation(DataAtRisk(1, 0, 0)), result)
        assertEquals(null, manager.activeProfileId())
    }

    @Test
    fun `a database that cannot be read is at risk`() = runTest {
        database.openHelper.writableDatabase.execSQL("DROP TABLE pending_interactions")

        assertEquals(DataAtRisk(0, 0, 0, unreadable = true), manager().dataAtRisk())
    }

    // --- issue #4418: how much of it "Send now" could send -----------------------

    private suspend fun signedIn(opener: () -> QueueDatabase = { queueDatabase }) =
        manager(opener).also {
            it.init()
            it.setSession("https://crm.example.test", "jwt", SessionState(userId = 1))
        }

    private suspend fun canSend(manager: SessionManager): Boolean {
        val gate = DataLossGate(manager) { true }
        gate.request { }
        return gate.prompt.value!!.canSend
    }

    private suspend fun assertQueueRow(name: String, write: PendingWrite, sendable: Boolean) {
        val manager = signedIn()
        queueDatabase.pendingWriteDao().insert(write)

        assertEquals(
            name,
            DataAtRisk(1, 0, 0, sendable = if (sendable) 1 else 0),
            manager.dataAtRisk()
        )
        assertEquals(name, sendable, canSend(manager))
        queueDatabase.pendingWriteDao().deleteById(write.ownerKey, write.localId)
    }

    @Test
    fun `a refused item cannot be sent`() = runTest {
        assertQueueRow("failed", pendingWrite(state = PendingWriteState.FAILED), false)
    }

    @Test
    fun `an item that needs review cannot be sent`() = runTest {
        assertQueueRow("needs review", pendingWrite(state = PendingWriteState.NEEDS_REVIEW), false)
    }

    @Test
    fun `an item for another server address cannot be sent`() = runTest {
        val moved = pendingWrite().copy(serverUrl = "https://old.example.test")
        assertQueueRow("other address", moved, false)
    }

    @Test
    fun `another user's item cannot be sent`() = runTest {
        assertQueueRow("other owner", pendingWrite(ownerKey = "p1:2"), false)
    }

    @Test
    fun `an item waiting for its next attempt cannot be sent`() = runTest {
        val waiting = pendingWrite().copy(nextAttemptAt = now.toEpochMilli() + 1)
        assertQueueRow("backed off", waiting, false)
    }

    @Test
    fun `an item open in an editor cannot be sent`() = runTest {
        holds.hold("w1")
        assertQueueRow("in an editor", pendingWrite("w1"), false)

        holds.release("w1")
        assertQueueRow("released", pendingWrite("w1"), true)
    }

    @Test
    fun `a waiting, interrupted or due item can be sent`() = runTest {
        assertQueueRow("pending", pendingWrite(), true)
        assertQueueRow("sending", pendingWrite(state = PendingWriteState.SENDING), true)
        assertQueueRow("due", pendingWrite().copy(nextAttemptAt = now.toEpochMilli()), true)
    }

    @Test
    fun `a parked or retained call cannot be sent`() = runTest {
        val manager = signedIn()
        database.pendingInteractionDao().insert(row(failed = true))
        assertEquals(DataAtRisk(0, 1, 0, sendable = 0), manager.dataAtRisk())
        assertFalse("parked", canSend(manager))

        database.pendingInteractionDao().insert(row(owner = "p1:1"))
        assertEquals(DataAtRisk(0, 2, 0, sendable = 0), manager.dataAtRisk())
        assertFalse("retained", canSend(manager))
    }

    @Test
    fun `one sendable item among others offers the send and changes no count`() = runTest {
        val manager = signedIn()
        val writes = queueDatabase.pendingWriteDao()
        writes.insert(pendingWrite("w1"))
        writes.insert(pendingWrite("w2", state = PendingWriteState.FAILED))
        queueDatabase.recoveryDao().insert(recoveryEntry())
        val interactions = database.pendingInteractionDao()
        interactions.insert(row())
        interactions.insert(row(failed = true))
        interactions.insert(row(synced = true))

        assertEquals(DataAtRisk(2, 2, 1, sendable = 2), manager.dataAtRisk())
        assertTrue(canSend(manager))
    }

    @Test
    fun `a waiting call can be sent although the queue cannot be opened`() = runTest {
        val manager = signedIn { error("not a database") }
        database.pendingInteractionDao().insert(row())

        assertEquals(DataAtRisk(0, 1, 0, unreadable = true, sendable = 1), manager.dataAtRisk())
        assertTrue(canSend(manager))
    }
}
