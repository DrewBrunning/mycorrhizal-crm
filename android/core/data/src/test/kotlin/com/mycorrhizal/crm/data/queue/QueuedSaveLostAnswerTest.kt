package com.mycorrhizal.crm.data.queue

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.data.local.CacheSessionGuard
import com.mycorrhizal.crm.data.session.DefaultSessionManager
import com.mycorrhizal.crm.data.session.FakeSessionPrefsStorage
import com.mycorrhizal.crm.data.session.FakeTokenStorage
import com.mycorrhizal.crm.data.session.QueueDrainer
import com.mycorrhizal.crm.data.session.SessionDataCleaner
import com.mycorrhizal.crm.data.session.SessionTransitionGate
import com.mycorrhizal.crm.domain.repository.ActivityRepository
import com.mycorrhizal.crm.domain.repository.NoteRepository
import com.mycorrhizal.crm.domain.repository.SaveOutcome
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.domain.repository.UnsentContact
import com.mycorrhizal.crm.model.network.NoteInput
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.NetworkFactory
import io.mockk.mockk
import java.io.File
import java.net.InetAddress
import java.time.Clock
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Issue #4328: save, lose the answer, drain. The real engine and ApiClient against a server that
 * honors `Idempotency-Key`: one entry, sent twice with the same key and the same bytes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QueuedSaveLostAnswerTest {

    private data class Post(val path: String, val key: String?, val body: String)

    private val posts = Collections.synchronizedList(mutableListOf<Post>())
    private val entries = Collections.synchronizedMap(mutableMapOf<String, Int>())
    private lateinit var server: MockWebServer
    private lateinit var db: QueueDatabase
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Before
    fun setup() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "GET") {
                    return MockResponse().setBody(
                        """{"status":"ok","idempotency_retention_hours":24}"""
                    )
                }
                val key = request.getHeader("Idempotency-Key")
                posts += Post(request.path.orEmpty(), key, request.body.readUtf8())
                val first = posts.size == 1
                val id = entries.getOrPut(key.orEmpty()) { entries.size + 1 }
                val answer = MockResponse().setResponseCode(201)
                    .setBody("""{"note":{"ID":$id,"content":"hello"}}""")
                // The entry is stored, but the phone never hears of it.
                return if (first) {
                    answer.setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                } else {
                    answer
                }
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            QueueDatabase::class.java
        ).allowMainThreadQueries().build()
    }

    @After
    fun teardown() {
        scope.cancel()
        db.close()
        server.shutdown()
    }

    @Test
    fun `a lost answer is retried with the same key and bytes`() = runBlocking {
        val url = "http://127.0.0.1:${server.port}"
        val manager = DefaultSessionManager(
            tokenStorage = FakeTokenStorage(),
            prefsStorage = FakeSessionPrefsStorage(),
            localDataCleaner = object : SessionDataCleaner {
                override suspend fun clear() = Unit
                override suspend fun clearKeepingOutbox() = Unit
                override suspend fun clearKeepingQueue() = Unit
            },
            transitionGate = SessionTransitionGate(),
            queueDrainer = QueueDrainer { },
            newProfileId = { "p1" }
        )
        manager.init()
        manager.setSession(url, "jwt", SessionState(userId = 1))
        manager.recordIdempotencyRetention(manager.activeProfileId()!!, url, 24)

        val api = ApiClient(
            NetworkFactory.okHttpClient(tokenProvider = { "jwt" }, baseUrlProvider = { url }),
            NetworkFactory.moshi()
        )
        val notes: NoteRepository = mockk(relaxUnitFun = true)
        val activities: ActivityRepository = mockk(relaxUnitFun = true)
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val holder = QueueDatabaseHolder(
            File(context.filesDir, "queue-lost.db"),
            { db },
            Dispatchers.IO
        )
        val clock = Clock.fixed(
            java.time.Instant.parse("2026-12-20T12:00:00Z"),
            java.time.ZoneOffset.UTC
        )
        val guard = CacheSessionGuard()
        val gate = SessionTransitionGate()
        val holds = QueueHolds()
        val codec = QueueRowCodec(NetworkFactory.moshi())
        val sender = PendingWriteSender(
            api, manager, holder, notes, activities, guard, gate, holds, codec, clock
        )
        val launcher = QueueSendLauncher(sender, { true }, { }, scope)
        val actions = UnsentItemActions(
            manager, holder, gate, holds, launcher, { }, QueueMatchFinder(api), codec, clock
        )
        val repository = UnsentRepositoryImpl(
            manager, holder, launcher, actions, notes, activities, { true }, { }, guard,
            codec, clock
        )

        val outcome = repository.createNote(
            UnsentContact(42, "Ann"),
            NoteInput(content = "hello", date = "2026-03-04", contactId = 42),
            "form-1"
        )
        assertTrue(outcome is SaveOutcome.Queued)

        sender.drainQueue()

        assertEquals(2, posts.size)
        assertEquals(posts[0], posts[1])
        assertEquals(1, entries.size)
        assertEquals(emptyList<PendingWrite>(), db.pendingWriteDao().observeByOwner("p1:1").first())
    }
}
