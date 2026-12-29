package com.mycorrhizal.crm.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.data.queue.QueueDatabase
import com.mycorrhizal.crm.data.queue.QueueDatabaseHolder
import com.mycorrhizal.crm.data.queue.pendingWrite
import com.mycorrhizal.crm.data.queue.recoveryEntry
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #385: [LocalDataCleaner] is what actually runs on logout / an
 * invalid-token account removal, so its two effects — wiping the Room mirror
 * and deleting the cached-image directory — are exercised directly against a
 * real (unencrypted, in-memory) [AppDatabase] and a real Robolectric
 * [Context.cacheDir], rather than only asserted on source text the way
 * [RoomEncryptionGuardTest] must for the SQLCipher-specific pieces.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LocalDataCleanerTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var cleaner: LocalDataCleaner
    private lateinit var queueDb: QueueDatabase
    private lateinit var queue: QueueDatabaseHolder
    private lateinit var blocked: File

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        queueDb = Room.inMemoryDatabaseBuilder(context, QueueDatabase::class.java).build()
        queue = QueueDatabaseHolder(
            File(context.filesDir, "unused.db"),
            { queueDb },
            Dispatchers.IO
        )
        blocked = File(context.filesDir, "blocked-queue.db")
        cleaner = LocalDataCleaner(context, db, queue)
    }

    @After
    fun teardown() {
        db.close()
        queueDb.close()
        blocked.deleteRecursively()
    }

    /** A queue that can neither be opened nor deleted: its path is a non-empty directory. */
    private fun unwipeableQueue(): QueueDatabaseHolder {
        File(blocked, "child").apply {
            parentFile?.mkdirs()
            writeText("x")
        }
        return QueueDatabaseHolder(blocked, { error("not a database") }, Dispatchers.IO)
    }

    private suspend fun seedBothDatabases() {
        db.cachedContactDao().upsert(CachedContact(id = 1, fn = "Alice", firstname = "Alice"))
        db.pendingInteractionDao().insert(PendingInteraction(timestampMillis = 1, kind = "call"))
        queueDb.pendingWriteDao().insert(pendingWrite())
        queueDb.recoveryDao().insert(recoveryEntry())
    }

    private suspend fun queueRows(): Pair<Int, Int> =
        queueDb.pendingWriteDao().countByOwner("p1:1") to
            queueDb.recoveryDao().countByOwner("p1:1")

    @Test
    fun `clear erases both databases`() = runBlocking {
        seedBothDatabases()

        cleaner.clear()

        assertNull(db.cachedContactDao().getById(1))
        assertEquals(0 to 0, queueRows())
    }

    @Test
    fun `clearKeepingOutbox leaves the queue database alone`() = runBlocking {
        seedBothDatabases()

        cleaner.clearKeepingOutbox()

        assertNull(db.cachedContactDao().getById(1))
        assertEquals(1 to 1, queueRows())
    }

    @Test
    fun `clearKeepingQueue wipes the whole cache, outbox and files, and keeps the queue`() =
        runBlocking {
            seedBothDatabases()
            val cached = File(context.cacheDir, "photo.jpg").apply {
                parentFile?.mkdirs()
                writeText("bytes")
            }

            cleaner.clearKeepingQueue()

            assertNull(db.cachedContactDao().getById(1))
            assertEquals(0, db.pendingInteractionDao().getAllUnsynced().size)
            assertFalse(cached.exists())
            assertEquals(1 to 1, queueRows())
        }

    @Test
    fun `clearLateWrites drops the cache and keeps the queue`() = runBlocking {
        seedBothDatabases()

        cleaner.clearLateWrites()

        assertNull(db.cachedContactDao().getById(1))
        assertEquals(1 to 1, queueRows())
    }

    @Test
    fun `clear throws when the queue database cannot be wiped`() = runBlocking {
        val failing = LocalDataCleaner(context, db, unwipeableQueue())

        val failure = runCatching { failing.clear() }.exceptionOrNull()

        assertTrue("$failure", failure is IOException)
    }

    @Test
    fun `a failing cache wipe makes clear throw and the queue survives a kill`() = runBlocking {
        queueDb.pendingWriteDao().insert(pendingWrite())
        val dying = mockk<AppDatabase>(relaxed = true) {
            every { clearAllTables() } throws IllegalStateException("killed")
        }
        val failing = LocalDataCleaner(context, dying, queue)

        assertTrue(runCatching { failing.clear() }.isFailure)
        assertTrue(runCatching { failing.clearKeepingQueue() }.isFailure)

        assertEquals(1, queueDb.pendingWriteDao().countByOwner("p1:1"))
    }

    @Test
    fun `clear wipes cached rows and deletes cached files`() = runBlocking {
        db.cachedContactDao().upsert(CachedContact(id = 1, fn = "Alice", firstname = "Alice"))
        val cachedFile = File(context.cacheDir, "leftover-photo.jpg").apply {
            parentFile?.mkdirs()
            writeText("stale profile photo bytes")
        }
        assertFalse("test setup sanity check", !cachedFile.exists())

        cleaner.clear()

        assertNull(
            "clear() must wipe the Room mirror (offline PII)",
            db.cachedContactDao().getById(1)
        )
        assertFalse(
            "clear() must delete the cached-image directory",
            cachedFile.exists()
        )
    }

    @Test
    fun `clear is a no-op on an already-empty cache`() = runBlocking {
        // Nothing cached, no cacheDir contents — must not throw.
        cleaner.clear()

        assertNull(db.cachedContactDao().getById(1))
    }

    @Test
    fun `clearKeepingOutbox keeps unsynced outbox rows with their ids and owner but wipes the cache`() =
        runBlocking {
            db.cachedContactDao().upsert(CachedContact(id = 1, fn = "Alice", firstname = "Alice"))
            val dao = db.pendingInteractionDao()
            dao.insert(
                PendingInteraction(
                    id = 41,
                    timestampMillis = 1,
                    kind = "call",
                    idempotencyKey = "k1"
                )
            )
            dao.insert(
                PendingInteraction(
                    id = 42,
                    timestampMillis = 2,
                    kind = "message",
                    idempotencyKey = "k2"
                )
            )
            dao.insert(
                PendingInteraction(id = 43, timestampMillis = 3, kind = "call", synced = true)
            )
            dao.assignOwner("p1:7", "https://a.example")

            cleaner.clearKeepingOutbox()

            assertNull("the cache is wiped", db.cachedContactDao().getById(1))
            val kept = dao.getAllUnsynced()
            assertEquals(listOf(41L, 42L), kept.map { it.id })
            assertEquals(listOf("k1", "k2"), kept.map { it.idempotencyKey })
            assertEquals(listOf("p1:7", "p1:7"), kept.map { it.ownerKey })
            // Issue #4316: without its address a kept row could not be matched to its server.
            assertEquals(List(2) { "https://a.example" }, kept.map { it.ownerServerUrl })
        }

    @Test
    fun `clear wipes the notes, occasion attendees, gifts and sync state mirrors`() = runBlocking {
        db.cachedNoteDao().upsert(CachedNote(id = 1, content = "secret note", contactId = 3))
        db.cachedGiftDao().upsert(
            CachedGift(
                id = "g1",
                entityId = "uid-1",
                occasion = "secret occasion",
                description = "secret gift",
                notes = "secret gift note"
            )
        )
        db.cachedOccasionEventDao().upsert(CachedOccasionEvent(id = "e1", title = "secret event"))
        db.cachedOccasionEventDao().upsertAttendees(
            listOf(
                CachedOccasionEventAttendee(id = "a1", eventId = "e1", entityId = "uid-1")
            )
        )
        db.cacheSyncStateDao().upsert(CacheSyncState(surface = CacheSurfaces.NOTES, rowCount = 1))

        cleaner.clear()

        assertTrue(db.cachedNoteDao().getAll().isEmpty())
        assertTrue(db.cachedGiftDao().getForContact("uid-1").isEmpty())
        assertTrue(db.cachedOccasionEventDao().getAll().isEmpty())
        assertTrue(db.cachedOccasionEventDao().getAllAttendees().isEmpty())
        assertTrue(db.cacheSyncStateDao().getAll().isEmpty())
    }

    @Test
    fun `clear still wipes the outbox`() = runBlocking {
        db.pendingInteractionDao().insert(PendingInteraction(timestampMillis = 1, kind = "call"))

        cleaner.clear()

        assertEquals(0, db.pendingInteractionDao().getAllUnsynced().size)
    }
}
