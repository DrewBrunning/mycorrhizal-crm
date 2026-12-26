package com.mycorrhizal.crm.network

import com.mycorrhizal.crm.model.MoshiProvider
import com.mycorrhizal.crm.model.network.CalendarSubscriptionInput
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Issue #4036: the calendar POSTs go out once, and the sync waits as long as a contact sync. */
class CalendarSubscriptionApiClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: ApiClient

    /** What each call was started with: "METHOD path" to its read timeout in seconds. */
    private val readTimeouts = mutableListOf<Pair<String, Int>>()

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        val okHttp = OkHttpClient.Builder()
            .readTimeout(DEFAULT_TIMEOUT.toLong(), TimeUnit.SECONDS)
            .addInterceptor(
                BaseUrlInterceptor(BaseUrlProvider { server.url("/").toString().trimEnd('/') })
            )
            .addInterceptor { chain ->
                val request = chain.request()
                readTimeouts += "${request.method} ${request.url.encodedPath}" to
                    chain.readTimeoutMillis() / 1000
                chain.proceed(request)
            }
            .build()
        client = ApiClient(okHttp, MoshiProvider.get())
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    private fun answer(body: String, code: Int = 200) =
        server.enqueue(MockResponse().setResponseCode(code).setBody(body))

    private val input = CalendarSubscriptionInput(name = "Team", url = "https://example.com/a.ics")

    @Test
    fun `only the sync waits 120 seconds`() = runBlocking {
        answer("""{"message":"","created":0,"updated":0,"skipped":0}""")
        answer("""{"id":7,"name":"Team","url":"https://example.com/a.ics"}""", code = 201)
        answer("""{"calendars":[]}""")

        client.syncCalendarSubscription(7).getOrThrow()
        client.createCalendarSubscription(input).getOrThrow()
        client.listCalendarSubscriptions().getOrThrow()

        assertEquals(
            listOf(
                "POST $PATH/7/sync" to 120,
                "POST $PATH" to DEFAULT_TIMEOUT,
                "GET $PATH" to DEFAULT_TIMEOUT
            ),
            readTimeouts
        )
    }

    /**
     * OkHttp's own recovery resends a request when a reused connection drops without an answer.
     * Adding is not idempotent and a sync writes activities, so neither may go out twice.
     */
    @Test
    fun `a reused connection that drops does not make OkHttp resend a create or a sync`() {
        val writes: List<suspend () -> Result<Any>> = listOf(
            { client.createCalendarSubscription(input) },
            { client.syncCalendarSubscription(7) }
        )
        writes.forEach { write ->
            val before = server.requestCount
            answer("""{"calendars":[]}""")
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            answer("""{"id":7,"created":0,"updated":0,"skipped":0}""")
            runBlocking { client.listCalendarSubscriptions() }.getOrThrow()

            val result = runBlocking { write() }

            assertTrue("was $result", result.exceptionOrNull() is ApiError.Network)
            assertEquals("sent more than once", before + 2, server.requestCount)
            // Drop the unused answer before the next round.
            runBlocking { client.listCalendarSubscriptions() }
        }
    }

    private companion object {
        const val PATH = "/api/v1/calendars"

        /** Any value that is not the 120 s of the sync. */
        const val DEFAULT_TIMEOUT = 25
    }
}
