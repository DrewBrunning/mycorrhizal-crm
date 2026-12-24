package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.domain.repository.FeedRepository
import com.mycorrhizal.crm.model.MoshiProvider
import com.mycorrhizal.crm.model.network.Feed
import com.mycorrhizal.crm.model.network.FeedCreateResponse
import com.mycorrhizal.crm.model.network.FeedInput
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.BaseUrlProvider
import com.mycorrhizal.crm.network.NetworkFactory
import com.mycorrhizal.crm.network.TokenProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.confirmVerified
import io.mockk.mockk
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.PrintStream
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * Issue #3902: private feeds. The address in the answer to create and rotate is a credential: it
 * must be usable as it is, and must not be logged. TC numbers are the ticket's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FeedRepositoryImplTest {

    private val apiClient = mockk<ApiClient>()

    /** The active server; the user can switch to another one while the app runs. */
    private var serverUrl = "https://crm.example"
    private val repository: FeedRepository =
        FeedRepositoryImpl(apiClient, BaseUrlProvider { serverUrl })

    private val input = FeedInput(name = "Weekly", kind = "aggregate", detail = "headlines")

    private val feed = Feed(
        id = "f1",
        name = "Weekly",
        kind = "aggregate",
        entityId = "",
        detail = "headlines",
        createdAt = "2026-12-01T08:15:30Z",
        lastAccessedAt = null
    )

    // --- The address -----------------------------------------------------------------------------

    /** The addresses the repository gives for [sent] by the server, on create and on rotate. */
    private suspend fun addressesFor(sent: String): List<String> {
        val answer = Result.success(FeedCreateResponse(feed, sent))
        coEvery { apiClient.createFeed(input) } returns answer
        coEvery { apiClient.rotateFeed("f1") } returns answer
        return listOf(repository.create(input), repository.rotate("f1")).map {
            assertEquals(feed, it.getOrThrow().feed)
            it.getOrThrow().url
        }
    }

    private suspend fun assertAddress(expected: String, sent: String) =
        assertEquals(serverUrl, listOf(expected, expected), addressesFor(sent))

    @Test
    fun `TC2 a relative address is resolved against the active server`() = runTest {
        assertAddress("https://crm.example$PATH", PATH)
    }

    @Test
    fun `TC2 a port is kept and a trailing slash is not doubled`() = runTest {
        serverUrl = "http://192.0.2.7:7300"
        assertAddress("http://192.0.2.7:7300$PATH", PATH)
        serverUrl = "https://crm.example:8443/"
        assertAddress("https://crm.example:8443$PATH", PATH)
        serverUrl = "https://crm.example/"
        assertAddress("https://crm.example$PATH", PATH)
    }

    @Test
    fun `TC2 a server address with a path resolves to where the app itself calls the API`() =
        runTest {
            // BaseUrlInterceptor keeps only scheme, host and port, like web's location.origin.
            serverUrl = "https://home.example/crm/"
            assertAddress("https://home.example$PATH", PATH)
        }

    @Test
    fun `TC2 an absolute address is left as it is`() = runTest {
        listOf(
            "https://other.example:8443/crm$PATH",
            "http://crm.example$PATH"
        ).forEach { assertAddress(it, it) }
    }

    @Test
    fun `TC2 after switching servers the address is the new server's`() = runTest {
        assertAddress("https://crm.example$PATH", PATH)

        serverUrl = "https://second.example"

        assertAddress("https://second.example$PATH", PATH)
    }

    @Test
    fun `TC2 switching servers during the call keeps the address on the server asked`() = runTest {
        val answer: () -> Result<FeedCreateResponse> = {
            serverUrl = "https://second.example"
            Result.success(FeedCreateResponse(feed, PATH))
        }
        coEvery { apiClient.createFeed(input) } answers { answer() }
        coEvery { apiClient.rotateFeed("f1") } answers { answer() }

        val created = repository.create(input).getOrThrow().url
        serverUrl = "https://crm.example"
        val rotated = repository.rotate("f1").getOrThrow().url

        assertEquals("https://crm.example$PATH", created)
        assertEquals("https://crm.example$PATH", rotated)
    }

    // --- The calls -------------------------------------------------------------------------------

    @Test
    fun `list, revoke and revoke all pass the answer on`() = runTest {
        coEvery { apiClient.listFeeds() } returns Result.success(listOf(feed))
        coEvery { apiClient.revokeFeed("f1") } returns Result.success(Unit)
        coEvery { apiClient.revokeAllFeeds() } returns Result.success(3)

        assertEquals(listOf(feed), repository.list().getOrThrow())
        assertTrue(repository.revoke("f1").isSuccess)
        assertEquals(3, repository.revokeAll().getOrThrow())

        coVerify(exactly = 1) { apiClient.listFeeds() }
        coVerify(exactly = 1) { apiClient.revokeFeed("f1") }
        coVerify(exactly = 1) { apiClient.revokeAllFeeds() }
        confirmVerified(apiClient)
    }

    @Test
    fun `create and rotate are sent once, since each one makes a new address`() = runTest {
        addressesFor(PATH)

        coVerify(exactly = 1) { apiClient.createFeed(input) }
        coVerify(exactly = 1) { apiClient.rotateFeed("f1") }
        confirmVerified(apiClient)
    }

    private suspend fun failures(error: Throwable): List<Throwable?> {
        coEvery { apiClient.listFeeds() } returns Result.failure(error)
        coEvery { apiClient.createFeed(any()) } returns Result.failure(error)
        coEvery { apiClient.rotateFeed(any()) } returns Result.failure(error)
        coEvery { apiClient.revokeFeed(any()) } returns Result.failure(error)
        coEvery { apiClient.revokeAllFeeds() } returns Result.failure(error)
        return listOf(
            repository.list(),
            repository.create(input),
            repository.rotate("f1"),
            repository.revoke("f1"),
            repository.revokeAll()
        ).map { it.exceptionOrNull() }
    }

    @Test
    fun `an API error is passed on as it is`() = runTest {
        val error = ApiError.Client(404, "gone")

        failures(error).forEach { assertSame(error, it) }
    }

    @Test
    fun `any other failure becomes an ApiError`() = runTest {
        failures(IOException("offline")).forEach {
            assertTrue("was $it", it is ApiError.Network)
        }
    }

    // --- Logging ---------------------------------------------------------------------------------

    /** Everything written while [block] runs: Logcat, OkHttp's own logger, stdout and stderr. */
    private fun logged(block: () -> Unit): String {
        val output = ByteArrayOutputStream()
        val handler = object : Handler() {
            override fun publish(record: LogRecord) {
                val stack = record.thrown?.stackTraceToString().orEmpty()
                output.write("${record.message} $stack\n".toByteArray())
            }
            override fun flush() = Unit
            override fun close() = Unit
        }
        val okHttpLogger = Logger.getLogger("okhttp3.OkHttpClient")
        val realOut = System.out
        val realErr = System.err
        ShadowLog.clear()
        okHttpLogger.addHandler(handler)
        System.setOut(PrintStream(output, true))
        System.setErr(PrintStream(output, true))
        try {
            block()
        } finally {
            System.setOut(realOut)
            System.setErr(realErr)
            okHttpLogger.removeHandler(handler)
        }
        return output.toString() + ShadowLog.getLogs().joinToString("\n") {
            "${it.tag} ${it.msg} ${it.throwable?.stackTraceToString().orEmpty()}"
        }
    }

    @Test
    fun `TC10 creating, rotating and revoking a feed never logs its address`() {
        val server = MockWebServer()
        server.start()
        try {
            val base = BaseUrlProvider { server.url("/").toString() }
            // The debug build's client, which logs every request.
            val okHttp = NetworkFactory.okHttpClient(TokenProvider { null }, base, debug = true)
            val feeds = FeedRepositoryImpl(ApiClient(okHttp, MoshiProvider.get()), base)
            val row = """{"id":"f1","name":"Weekly","kind":"aggregate","entity_id":"",
                "detail":"headlines","created_at":"2026-12-01T08:15:30Z",
                "last_accessed_at":null}"""
            fun answer(code: Int, body: String) =
                server.enqueue(MockResponse().setResponseCode(code).setBody(body))
            answer(201, """{"feed":$row,"url":"$PATH"}""")
            answer(201, """{"feed":$row,"url":"https://crm.example$PATH"}""")
            answer(201, """{"feed":"unreadable","url":"$PATH"}""")
            server.enqueue(MockResponse().setResponseCode(204))

            val log = logged {
                runBlocking {
                    assertTrue(TOKEN in feeds.create(input).getOrThrow().url)
                    assertTrue(TOKEN in feeds.rotate("f1").getOrThrow().url)
                    assertTrue(feeds.create(input).isFailure)
                    assertTrue(feeds.revoke("f1").isSuccess)
                }
            }

            assertTrue("the requests are not in the log: $log", "/api/v1/feeds/f1/rotate" in log)
            assertEquals(emptyList<String>(), log.lines().filter { TOKEN in it })
        } finally {
            server.shutdown()
        }
    }

    private companion object {
        const val TOKEN = "mycorrhizal_feed_fake-token"
        const val PATH = "/api/v1/feeds/atom?token=$TOKEN"
    }
}
