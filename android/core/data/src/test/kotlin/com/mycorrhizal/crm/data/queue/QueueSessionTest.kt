package com.mycorrhizal.crm.data.queue

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.data.local.AppDatabase
import com.mycorrhizal.crm.data.local.LocalDataCleaner
import com.mycorrhizal.crm.data.session.DefaultSessionManager
import com.mycorrhizal.crm.data.session.FakeSessionPrefsStorage
import com.mycorrhizal.crm.data.session.FakeTokenStorage
import com.mycorrhizal.crm.data.session.PendingWipeException
import com.mycorrhizal.crm.data.session.ProfileUpdate
import com.mycorrhizal.crm.domain.repository.SessionState
import java.io.File
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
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

private class MemoryNoticeStore : QueueRemovedNoticeStore {
    val all = MutableStateFlow(emptyList<QueueRemovedNotice>())
    override val notices: Flow<List<QueueRemovedNotice>> = all
    override suspend fun save(notice: QueueRemovedNotice) =
        all.update { list -> list.filterNot { it.ownerKey == notice.ownerKey } + notice }

    override suspend fun delete(ownerKey: String) =
        all.update { list -> list.filterNot { it.ownerKey == ownerKey } }

    override suspend fun deleteProfile(profileId: String) =
        all.update { list -> list.filterNot { it.ownerKey.startsWith("$profileId:") } }
}

/** ADR 0052, issue #4321: the session manager, the cleaner and both databases together. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QueueSessionTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val cache =
        Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    private val queueDb =
        Room.inMemoryDatabaseBuilder(context, QueueDatabase::class.java).build()
    private val blocked = File(context.filesDir, "blocked.db")

    private val holder = QueueDatabaseHolder(blocked, { queueDb }, Dispatchers.IO)
    private val tokens = FakeTokenStorage()
    private val prefs = FakeSessionPrefsStorage()
    private val notices = MemoryNoticeStore()
    private val now = Instant.parse("2026-03-04T10:00:00Z")
    private lateinit var manager: DefaultSessionManager

    @Before
    fun setUp() = runBlocking {
        manager = process(holder)
        signIn(1)
    }

    @After
    fun tearDown() {
        cache.close()
        queueDb.close()
        blocked.deleteRecursively()
    }

    /** A process start over the same stored session, with [queue] as its queue database. */
    private suspend fun process(queue: QueueDatabaseHolder) = DefaultSessionManager(
        tokenStorage = tokens,
        prefsStorage = prefs,
        localDataCleaner = LocalDataCleaner(context, cache, queue),
        queueCleanup = QueueRemovalRecorder(queue, notices, Clock.fixed(now, ZoneOffset.UTC)),
        newProfileId = { "p1" }
    ).also { it.init() }

    private suspend fun signIn(userId: Int) = manager.setSession(
        "https://crm.example.test",
        "jwt-$userId",
        SessionState(userId = userId)
    )

    private suspend fun queueTwoNotesAndOneLoss() {
        queueDb.pendingWriteDao().insert(pendingWrite("w1"))
        queueDb.pendingWriteDao().insert(pendingWrite("w2"))
        queueDb.recoveryDao().insert(recoveryEntry())
        queueDb.recoveryDao().addDropped("p1:1", 5)
    }

    private suspend fun rows(owner: String = "p1:1") =
        queueDb.pendingWriteDao().countByOwner(owner) +
            queueDb.recoveryDao().countByOwner(owner)

    /** A process whose queue database opens only while [opens] says so. */
    private suspend fun processWithQueue(opens: () -> Boolean) = process(
        QueueDatabaseHolder(
            blocked,
            { if (opens()) queueDb else error("cannot open") },
            Dispatchers.IO
        )
    )

    private val userOneNotice = listOf(QueueRemovedNotice("p1:1", 3, now.toEpochMilli()))

    @Test
    fun `an expired session keeps unsent items for the same user`() = runBlocking {
        queueTwoNotesAndOneLoss()

        manager.clearSession(retainOutbox = true)
        signIn(1)

        assertEquals(3, rows())
        assertEquals(emptyList<QueueRemovedNotice>(), notices.all.value)
    }

    @Test
    fun `signing out erases everything`() = runBlocking {
        queueTwoNotesAndOneLoss()

        manager.clearSession()

        assertEquals(0, rows())
        assertEquals(0, queueDb.recoveryDao().droppedCount("p1:1"))
    }

    @Test
    fun `a failed queue wipe is retried before anyone signs in`() = runBlocking {
        queueTwoNotesAndOneLoss()
        // A queue that can be neither opened nor deleted: its path is a non-empty directory.
        File(blocked, "child").apply {
            parentFile?.mkdirs()
            writeText("x")
        }
        manager = process(
            QueueDatabaseHolder(blocked, { error("not a database") }, Dispatchers.IO)
        )

        manager.clearSession()
        val refused = runCatching { signIn(2) }.exceptionOrNull()

        assertTrue("$refused", refused is PendingWipeException)
        assertTrue("$refused", generateSequence(refused) { it.cause }.any { it is IOException })
        assertEquals(3, rows())

        manager = process(holder)
        signIn(2)
        assertEquals(0, rows())
    }

    @Test
    fun `another user's sign-in removes the rows and leaves the owner a count`() = runBlocking {
        queueTwoNotesAndOneLoss()
        manager.clearSession(retainOutbox = true)

        signIn(2)

        assertEquals(0, rows())
        assertEquals(0, queueDb.recoveryDao().droppedCount("p1:1"))
        assertEquals(
            listOf(QueueRemovedNotice("p1:1", 3, now.toEpochMilli())),
            notices.all.value
        )
    }

    // --- Issue #4419: the queue could not be opened during another user's sign-in ---

    @Test
    fun `removing other owners fails when the queue cannot be opened`() = runBlocking {
        val queue = QueueDatabaseHolder(blocked, { error("cannot open") }, Dispatchers.IO)

        val failure = runCatching {
            QueueRemovalRecorder(queue, notices, Clock.fixed(now, ZoneOffset.UTC))
                .removeOtherOwners("p1:2")
        }.exceptionOrNull()

        assertTrue("$failure", failure is IOException)
    }

    @Test
    fun `rows another user's sign-in could not remove are gone when their owner returns`() =
        runBlocking {
            queueTwoNotesAndOneLoss()
            manager.clearSession(retainOutbox = true)
            var opens = false
            manager = processWithQueue { opens }
            signIn(2)
            assertEquals(3, rows())
            manager.clearSession(retainOutbox = true)
            opens = true

            signIn(1)

            assertEquals(0, rows())
            assertEquals(0, queueDb.recoveryDao().droppedCount("p1:1"))
            assertEquals(userOneNotice, notices.all.value)
            assertEquals("p1:1", manager.queueOwner()?.ownerKey)
        }

    @Test
    fun `the owed removal also runs when the owner returns with a two-step sign-in`() =
        runBlocking {
            queueTwoNotesAndOneLoss()
            manager.clearSession(retainOutbox = true)
            var opens = false
            manager = processWithQueue { opens }
            signIn(2)
            manager.clearSession(retainOutbox = true)
            opens = true

            manager.setSession("https://crm.example.test", "jwt-1", SessionState())
            manager.setProfileIfCurrent(ProfileUpdate(userId = 1), manager.sessionGeneration())

            assertEquals(0, rows())
            assertEquals(userOneNotice, notices.all.value)
        }

    @Test
    fun `an owed removal runs at the next start`() = runBlocking {
        queueTwoNotesAndOneLoss()
        manager.clearSession(retainOutbox = true)
        manager = processWithQueue { false }
        signIn(2)

        manager = process(holder)

        assertEquals(0, rows())
        assertEquals(userOneNotice, notices.all.value)
        assertEquals("p1:2", manager.queueOwner()?.ownerKey)
    }

    @Test
    fun `a returning owner cannot use rows whose removal still fails, and they go later`() =
        runBlocking {
            queueTwoNotesAndOneLoss()
            manager.clearSession(retainOutbox = true)
            manager = processWithQueue { false }
            signIn(2)
            manager.clearSession(retainOutbox = true)

            signIn(1)

            assertEquals("jwt-1", manager.bearerToken())
            assertNull(manager.queueOwner())

            // The failed retry must not make user 1 the owner whose rows are kept.
            manager = process(holder)
            assertEquals(0, rows())
            assertEquals(userOneNotice, notices.all.value)
        }

    @Test
    fun `the same user's rows survive an owed removal`() = runBlocking {
        queueTwoNotesAndOneLoss()
        manager.clearSession(retainOutbox = true)
        manager = processWithQueue { false }
        signIn(1)
        assertNull(manager.queueOwner())

        manager = process(holder)

        assertEquals(3, rows())
        assertEquals(emptyList<QueueRemovedNotice>(), notices.all.value)
        assertEquals("p1:1", manager.queueOwner()?.ownerKey)
    }
}
