package com.mycorrhizal.crm.data.repository

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.data.local.AppDatabase
import com.mycorrhizal.crm.data.local.CachedContact
import com.mycorrhizal.crm.data.local.PendingInteraction as Row
import com.mycorrhizal.crm.data.local.PendingInteractionDao
import com.mycorrhizal.crm.data.queue.OutboxLossRecorder
import com.mycorrhizal.crm.data.queue.QueueDatabase
import com.mycorrhizal.crm.data.queue.QueueDatabaseHolder
import com.mycorrhizal.crm.data.queue.QueueKind
import com.mycorrhizal.crm.data.queue.QueueRowCodec
import com.mycorrhizal.crm.data.queue.RecoveryReason
import com.mycorrhizal.crm.data.queue.RecoverySource
import com.mycorrhizal.crm.data.session.QueueOwner
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.repository.HeldRows
import com.mycorrhizal.crm.domain.repository.OUTBOX_UNSYNCED_CAP
import com.mycorrhizal.crm.domain.repository.PendingInteraction
import com.mycorrhizal.crm.network.NetworkFactory
import io.mockk.coEvery
import io.mockk.mockk
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PendingInteractionRepositoryImplTest {

    // Room's DAO suspend functions hop to Room's query context with withContext. On Room's
    // default background executor that hop races the caller: when the query finishes before
    // the caller checks for suspension the call returns inline, otherwise it suspends. The
    // repository's Unit-returning wrappers (markSynced, deleteSynced, setIdempotencyKey,
    // clearMatchedContact) have a separate bytecode path for each outcome, so which ones ran
    // varied per run and the file's JaCoCo line coverage flapped across the Android coverage
    // ratchet's tolerance. Pinning Room to its own test dispatcher on the test's scheduler
    // makes every DAO hop a real, deterministic suspension (the queued query cannot run until
    // the test body has suspended); the in-transaction test below covers the inline path.
    private val scheduler = TestCoroutineScheduler()
    private val roomDispatcher = StandardTestDispatcher(scheduler, name = "room")

    private lateinit var db: AppDatabase
    private lateinit var repository: PendingInteractionRepositoryImpl
    private lateinit var queueDb: QueueDatabase
    private val session: SessionManager = mockk()
    private var owner: QueueOwner? = QueueOwner("p1:7", SERVER, 24)
    private var hydrated = false
    private var queueUnavailable = false

    private fun runRepoTest(body: suspend () -> Unit) =
        runTest(StandardTestDispatcher(scheduler)) { body() }

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .setQueryCoroutineContext(roomDispatcher)
            // The test dispatcher runs on Robolectric's main (test) thread.
            .allowMainThreadQueries()
            .build()
        queueDb = Room.inMemoryDatabaseBuilder(context, QueueDatabase::class.java)
            .setQueryCoroutineContext(roomDispatcher)
            .allowMainThreadQueries()
            .build()
        coEvery { session.queueOwner() } answers { owner.takeIf { hydrated } }
        coEvery { session.awaitHydrated() } answers { hydrated = true }
        repository = repository()
    }

    private fun repository(dao: PendingInteractionDao = db.pendingInteractionDao()) =
        PendingInteractionRepositoryImpl(
            dao,
            db,
            OutboxLossRecorder(
                QueueDatabaseHolder(
                    File(
                        ApplicationProvider.getApplicationContext<Context>().filesDir,
                        "outbox-loss-test.db"
                    ),
                    { if (queueUnavailable) error("not a database") else queueDb },
                    roomDispatcher
                ),
                db.cachedContactDao(),
                QueueRowCodec(NetworkFactory.moshi()),
                NetworkFactory.moshi(),
                Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC)
            ),
            { session }
        )

    @After
    fun teardown() {
        db.close()
        queueDb.close()
    }

    private fun interaction(
        timestampMillis: Long,
        synced: Boolean = false,
        idempotencyKey: String? = null
    ) = PendingInteraction(
        timestampMillis = timestampMillis,
        kind = "call",
        direction = "incoming",
        phoneNumber = "+15551234567",
        synced = synced,
        idempotencyKey = idempotencyKey
    )

    @Test
    fun `record then unsynced returns the recorded interaction`() = runRepoTest {
        repository.record(interaction(1000L))

        val unsynced = repository.unsynced()

        assertEquals(1, unsynced.size)
        assertEquals("+15551234567", unsynced.single().phoneNumber)
    }

    @Test
    fun `unsynced excludes already-synced rows`() = runRepoTest {
        repository.record(interaction(1000L, synced = true))
        repository.record(interaction(2000L, synced = false))

        val unsynced = repository.unsynced()

        assertEquals(listOf(2000L), unsynced.map { it.timestampMillis })
    }

    @Test
    fun `markSynced flips a row out of the unsynced set`() = runRepoTest {
        repository.record(interaction(1000L))
        val id = repository.unsynced().single().id

        repository.markSynced(id, "2026-08-21T00:00:00Z")

        assertTrue(repository.unsynced().isEmpty())
    }

    @Test
    fun `deleteSynced removes only synced rows`() = runRepoTest {
        repository.record(interaction(1000L))
        val id = repository.unsynced().single().id
        repository.markSynced(id, "2026-08-21T00:00:00Z")
        repository.record(interaction(2000L))

        repository.deleteSynced()

        val remaining = repository.unsynced()
        assertEquals(1, remaining.size)
        assertEquals(2000L, remaining.single().timestampMillis)
    }

    // --- ANDROID-02 (issue #479): idempotency keys + bounded queue ----------

    @Test
    fun `record assigns a fresh idempotency key when the caller supplies none`() = runRepoTest {
        repository.record(interaction(1000L))

        val recorded = repository.unsynced().single()

        assertNotNull("record() must assign an idempotencyKey", recorded.idempotencyKey)
        assertEquals("assigned key must be a UUID", 36, recorded.idempotencyKey!!.length)
    }

    @Test
    fun `record preserves a caller-supplied idempotency key`() = runRepoTest {
        repository.record(interaction(1000L, idempotencyKey = "caller-key"))

        assertEquals("caller-key", repository.unsynced().single().idempotencyKey)
    }

    @Test
    fun `distinct rows get distinct idempotency keys`() = runRepoTest {
        repository.record(interaction(1000L))
        repository.record(interaction(2000L))

        val keys = repository.unsynced().map { it.idempotencyKey }
        assertEquals(2, keys.distinct().size)
    }

    @Test
    fun `setIdempotencyKey persists a key onto an existing row`() = runRepoTest {
        repository.record(interaction(1000L))
        val id = repository.unsynced().single().id

        repository.setIdempotencyKey(id, "replacement-key")

        assertEquals("replacement-key", repository.unsynced().single().idempotencyKey)
    }

    @Test
    fun `clearMatchedContact drops the contact link but keeps the row`() = runRepoTest {
        repository.record(
            interaction(1000L).copy(matchedContactId = 7)
        )
        val id = repository.unsynced().single().id
        assertEquals(7, repository.unsynced().single().matchedContactId)

        repository.clearMatchedContact(id, "k-new")

        val after = repository.unsynced().single()
        assertEquals(null, after.matchedContactId)
        assertEquals("+15551234567", after.phoneNumber)
        assertEquals("k-new", after.idempotencyKey)
    }

    @Test
    fun `the unsynced queue never exceeds the cap - oldest rows are evicted`() = runRepoTest {
        // Insert one more than the cap. Every row is a distinct logical interaction; the
        // bound (ANDROID-02 recommended action 7) must hold no matter how long a device is
        // offline, keeping the NEWEST entries.
        val overflow = OUTBOX_UNSYNCED_CAP + 5
        for (i in 0 until overflow) {
            repository.record(interaction(1000L + i))
        }

        assertEquals(OUTBOX_UNSYNCED_CAP, db.pendingInteractionDao().countUnsynced())
        val kept = repository.unsynced().map { it.timestampMillis }
        assertEquals("the newest entries must survive eviction", 1000L + overflow - 1, kept.max())
        assertEquals("the oldest 5 must be evicted", 1000L + 5, kept.min())
    }

    @Test
    fun `the cap only applies to unsynced rows`() = runRepoTest {
        // A synced row awaiting deleteSynced() cleanup must never be evicted by the unsynced
        // bound (it is the caller's record of what already synced; deleteSynced owns it).
        repository.record(interaction(1000L))
        val id = repository.unsynced().single().id
        repository.markSynced(id, "2026-08-21T00:00:00Z")
        for (i in 0 until OUTBOX_UNSYNCED_CAP) {
            repository.record(interaction(1000L + i + 1))
        }

        assertEquals(OUTBOX_UNSYNCED_CAP, db.pendingInteractionDao().countUnsynced())
        val totalRows = run {
            db.query("SELECT COUNT(*) AS c FROM pending_interactions", null).use { c ->
                c.moveToFirst()
                c.getInt(c.getColumnIndexOrThrow("c"))
            }
        }
        assertEquals(
            "the synced row must remain alongside the capped unsynced set",
            OUTBOX_UNSYNCED_CAP + 1,
            totalRows
        )
    }

    @Test
    fun `keys survive markSynced and are readable until deleteSynced`() = runRepoTest {
        repository.record(interaction(1000L))
        val row = repository.unsynced().single()
        val key = row.idempotencyKey

        repository.markSynced(row.id, "2026-08-21T00:00:00Z")
        // markSynced leaves the row present (synced=1) for deleteSynced cleanup; re-query it by
        // its raw existence to prove the key wasn't lost in the flip.
        val all = run {
            db.query("SELECT idempotencyKey FROM pending_interactions WHERE id = ${row.id}", null)
        }
        all.use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(key, cursor.getString(cursor.getColumnIndexOrThrow("idempotencyKey")))
        }
    }

    @Test
    fun `writes nested in a caller's transaction complete without the DAO suspending`() =
        runRepoTest {
            // Inside an open transaction Room runs DAO calls inline on the transaction's
            // context, so each call returns its result without suspending. Every other test
            // here reaches the DAO through a real suspension (see roomDispatcher), so this is
            // the test that deterministically exercises the repository's no-suspension path.
            db.withTransaction {
                repository.record(interaction(1000L).copy(matchedContactId = 7))
            }
            val id = repository.unsynced().single().id

            db.withTransaction {
                repository.setIdempotencyKey(id, "in-tx-key")
                repository.clearMatchedContact(id, "in-tx-key")
            }
            val row = repository.unsynced().single()
            assertEquals("in-tx-key", row.idempotencyKey)
            assertNull(row.matchedContactId)

            db.withTransaction {
                repository.markSynced(id, "2026-08-21T00:00:00Z")
                repository.deleteSynced()
            }
            val totalRows = db.query("SELECT COUNT(*) FROM pending_interactions", null).use { c ->
                c.moveToFirst()
                c.getInt(0)
            }
            assertEquals("deleteSynced must remove the row markSynced flipped", 0, totalRows)
        }

    @Test
    fun `parking a row nested in a caller's transaction completes without the DAO suspending`() =
        runRepoTest {
            db.withTransaction { repository.record(interaction(1000L)) }
            val id = repository.unsynced().single().id

            db.withTransaction { repository.markFailedPermanently(id) }

            assertTrue(repository.unsynced().isEmpty())
            assertEquals(1, repository.failedPermanentlyCount())
        }

    // --- Issue #721: recordIfNew exact-match dedupe --------------------------

    @Test
    fun `recordIfNew stages a brand-new interaction and returns true`() = runRepoTest {
        val inserted = repository.recordIfNew(interaction(1000L))

        assertTrue(inserted)
        assertEquals(1, repository.unsynced().size)
    }

    @Test
    fun `recordIfNew skips an identical already-staged interaction and returns false`() =
        runRepoTest {
            repository.record(interaction(1000L))

            // Same kind / phone / timestamp as the existing row — the signature an
            // overlapping reader run yields for the same underlying message/call.
            val inserted = repository.recordIfNew(interaction(1000L))

            assertEquals(false, inserted)
            assertEquals(1, repository.unsynced().size)
        }

    @Test
    fun `recordIfNew dedupe is exact - a different timestamp stages a new row`() = runRepoTest {
        repository.record(interaction(1000L))

        val inserted = repository.recordIfNew(interaction(2000L))

        assertTrue(inserted)
        assertEquals(listOf(1000L, 2000L), repository.unsynced().map { it.timestampMillis })
    }

    @Test
    fun `recordIfNew dedupe distinguishes by phone number and kind`() = runRepoTest {
        repository.record(interaction(1000L))

        val differentPhone = repository.recordIfNew(
            interaction(1000L).copy(phoneNumber = "+15559999999")
        )
        val differentKind = repository.recordIfNew(
            interaction(1000L).copy(kind = "message")
        )

        assertTrue(differentPhone)
        assertTrue(differentKind)
        assertEquals(3, repository.unsynced().size)
    }

    @Test
    fun `recordIfNew still applies the bounded-queue cap`() = runRepoTest {
        for (i in 0 until OUTBOX_UNSYNCED_CAP) {
            repository.record(interaction(1000L + i))
        }
        // One over the cap through the dedupe path.
        repository.recordIfNew(interaction(1000L + OUTBOX_UNSYNCED_CAP))

        assertEquals(OUTBOX_UNSYNCED_CAP, db.pendingInteractionDao().countUnsynced())
    }

    @Test
    fun `assignOwner hides rows from the sync path and adoptOwner releases only the same owner`() =
        runRepoTest {
            repository.record(interaction(1000L))
            repository.record(interaction(2000L))

            repository.assignOwner("p1:7", SERVER)
            assertEquals(0, repository.unsynced().size)

            repository.adoptOwner("p1:7", SERVER)
            assertEquals(listOf(1000L, 2000L), repository.unsynced().map { it.timestampMillis })
        }

    @Test
    fun `adoptOwner for a different owner deletes the retained rows`() = runRepoTest {
        repository.record(interaction(1000L))
        repository.assignOwner("p1:7", SERVER)

        repository.adoptOwner("p1:8", SERVER)

        assertEquals(0, db.pendingInteractionDao().getAllUnsynced().size)
        assertEquals(0, repository.unsynced().size)
    }

    @Test
    fun `adoptOwner leaves live rows alone`() = runRepoTest {
        repository.record(interaction(1000L))

        repository.adoptOwner("p1:8", SERVER)

        assertEquals(1, repository.unsynced().size)
    }

    @Test
    fun `owner tagging nested in a caller's transaction completes without the DAO suspending`() =
        runRepoTest {
            db.withTransaction { repository.record(interaction(1000L)) }

            db.withTransaction { repository.assignOwner("p1:7", SERVER) }
            assertEquals(0, repository.unsynced().size)

            db.withTransaction { repository.adoptOwner("p1:7", SERVER) }
            assertEquals(1, repository.unsynced().size)
        }

    @Test
    fun `the first send is stored and can be cleared again`() = runRepoTest {
        repository.record(PendingInteraction(timestampMillis = 1, kind = "call", phoneNumber = "1"))
        val id = repository.unsynced().single().id
        assertNull(repository.unsynced().single().firstSentAt)

        repository.markFirstSent(id, 500, 48)
        assertEquals(500L, repository.unsynced().single().firstSentAt)
        assertEquals(48, repository.unsynced().single().keyWindowHours)

        repository.clearFirstSent(id)
        assertNull(repository.unsynced().single().firstSentAt)
        assertNull(repository.unsynced().single().keyWindowHours)
    }

    @Test
    fun `dropping a contact link sets the new key and forgets the first send`() = runRepoTest {
        repository.record(
            PendingInteraction(
                timestampMillis = 1,
                kind = "call",
                matchedContactId = 7,
                idempotencyKey = "old"
            )
        )
        val id = repository.unsynced().single().id
        repository.markFirstSent(id, 500, 48)

        repository.clearMatchedContact(id, "new")

        val row = repository.unsynced().single()
        assertNull(row.matchedContactId)
        assertEquals("new", row.idempotencyKey)
        assertNull(row.firstSentAt)
        assertNull(row.keyWindowHours)
    }

    @Test
    fun `recordFailedAttempt counts each failure and returns the running total`() = runRepoTest {
        repository.record(PendingInteraction(timestampMillis = 1, kind = "call", phoneNumber = "1"))
        val id = repository.unsynced().single().id

        assertEquals(1, repository.recordFailedAttempt(id))
        assertEquals(2, repository.recordFailedAttempt(id))
        assertEquals(2, repository.unsynced().single().attempts)
    }

    @Test
    fun `a row marked failed permanently leaves the unsynced queue and is counted`() = runRepoTest {
        repository.record(PendingInteraction(timestampMillis = 1, kind = "call", phoneNumber = "1"))
        repository.record(PendingInteraction(timestampMillis = 2, kind = "call", phoneNumber = "2"))
        val poison = repository.unsynced().first().id

        repository.markFailedPermanently(poison)

        assertEquals(listOf("2"), repository.unsynced().map { it.phoneNumber })
        assertEquals(1, repository.failedPermanentlyCount())
    }

    @Test
    fun `parked poison rows and retained owner-tagged rows coexist (issue 3454 and 3453)`() =
        runRepoTest {
            repository.record(
                PendingInteraction(timestampMillis = 1, kind = "call", phoneNumber = "1")
            )
            repository.record(
                PendingInteraction(timestampMillis = 2, kind = "call", phoneNumber = "2")
            )
            repository.record(
                PendingInteraction(timestampMillis = 3, kind = "call", phoneNumber = "3")
            )
            val (poison, retained, live) = repository.unsynced().map { it.id }
            repository.markFailedPermanently(poison)

            // A session expiry tags every unsynced row, parked or not, with its owner.
            repository.assignOwner("p1:u1", SERVER)
            assertTrue(repository.unsynced().isEmpty())
            assertEquals(0, repository.failedPermanentlyCount())

            // The same user signs back in: rows go live again, but the parked row stays parked.
            repository.adoptOwner("p1:u1", SERVER)
            assertEquals(listOf(retained, live), repository.unsynced().map { it.id })
            assertEquals(1, repository.failedPermanentlyCount())
        }

    @Test
    fun `a different user's login deletes the retained rows including parked ones`() = runRepoTest {
        repository.record(
            PendingInteraction(timestampMillis = 1, kind = "call", phoneNumber = "1")
        )
        repository.record(
            PendingInteraction(timestampMillis = 2, kind = "call", phoneNumber = "2")
        )
        repository.markFailedPermanently(repository.unsynced().first().id)
        repository.assignOwner("p1:u1", SERVER)

        db.pendingInteractionDao().deleteOwnedByOthers("p1:u2")

        assertTrue(db.pendingInteractionDao().getAllUnsynced().isEmpty())
        assertEquals(0, repository.failedPermanentlyCount())
    }

    // --- Issue #4316: kept rows remember the address they were recorded for ---

    @Test
    fun `rows kept for another address stay hidden until released`() = runRepoTest {
        repository.record(interaction(1000L))
        repository.record(interaction(2000L))
        repository.assignOwner("p1:7", SERVER)

        repository.adoptOwner("p1:7", "https://other.example")

        assertEquals(0, repository.unsynced().size)
        assertEquals(2, repository.retainedCount())
        assertEquals(HeldRows(SERVER, 2), repository.held("p1:7"))
        assertNull("not another owner's to see", repository.held("p1:8"))

        repository.releaseHeld("p1:7", SERVER)
        assertEquals(2, repository.unsynced().size)
        assertEquals(0, repository.retainedCount())
        assertNull(repository.held("p1:7"))
    }

    @Test
    fun `each address is its own group`() = runRepoTest {
        repository.record(interaction(1000L))
        repository.assignOwner("p1:7", SERVER)
        repository.record(interaction(2000L))
        repository.assignOwner("p1:7", "https://other.example")
        assertEquals(2, repository.retainedCount())

        val first = repository.held("p1:7")!!
        assertEquals(1, first.count)
        repository.deleteHeld("p1:7", first.serverUrl)

        val second = repository.held("p1:7")!!
        assertEquals(1, second.count)
        assertTrue(first.serverUrl != second.serverUrl)
        assertEquals(1, repository.retainedCount())
        assertEquals(1, db.pendingInteractionDao().getAllUnsynced().size)
    }

    @Test
    fun `parked rows are part of what a wipe would lose`() = runRepoTest {
        repository.record(interaction(1000L))
        repository.markFailedPermanently(repository.unsynced().single().id)
        repository.assignOwner("p1:7", SERVER)

        assertEquals(1, repository.retainedCount())
    }

    @Test
    fun `held rows can be settled inside an ambient transaction`() = runRepoTest {
        repository.record(interaction(1000L))
        repository.assignOwner("p1:7", SERVER)
        repository.record(interaction(2000L))
        repository.assignOwner("p1:7", "https://other.example")

        db.withTransaction { repository.releaseHeld("p1:7", SERVER) }
        // Not nested: recording the discard moves to the queue database (issue #4329).
        repository.deleteHeld("p1:7", "https://other.example")

        assertEquals(listOf(1000L), repository.unsynced().map { it.timestampMillis })
        assertEquals(0, repository.retainedCount())
    }

    // --- Issue #4329: what leaves the outbox unsynced is recorded ------------

    /** Fills the outbox below the repository: rows 1000.. with keys k0.. */
    private suspend fun fill(count: Int, change: (Int, Row) -> Row = { _, row -> row }) {
        db.withTransaction {
            repeat(count) { i ->
                val row = Row(
                    timestampMillis = 1000L + i,
                    kind = "call",
                    direction = "missed",
                    phoneNumber = "+15551234567",
                    idempotencyKey = "k$i"
                )
                db.pendingInteractionDao().insert(change(i, row))
            }
        }
    }

    private suspend fun losses(ownerKey: String = "p1:7") =
        queueDb.recoveryDao().observeByOwner(ownerKey).first()

    private suspend fun outbox() = db.pendingInteractionDao().getAllUnsynced()

    @Test
    fun `the 501st interaction moves the oldest to possible losses`() = runRepoTest {
        fill(OUTBOX_UNSYNCED_CAP)

        repository.record(interaction(9000L))

        val entry = losses().single()
        assertEquals(RecoverySource.INTERACTION, entry.source)
        assertEquals("k0", entry.sourceId)
        assertEquals(RecoveryReason.EVICTED, entry.reason)
        assertEquals(QueueKind.CALL, entry.kind)
        assertEquals(SERVER, entry.serverUrl)
        assertEquals("[]", entry.contacts)
        assertEquals(
            """{"timestampMillis":1000,"direction":"missed","phoneNumber":"+15551234567"}""",
            entry.content
        )
        assertEquals(NOW, entry.lostAt)
        assertFalse("never attempted", entry.mayHaveBeenSent)
        assertFalse(entry.seen)
        assertEquals(OUTBOX_UNSYNCED_CAP, outbox().size)
        assertEquals(1001L, outbox().first().timestampMillis)
    }

    @Test
    fun `recordIfNew records what it evicts`() = runRepoTest {
        fill(OUTBOX_UNSYNCED_CAP)

        assertTrue(repository.recordIfNew(interaction(9000L)))

        assertEquals("k0", losses().single().sourceId)
        assertEquals(OUTBOX_UNSYNCED_CAP, outbox().size)
    }

    @Test
    fun `an evicted message keeps its contact and the cached name`() = runRepoTest {
        db.cachedContactDao().upsert(CachedContact(id = 7, fn = "Ann Example"))
        fill(OUTBOX_UNSYNCED_CAP + 1) { i, row ->
            when (i) {
                0 -> row.copy(kind = "message", matchedContactId = 7)
                1 -> row.copy(matchedContactId = 8)
                else -> row
            }
        }

        repository.record(interaction(9000L))

        val byKey = losses().associateBy { it.sourceId }
        assertEquals(QueueKind.MESSAGE, byKey.getValue("k0").kind)
        assertEquals("""[{"id":7,"name":"Ann Example"}]""", byKey.getValue("k0").contacts)
        assertEquals("""[{"id":8}]""", byKey.getValue("k1").contacts)
    }

    @Test
    fun `a row without a key is identified by its id and time`() = runRepoTest {
        fill(OUTBOX_UNSYNCED_CAP) { _, row -> row.copy(idempotencyKey = null) }
        val oldest = outbox().first().id

        repository.record(interaction(9000L))

        assertEquals("id:$oldest:1000", losses().single().sourceId)
    }

    @Test
    fun `a row is recorded before it is deleted, and only once`() = runRepoTest {
        fill(OUTBOX_UNSYNCED_CAP)
        val dao = db.pendingInteractionDao()
        val failingDelete = object : PendingInteractionDao by dao {
            override suspend fun deleteByIds(ids: List<Long>): Unit = error("killed here")
        }

        val killed = runCatching { repository(failingDelete).record(interaction(9000L)) }

        assertTrue(killed.isFailure)

        assertEquals("k0", losses().single().sourceId)
        assertEquals(OUTBOX_UNSYNCED_CAP + 1, outbox().size)

        repository.record(interaction(9001L))

        assertEquals(listOf("k0", "k1"), losses().map { it.sourceId }.sorted())
        assertEquals(OUTBOX_UNSYNCED_CAP, outbox().size)
    }

    @Test
    fun `a row whose entry cannot be written is not deleted`() = runRepoTest {
        fill(OUTBOX_UNSYNCED_CAP)
        queueDb.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER no_insert BEFORE INSERT ON recovery_entries " +
                "BEGIN SELECT RAISE(ABORT, 'disk full'); END"
        )

        repository.record(interaction(9000L))

        assertEquals(OUTBOX_UNSYNCED_CAP + 1, outbox().size)
        assertTrue(losses().isEmpty())
    }

    @Test
    fun `an unopenable queue database keeps the rows past the cap`() = runRepoTest {
        queueUnavailable = true
        fill(OUTBOX_UNSYNCED_CAP)

        repository.record(interaction(9000L))

        assertEquals(OUTBOX_UNSYNCED_CAP + 1, outbox().size)
    }

    @Test
    fun `a cancelled capture is not taken for a failed recording`() = runRepoTest {
        coEvery { session.queueOwner() } throws CancellationException("stopped")
        fill(OUTBOX_UNSYNCED_CAP * 2)

        val failure = runCatching { repository.record(interaction(9000L)) }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        assertEquals(OUTBOX_UNSYNCED_CAP * 2 + 1, outbox().size)
    }

    @Test
    fun `storage stays bounded at twice the cap`() = runRepoTest {
        queueUnavailable = true
        fill(OUTBOX_UNSYNCED_CAP * 2)

        repository.record(interaction(9000L))

        assertEquals(OUTBOX_UNSYNCED_CAP * 2, outbox().size)
        assertEquals(1001L, outbox().first().timestampMillis)
    }

    @Test
    fun `without an owner the oldest row is deleted and nothing is recorded`() = runRepoTest {
        owner = null
        fill(OUTBOX_UNSYNCED_CAP)

        repository.record(interaction(9000L))

        assertEquals(OUTBOX_UNSYNCED_CAP, outbox().size)
        assertEquals(1001L, outbox().first().timestampMillis)
        assertTrue(queueDb.recoveryDao().countsByOwner().isEmpty())
    }

    @Test
    fun `a tagged row is recorded for its own owner`() = runRepoTest {
        owner = null
        fill(OUTBOX_UNSYNCED_CAP) { i, row ->
            if (i == 0) row.copy(ownerKey = "p9:3", ownerServerUrl = OTHER) else row
        }

        repository.record(interaction(9000L))

        val entry = losses("p9:3").single()
        assertEquals(OTHER, entry.serverUrl)
        assertEquals(OUTBOX_UNSYNCED_CAP, outbox().size)
    }

    @Test
    fun `a parked row evicted past the cap is recorded too`() = runRepoTest {
        fill(OUTBOX_UNSYNCED_CAP) { i, row -> row.copy(failedPermanently = i == 0) }

        repository.record(interaction(9000L))

        assertEquals("k0", losses().single().sourceId)
    }

    @Test
    fun `discarded held rows are recorded as seen before they are deleted`() = runRepoTest {
        owner = null
        fill(3) { i, row ->
            row.copy(
                ownerKey = "p1:7",
                ownerServerUrl = if (i == 2) OTHER else SERVER,
                failedPermanently = i == 1,
                firstSentAt = if (i == 0) 500 else null
            )
        }

        repository.deleteHeld("p1:7", SERVER)

        val entries = losses()
        assertEquals(listOf("k0", "k1"), entries.map { it.sourceId }.sorted())
        assertTrue(entries.all { it.reason == RecoveryReason.DISCARDED && it.seen })
        assertTrue(entries.all { it.serverUrl == SERVER })
        // Only the row that had been attempted.
        assertEquals(listOf("k0"), entries.filter { it.mayHaveBeenSent }.map { it.sourceId })
        assertEquals(listOf("k2"), outbox().map { it.idempotencyKey })
    }

    @Test
    fun `held rows are kept when a discard cannot be recorded`() = runRepoTest {
        queueUnavailable = true
        fill(2) { _, row -> row.copy(ownerKey = "p1:7", ownerServerUrl = SERVER) }

        val failure = runCatching { repository.deleteHeld("p1:7", SERVER) }.exceptionOrNull()

        assertNotNull(failure)
        assertEquals(2, outbox().size)
    }

    private companion object {
        const val SERVER = "https://crm.example"
        const val OTHER = "https://other.example"
        const val NOW = 5_000_000L
    }
}
