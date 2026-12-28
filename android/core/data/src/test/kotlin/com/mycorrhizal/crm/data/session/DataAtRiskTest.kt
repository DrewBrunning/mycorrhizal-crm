package com.mycorrhizal.crm.data.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.data.local.AppDatabase
import com.mycorrhizal.crm.data.local.PendingInteraction
import com.mycorrhizal.crm.data.queue.QueueDatabase
import com.mycorrhizal.crm.data.queue.QueueDatabaseHolder
import com.mycorrhizal.crm.data.queue.inMemoryQueueDatabase
import com.mycorrhizal.crm.data.queue.pendingWrite
import com.mycorrhizal.crm.data.queue.recoveryEntry
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import java.io.File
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
            QueueDatabaseHolder(File(context.cacheDir, "risk.db"), opener, Dispatchers.IO)
        )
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
            manager().dataAtRisk()
        )
    }

    @Test
    fun `a queue that cannot be opened is at risk although it cannot be counted`() = runTest {
        database.pendingInteractionDao().insert(row())

        val risk = manager { error("not a database") }.dataAtRisk()

        assertEquals(DataAtRisk(0, 1, 0, unreadable = true), risk)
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
}
