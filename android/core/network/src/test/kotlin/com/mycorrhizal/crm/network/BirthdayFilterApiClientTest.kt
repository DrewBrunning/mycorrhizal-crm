package com.mycorrhizal.crm.network

import com.mycorrhizal.crm.model.MoshiProvider
import com.mycorrhizal.crm.model.network.BirthdayFilter
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * Issue #3899: the wire contract of the birthday filter (#3441) against the real Moshi adapters.
 * Bodies are what backend/controllers/birthday_filter_controller.go answers. TC numbers are the
 * ticket's.
 */
class BirthdayFilterApiClientTest {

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

    @Test
    fun `TC1 reading the filter GETs it and parses the mode and circles`() = runBlocking {
        answer("""{"mode":"include","circle_ids":["$FAMILY","$FRIENDS"]}""")

        val filter = client.getBirthdayFilter().getOrThrow()

        assertEquals(BirthdayFilter("include", listOf(FAMILY, FRIENDS)), filter)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals(PATH, request.path)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `the filter of an account that never set one is all without circles`() = runBlocking {
        answer("""{"mode":"all","circle_ids":[]}""")

        assertEquals(
            BirthdayFilter("all", emptyList()),
            client.getBirthdayFilter().getOrThrow()
        )
    }

    @Test
    fun `a mode this app does not know is passed on, not refused`() = runBlocking {
        answer("""{"mode":"favorites","circle_ids":[]}""")

        assertEquals("favorites", client.getBirthdayFilter().getOrThrow().mode)
    }

    /** Saves [filter] and compares the whole body: exactly these keys and values. */
    private fun assertPuts(filter: BirthdayFilter, body: Map<String, Any>) = runBlocking {
        answer("""{"mode":"all","circle_ids":[]}""")

        client.saveBirthdayFilter(filter).getOrThrow()

        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals(PATH, request.path)
        val sent = MoshiProvider.get().adapter(Any::class.java).fromJson(request.body.readUtf8())
        assertEquals(body, sent)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `TC1 TC2 an include filter PUTs its mode and circles`() = assertPuts(
        BirthdayFilter("include", listOf(FAMILY, FRIENDS)),
        mapOf("mode" to "include", "circle_ids" to listOf(FAMILY, FRIENDS))
    )

    @Test
    fun `TC1 an exclude filter PUTs its mode and circles`() = assertPuts(
        BirthdayFilter("exclude", listOf(FRIENDS)),
        mapOf("mode" to "exclude", "circle_ids" to listOf(FRIENDS))
    )

    @Test
    fun `TC4 all contacts PUTs an explicit empty circle list`() = assertPuts(
        BirthdayFilter("all", emptyList()),
        mapOf("mode" to "all", "circle_ids" to emptyList<String>())
    )

    @Test
    fun `saving returns what the server stored, not what was sent`() = runBlocking {
        answer("""{"mode":"exclude","circle_ids":["$FAMILY"]}""")

        val stored = client.saveBirthdayFilter(BirthdayFilter("include", listOf(FRIENDS)))

        assertEquals(BirthdayFilter("exclude", listOf(FAMILY)), stored.getOrThrow())
    }

    @Test
    fun `the refusal of a circle that no longer exists keeps its status and reason`() =
        runBlocking {
            answer(
                """
                {"error":{"code":"INVALID_INPUT",
                  "message":"one or more circles were not found",
                  "reason_code":"integration_request_invalid"},
                 "request_id":"req-1","timestamp":"2026-12-22T00:00:00Z"}
                """.trimIndent(),
                code = 400
            )

            val error = client.saveBirthdayFilter(BirthdayFilter("include", listOf(FAMILY)))
                .exceptionOrNull() as ApiError.Client

            assertEquals(400, error.code)
            assertEquals(ErrorReasonCode.INTEGRATION_REQUEST_INVALID, error.reason?.code)
        }

    private companion object {
        const val PATH = "/api/v1/users/me/birthday-filter"
        const val FAMILY = "3f2c1f9e-3b0c-4a41-8a43-0c2a3c9d9a11"
        const val FRIENDS = "8d0f7a52-6a1e-4c39-9f0b-5b7f0f2f4c22"
    }
}
