package com.mycorrhizal.crm.network

import com.mycorrhizal.crm.model.MoshiProvider
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.network.Feed
import com.mycorrhizal.crm.model.network.FeedCreateResponse
import com.mycorrhizal.crm.model.network.FeedInput
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Issue #3902: the wire contract of the five feed calls, against the real Moshi adapters. Bodies
 * and status codes are those of backend/controllers/feed_controller.go. TC numbers are the
 * ticket's. Resolving a relative address and logging are in FeedRepositoryImplTest.
 */
class FeedApiClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: ApiClient

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        val okHttp = OkHttpClient.Builder()
            .addInterceptor(
                BaseUrlInterceptor(BaseUrlProvider { server.url("/").toString().trimEnd('/') })
            )
            .build()
        client = ApiClient(okHttp, MoshiProvider.get())
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    private fun answer(body: String, code: Int = 200) =
        server.enqueue(MockResponse().setResponseCode(code).setBody(body))

    /** The only request so far. */
    private fun assertRequest(method: String, path: String): RecordedRequest {
        assertEquals(1, server.requestCount)
        val request = server.takeRequest()
        assertEquals(method, request.method)
        assertEquals(path, request.path)
        return request
    }

    // --- Listing ---------------------------------------------------------------------------------

    @Test
    fun `TC1 listing parses both kinds, both detail levels and a feed nobody has read`() =
        runBlocking {
            answer("""{"feeds":[$AGGREGATE_JSON,$CONTACT_JSON]}""")

            assertEquals(listOf(aggregate, contact), client.listFeeds().getOrThrow())

            assertRequest("GET", "/api/v1/feeds")
            Unit
        }

    @Test
    fun `an account without feeds is an empty list`() = runBlocking {
        answer("""{"feeds":[]}""")

        assertEquals(emptyList<Feed>(), client.listFeeds().getOrThrow())
    }

    @Test
    fun `a kind and a detail level of a newer server do not break the list`() = runBlocking {
        answer(
            """{"feeds":[{"id":"f9","name":"Later","kind":"circle","entity_id":"c1",
                "detail":"summary","created_at":"$CREATED","last_accessed_at":null,
                "from_the_future":{"a":1}},$AGGREGATE_JSON]}"""
        )

        val feeds = client.listFeeds().getOrThrow()

        assertEquals(listOf("f9", AGGREGATE_ID), feeds.map { it.id })
        assertEquals("circle" to "summary", feeds[0].kind to feeds[0].detail)
    }

    // --- Creating --------------------------------------------------------------------------------

    /** Compares the whole body, explicit nulls included: exactly these keys and values. */
    private fun assertCreateSends(input: FeedInput, body: Map<String, String>) = runBlocking {
        answer("""{"feed":$AGGREGATE_JSON,"url":"$ABSOLUTE"}""", code = 201)

        val created = client.createFeed(input).getOrThrow()

        assertEquals(FeedCreateResponse(aggregate, ABSOLUTE), created)
        val sent = assertRequest("POST", "/api/v1/feeds").body.readUtf8()
        assertEquals(body, MoshiProvider.get().adapter(Any::class.java).fromJson(sent))
    }

    @Test
    fun `TC1 creating a feed of all contacts leaves entity_id out`() = assertCreateSends(
        FeedInput(name = "Weekly", kind = "aggregate", detail = "headlines"),
        mapOf("name" to "Weekly", "kind" to "aggregate", "detail" to "headlines")
    )

    @Test
    fun `TC1 the full detail level is sent as full`() = assertCreateSends(
        FeedInput(name = "Weekly", kind = "aggregate", detail = "full"),
        mapOf("name" to "Weekly", "kind" to "aggregate", "detail" to "full")
    )

    @Test
    fun `TC1 a detail level that is not set is left out, not sent as null`() = assertCreateSends(
        FeedInput(name = "Weekly", kind = "aggregate"),
        mapOf("name" to "Weekly", "kind" to "aggregate")
    )

    // --- Rotating and revoking -------------------------------------------------------------------

    @Test
    fun `TC1 rotating posts nothing to the feed's own path and parses the replacement`() =
        runBlocking {
            // The server revokes the old row and answers with a new one, id included.
            answer("""{"feed":$CONTACT_JSON,"url":"$ABSOLUTE"}""", code = 201)

            val rotated = client.rotateFeed(AGGREGATE_ID).getOrThrow()

            assertEquals(FeedCreateResponse(contact, ABSOLUTE), rotated)
            val request = assertRequest("POST", "/api/v1/feeds/$AGGREGATE_ID/rotate")
            assertEquals(0, request.bodySize)
        }

    @Test
    fun `TC1 revoking deletes the feed and accepts an answer without a body`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))

        assertTrue(client.revokeFeed(AGGREGATE_ID).isSuccess)

        val request = assertRequest("DELETE", "/api/v1/feeds/$AGGREGATE_ID")
        assertEquals(0, request.bodySize)
    }

    @Test
    fun `TC1 revoking all posts nothing and returns the server's count`() = runBlocking {
        answer("""{"revoked":3}""")

        assertEquals(3, client.revokeAllFeeds().getOrThrow())

        val request = assertRequest("POST", "/api/v1/feeds/revoke-all")
        assertEquals(0, request.bodySize)
    }

    // --- Refusals --------------------------------------------------------------------------------

    @Test
    fun `a refusal keeps its status and reason on all five calls`() = runBlocking {
        val calls = listOf<suspend () -> Result<Any>>(
            { client.listFeeds() },
            { client.createFeed(FeedInput(name = "Weekly", kind = "aggregate")) },
            { client.rotateFeed(AGGREGATE_ID) },
            { client.revokeFeed(AGGREGATE_ID) },
            { client.revokeAllFeeds() }
        )
        repeat(calls.size) {
            answer(
                """{"error":{"code":"NOT_FOUND","message":"Feed not found",
                    "reason_code":"feed_not_found"},"request_id":"req-1"}""",
                code = 404
            )
        }

        calls.forEach { call ->
            val error = call().exceptionOrNull() as ApiError.Client
            assertEquals(404, error.code)
            assertEquals(ErrorReasonCode.FEED_NOT_FOUND, error.reason?.code)
        }
        assertEquals(calls.size, server.requestCount)
    }

    @Test
    fun `the limit of 50 feeds is a refusal with its reason and number`() = runBlocking {
        answer(
            """{"error":{"code":"BUSINESS_LOGIC","message":"feed limit reached",
                "reason_code":"feed_limit_reached","reason_params":{"max":50}},
                "request_id":"req-1"}""",
            code = 422
        )

        val error = client.createFeed(FeedInput(name = "Weekly", kind = "aggregate"))
            .exceptionOrNull() as ApiError.Client

        assertEquals(422, error.code)
        assertEquals(ErrorReasonCode.FEED_LIMIT_REACHED, error.reason?.code)
    }

    @Test
    fun `TC10 an answer that cannot be read fails without repeating the address`() = runBlocking {
        listOf(
            """{"feed":"not an object","url":"$ABSOLUTE"}""",
            """{"url":"$ABSOLUTE","feed":""",
            """"$ABSOLUTE""""
        ).forEach { body ->
            answer(body, code = 201)
            answer(body, code = 201)

            listOf(
                client.createFeed(FeedInput(name = "Weekly", kind = "aggregate")),
                client.rotateFeed(AGGREGATE_ID)
            ).forEach { result ->
                val error = result.exceptionOrNull()
                assertTrue("$body was accepted", error != null)
                assertFalse(
                    "the error repeats the address",
                    TOKEN in "$error ${error?.stackTraceToString()}"
                )
            }
        }
    }

    /**
     * OkHttp's own recovery resends a request when a reused connection drops without an answer.
     * A second create leaves an extra live feed, and a second rotation revokes the first one.
     */
    @Test
    fun `a reused connection that drops does not make OkHttp resend a create or a rotation`() {
        val writes: List<suspend () -> Result<Any>> = listOf(
            { client.createFeed(FeedInput(name = "A", kind = "aggregate")) },
            { client.rotateFeed("f1") }
        )
        writes.forEach { write ->
            val before = server.requestCount
            answer("""{"feeds":[]}""")
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            answer("""{"feed":$AGGREGATE_JSON,"url":"/a"}""", 201)
            runBlocking { client.listFeeds() }.getOrThrow()

            val result = runBlocking { write() }

            assertTrue("was $result", result.exceptionOrNull() is ApiError.Network)
            assertEquals("sent more than once", before + 2, server.requestCount)
            // Drop the unused answer before the next round.
            runBlocking { client.listFeeds() }
        }
    }

    @Test
    fun `printing a create answer does not print the address`() {
        assertFalse("sekrit" in FeedCreateResponse(aggregate, "https://x/?token=sekrit").toString())
    }

    private companion object {
        const val TOKEN = "mycorrhizal_feed_fake-token"
        const val ABSOLUTE = "https://crm.example/api/v1/feeds/atom?token=$TOKEN"
        const val CREATED = "2026-12-01T08:15:30.123456789Z"
        const val AGGREGATE_ID = "0b8f2f6e-6a0e-4f0e-9d55-2f1f0a3c7a11"
        const val CONTACT_ID = "5d1c9f0a-98a4-4c1b-8a7e-61f2c0b4de22"
        const val CONTACT_UID = "c3a1f0de-1111-4222-8333-944455556666"

        const val AGGREGATE_JSON = """{"id":"$AGGREGATE_ID","created_at":"$CREATED",
            "name":"Weekly","kind":"aggregate","entity_id":"","detail":"headlines",
            "last_accessed_at":null}"""

        const val CONTACT_JSON = """{"id":"$CONTACT_ID","created_at":"$CREATED",
            "name":"Ada","kind":"contact","entity_id":"$CONTACT_UID","detail":"full",
            "last_accessed_at":"2026-12-22T19:05:42Z"}"""

        val aggregate = Feed(
            id = AGGREGATE_ID,
            name = "Weekly",
            kind = "aggregate",
            entityId = "",
            detail = "headlines",
            createdAt = CREATED,
            lastAccessedAt = null
        )
        val contact = Feed(
            id = CONTACT_ID,
            name = "Ada",
            kind = "contact",
            entityId = CONTACT_UID,
            detail = "full",
            createdAt = CREATED,
            lastAccessedAt = "2026-12-22T19:05:42Z"
        )
    }
}
