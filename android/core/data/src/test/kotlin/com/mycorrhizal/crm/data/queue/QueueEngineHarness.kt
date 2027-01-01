package com.mycorrhizal.crm.data.queue

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.data.local.AppDatabase
import com.mycorrhizal.crm.data.local.CacheSessionGuard
import com.mycorrhizal.crm.data.session.DataAtRiskSource
import com.mycorrhizal.crm.data.session.DatabaseDataAtRiskSource
import com.mycorrhizal.crm.data.session.DefaultSessionManager
import com.mycorrhizal.crm.data.session.FakeSessionPrefsStorage
import com.mycorrhizal.crm.data.session.FakeTokenStorage
import com.mycorrhizal.crm.data.session.NoopQueueOwnerCleanup
import com.mycorrhizal.crm.data.session.QueueDrainer
import com.mycorrhizal.crm.data.session.QueueOwnerCleanup
import com.mycorrhizal.crm.data.session.SessionDataCleaner
import com.mycorrhizal.crm.data.session.SessionTransitionGate
import com.mycorrhizal.crm.domain.repository.ActivityRepository
import com.mycorrhizal.crm.domain.repository.NoteRepository
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.model.network.ServerHealth
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.NetworkFactory
import com.mycorrhizal.crm.network.QueuedCreateOutcome
import io.mockk.coEvery
import io.mockk.mockk
import java.io.File
import java.io.IOException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.robolectric.shadows.ShadowLog

internal class TestClock(var now: Instant) : Clock() {
    var onRead: () -> Unit = {}
    override fun instant(): Instant {
        onRead()
        return now
    }
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId): Clock = this
    fun advance(duration: Duration) {
        now = now.plus(duration)
    }
}

/** One request the fake server received. */
internal data class Sent(val path: String, val body: String, val key: String)

/**
 * The engine with a real session manager, gate and queue database, a fake server and a mutable
 * clock, all on one test scheduler.
 */
internal class QueueEngineHarness {
    val scheduler = TestCoroutineScheduler()
    val dispatcher = StandardTestDispatcher(scheduler)
    val context: Context = ApplicationProvider.getApplicationContext()
    val db: QueueDatabase = Room.inMemoryDatabaseBuilder(context, QueueDatabase::class.java)
        .setQueryCoroutineContext(dispatcher)
        .allowMainThreadQueries()
        .build()
    val dao = db.pendingWriteDao()
    var unavailable = false
    val holder = QueueDatabaseHolder(
        File(context.filesDir, "queue-test.db"),
        { if (unavailable) error("not a database") else db },
        dispatcher
    )
    val clock = TestClock(Instant.parse("2026-03-04T10:00:00Z"))
    val guard = CacheSessionGuard()
    val gate = SessionTransitionGate()
    val holds = QueueHolds()
    val codec = QueueRowCodec(NetworkFactory.moshi())

    val apiClient: ApiClient = mockk()
    val notes: NoteRepository = mockk(relaxUnitFun = true)
    val activities: ActivityRepository = mockk(relaxUnitFun = true)

    val sent = mutableListOf<Sent>()
    var healthCalls = 0
    var retention: Int? = 24
    var healthFails = false

    /** What the server says to the next send; runs on the test scheduler. */
    var answer: suspend (Sent) -> QueuedCreateOutcome = { savedNote() }

    var online = true
    var scheduled = 0
    val appScope = CoroutineScope(SupervisorJob() + dispatcher)

    /** The wipe of a sign-out or profile switch fails, leaving everything in place. */
    var wipeFails = false

    /** Another user's items cannot be removed at a sign-in. Otherwise they are just left there. */
    var cleanupFails = false

    private val interactions = lazy {
        Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .setQueryCoroutineContext(dispatcher)
            .allowMainThreadQueries()
            .build()
    }

    private var drainer: QueueDrainer = QueueDrainer { }
    val tokens = FakeTokenStorage()
    val prefs = FakeSessionPrefsStorage()
    private var nextProfile = 1
    val manager = DefaultSessionManager(
        tokenStorage = tokens,
        prefsStorage = prefs,
        localDataCleaner = object : SessionDataCleaner {
            override suspend fun clear() = guard.wipe {
                if (wipeFails) throw IOException("disk")
                db.clearAllTables()
            }
            override suspend fun clearKeepingOutbox() = guard.wipe { }
            override suspend fun clearKeepingQueue() = guard.wipe { }
        },
        transitionGate = gate,
        queueCleanup = object : QueueOwnerCleanup by NoopQueueOwnerCleanup {
            override suspend fun removeOtherOwners(ownerKey: String) {
                if (cleanupFails) throw IOException("cannot open")
            }
        },
        dataAtRiskSource = DataAtRiskSource { owner ->
            DatabaseDataAtRiskSource(interactions.value, holder, holds, clock).count(owner)
        },
        queueDrainer = QueueDrainer { drainer.drain(it) },
        newProfileId = { "p${nextProfile++}" }
    )

    val sender = PendingWriteSender(
        apiClient, manager, holder, notes, activities, guard, gate, holds, codec, clock
    )

    private val launcher =
        QueueSendLauncher(sender, { online }, { scheduled++ }, appScope)

    val actions = UnsentItemActions(
        manager, holder, gate, holds, launcher, { scheduled++ }, QueueMatchFinder(apiClient),
        codec, clock
    )

    val repository = UnsentRepositoryImpl(
        manager, holder, launcher, actions, notes, activities, { online }, { scheduled++ },
        guard, codec, clock
    )

    init {
        drainer = sender
        coEvery { apiClient.getHealth() } coAnswers {
            healthCalls++
            if (healthFails) {
                Result.failure(IOException("down"))
            } else {
                Result.success(ServerHealth(idempotencyRetentionHours = retention))
            }
        }
        coEvery { apiClient.sendQueuedCreate(any(), any(), any(), any()) } coAnswers {
            val request = Sent(secondArg(), thirdArg(), arg(3))
            sent += request
            answer(request)
        }
    }

    fun savedNote(id: Int = 7) = QueuedCreateOutcome.SavedNote(Note(id = id, content = "hello"))

    fun savedActivity(id: Int = 9) =
        QueuedCreateOutcome.SavedActivity(Activity(id = id, title = "Call"))

    fun answerAfter(millis: Long, outcome: QueuedCreateOutcome) {
        answer = {
            delay(millis)
            outcome
        }
    }

    suspend fun signIn(userId: Int = 1, retentionHours: Int? = 24, url: String = URL) {
        manager.init()
        manager.setSession(url, "jwt-$userId", SessionState(userId = userId))
        manager.recordIdempotencyRetention(manager.activeProfileId()!!, url, retentionHours)
    }

    suspend fun insert(write: PendingWrite) = dao.insert(write)

    suspend fun row(localId: String = "w1") = dao.getById(OWNER, localId)

    /**
     * Makes the open database refuse every [operation] (INSERT, UPDATE or DELETE) on queued items.
     * [SECRET] is in the exception's message, where a real one can carry queued content.
     */
    fun refuse(operation: String, table: String = "pending_writes") =
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER refuse_$operation BEFORE $operation ON $table " +
                "BEGIN SELECT RAISE(ABORT, '$SECRET'); END"
        )

    /** Ends [refuse]. */
    fun allow(operation: String) =
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER refuse_$operation")

    /** Makes every read and write of queued items fail in the open database. */
    fun dropQueue() = drop("pending_writes")

    /** Makes every read and write of [table] fail in the open database. */
    fun drop(table: String) = db.openHelper.writableDatabase.execSQL("DROP TABLE $table")

    /** The failure was logged by its type, without its message. */
    fun assertLoggedTypeOnly() {
        val logs = ShadowLog.getLogs()
        assertTrue("logged", logs.any { "SQLiteConstraintException" in it.msg.orEmpty() })
        val leaks = logs.filter {
            SECRET in it.msg.orEmpty() || SECRET in it.throwable?.stackTraceToString().orEmpty()
        }
        assertEquals(emptyList<ShadowLog.LogItem>(), leaks)
    }

    /** As [assertLoggedTypeOnly], after [drop]: that failure's message holds the statement. */
    fun assertReadFailureLoggedTypeOnly() {
        // Not what Android's SQLite classes log themselves.
        val logs = ShadowLog.getLogs().filterNot { it.tag.startsWith("SQLite") }
        assertTrue("logged", logs.any { "SQLiteException" in it.msg.orEmpty() })
        val leaks = logs.filter {
            "no such table" in it.msg.orEmpty() + it.throwable?.stackTraceToString().orEmpty()
        }
        assertEquals(emptyList<ShadowLog.LogItem>(), leaks)
    }

    fun run(body: suspend TestScope.() -> Unit) = runTest(dispatcher) { body() }

    fun close() {
        appScope.cancel()
        db.close()
        if (interactions.isInitialized()) interactions.value.close()
    }

    companion object {
        const val URL = "https://crm.example.test"
        const val OWNER = "p1:1"
        const val SECRET = "queued-secret"
    }
}
