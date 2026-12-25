package com.mycorrhizal.crm.network

import com.mycorrhizal.crm.model.MoshiProvider
import com.mycorrhizal.crm.model.network.ContactSubscription
import com.mycorrhizal.crm.model.network.ContactSubscriptionInput
import com.mycorrhizal.crm.model.network.ContactSyncResult
import com.mycorrhizal.crm.model.network.ErrorReasonCode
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

/**
 * Issue #3901: the wire contract of adding, editing, deleting and syncing a CardDAV address book,
 * against the real Moshi adapters. Bodies are what
 * backend/controllers/contact_subscription_controller.go answers. TC numbers are the ticket's.
 */
class ContactSubscriptionApiClientTest {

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
                // A limit on the whole call would cut a long sync off whatever the read timeout is.
                assertEquals(0, chain.call().timeout().timeoutNanos())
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

    private fun answerSubscription(code: Int = 200) = answer(
        """{"id":7,"name":"Family","url":"$URL","username":"drew","has_password":true,
            "sync_enabled":true,"last_synced_at":"2026-12-22T08:15:30Z",
            "last_sync_status":"success","last_sync_error":"",
            "created_at":"2026-12-01T00:00:00Z","last_attempt_at":null,"last_success_at":null,
            "last_failure_at":null,"consecutive_failures":0,"incident_first_failure_at":null,
            "last_run_duration_ms":null,"last_run_stats":{},"terminal_failure_at":null,
            "terminal_reason":"","pending_conflicts":2}""",
        code
    )

    private val parsed = ContactSubscription(
        id = 7,
        name = "Family",
        url = URL,
        username = "drew",
        hasPassword = true,
        syncEnabled = true,
        lastSyncedAt = "2026-12-22T08:15:30Z",
        lastSyncStatus = "success",
        createdAt = "2026-12-01T00:00:00Z",
        pendingConflicts = 2
    )

    /** Compares the whole body, explicit nulls included: exactly these keys and values. */
    private fun assertRequest(method: String, path: String, body: Map<String, Any?>) {
        val request = server.takeRequest()
        assertEquals(method, request.method)
        assertEquals(path, request.path)
        val sent = MoshiProvider.get().adapter(Any::class.java).fromJson(request.body.readUtf8())
        assertEquals(body, sent)
    }

    // --- Adding and editing ----------------------------------------------------------------------

    /** Creates and updates with [input]: the same body for both, one request each. */
    private fun assertSends(input: ContactSubscriptionInput, body: Map<String, Any?>) =
        runBlocking {
            answerSubscription(code = 201)
            assertEquals(parsed, client.createContactSubscription(input).getOrThrow())
            assertRequest("POST", PATH, body)

            answerSubscription()
            assertEquals(parsed, client.updateContactSubscription(7, input).getOrThrow())
            assertRequest("PUT", "$PATH/7", body)

            assertEquals(2, server.requestCount)
        }

    @Test
    fun `TC1 every field is sent under its documented name`() = assertSends(
        ContactSubscriptionInput(
            name = "Family",
            url = URL,
            username = "drew",
            password = " fake pass ",
            clearPassword = false,
            syncEnabled = false
        ),
        mapOf(
            "name" to "Family",
            "url" to URL,
            "username" to "drew",
            "password" to " fake pass ",
            "clear_password" to false,
            "sync_enabled" to false
        )
    )

    @Test
    fun `TC1 fields that are not set are left out, not sent as null`() = assertSends(
        ContactSubscriptionInput(name = "Family", url = URL),
        mapOf("name" to "Family", "url" to URL)
    )

    @Test
    fun `TC1 clearing the password sends clear_password and no password`() = assertSends(
        ContactSubscriptionInput(
            name = "Family",
            url = URL,
            username = "drew",
            clearPassword = true,
            syncEnabled = true
        ),
        mapOf(
            "name" to "Family",
            "url" to URL,
            "username" to "drew",
            "clear_password" to true,
            "sync_enabled" to true
        )
    )

    // --- Deleting and syncing --------------------------------------------------------------------

    @Test
    fun `TC1 deleting sends a DELETE without a body`() = runBlocking {
        answer("""{"message":"Contact subscription deleted"}""")

        assertTrue(client.deleteContactSubscription(7).isSuccess)

        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("$PATH/7", request.path)
        assertEquals(0, request.bodySize)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `TC1 syncing sends an empty POST and parses the four counts`() = runBlocking {
        answer(
            """{"message":"Contact sync completed","created":3,"updated":2,"archived":1,
                "skipped":4}"""
        )

        val result = client.syncContactSubscription(7).getOrThrow()

        assertEquals(
            ContactSyncResult(
                message = "Contact sync completed",
                created = 3,
                updated = 2,
                archived = 1,
                skipped = 4
            ),
            result
        )
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("$PATH/7/sync", request.path)
        assertEquals(0, request.bodySize)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `TC1 only the sync waits 120 seconds, also for the calls after it`() = runBlocking {
        val input = ContactSubscriptionInput(name = "Family", url = URL)
        answer("""{"message":"","created":0,"updated":0,"archived":0,"skipped":0}""")
        answerSubscription(code = 201)
        answerSubscription()
        answer("""{"message":"Contact subscription deleted"}""")
        answer("""{"contact_subscriptions":[]}""")

        client.syncContactSubscription(7).getOrThrow()
        client.createContactSubscription(input).getOrThrow()
        client.updateContactSubscription(7, input).getOrThrow()
        client.deleteContactSubscription(7).getOrThrow()
        client.listContactSubscriptions().getOrThrow()

        assertEquals(
            listOf(
                "POST $PATH/7/sync" to 120,
                "POST $PATH" to DEFAULT_TIMEOUT,
                "PUT $PATH/7" to DEFAULT_TIMEOUT,
                "DELETE $PATH/7" to DEFAULT_TIMEOUT,
                "GET $PATH" to DEFAULT_TIMEOUT
            ),
            readTimeouts
        )
    }

    // --- Refusals --------------------------------------------------------------------------------

    @Test
    fun `a refusal keeps its status and reason on all four calls`() = runBlocking {
        val input = ContactSubscriptionInput(name = "Family", url = URL)
        val calls = listOf<suspend () -> Result<Any>>(
            { client.createContactSubscription(input) },
            { client.updateContactSubscription(7, input) },
            { client.deleteContactSubscription(7) },
            { client.syncContactSubscription(7) }
        )
        repeat(calls.size) {
            answer(
                """{"error":{"code":"NOT_FOUND","message":"Contact subscription not found",
                    "reason_code":"contact_subscription_not_found"},"request_id":"req-1"}""",
                code = 404
            )
        }

        calls.forEach { call ->
            val error = call().exceptionOrNull() as ApiError.Client
            assertEquals(404, error.code)
            assertEquals(ErrorReasonCode.CONTACT_SUBSCRIPTION_NOT_FOUND, error.reason?.code)
        }
        assertEquals(calls.size, server.requestCount)
    }

    /**
     * OkHttp's own recovery resends a request when a reused connection drops without an answer.
     * Adding is not idempotent and a sync can archive contacts, so neither may go out twice.
     */
    @Test
    fun `a reused connection that drops does not make OkHttp resend a create or a sync`() {
        val writes: List<suspend () -> Result<Any>> = listOf(
            { client.createContactSubscription(ContactSubscriptionInput(name = "A", url = URL)) },
            { client.syncContactSubscription(7) }
        )
        writes.forEach { write ->
            val before = server.requestCount
            answer("""{"contact_subscriptions":[]}""")
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            answerSubscription()
            runBlocking { client.listContactSubscriptions() }.getOrThrow()

            val result = runBlocking { write() }

            assertTrue("was $result", result.exceptionOrNull() is ApiError.Network)
            assertEquals("sent more than once", before + 2, server.requestCount)
            // Drop the unused answer before the next round.
            runBlocking { client.listContactSubscriptions() }
        }
    }

    private companion object {
        const val PATH = "/api/v1/contact-subscriptions"
        const val URL = "https://dav.example.com/addressbooks/family/"

        /** Any value that is not the 120 s of the sync. */
        const val DEFAULT_TIMEOUT = 25
    }
}
