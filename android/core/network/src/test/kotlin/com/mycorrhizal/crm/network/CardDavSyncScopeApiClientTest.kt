package com.mycorrhizal.crm.network

import com.mycorrhizal.crm.model.MoshiProvider
import com.mycorrhizal.crm.model.network.CardDavSyncScope
import com.mycorrhizal.crm.model.network.CardDavSyncScopeInput
import com.mycorrhizal.crm.model.network.CardDavSyncScopePreview
import com.mycorrhizal.crm.model.network.CardDavSyncScopeWarning
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * Issue #3900: the wire contract of the CardDAV sync scope (#1993, ADR 0041) against the real Moshi
 * adapters. Bodies are what backend/controllers/carddav_sync_scope_controller.go answers. TC
 * numbers are the ticket's.
 */
class CardDavSyncScopeApiClientTest {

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

    private fun answerScope() = answer(
        """{"mode":"all","circle_ids":[],"default_circle_id":null,"updated_at":null,
            "in_scope_count":80,"total_count":80,"warnings":[]}"""
    )

    // --- Reading ---------------------------------------------------------------------------------

    @Test
    fun `TC1 reading the scope GETs it and parses every field`() = runBlocking {
        answer(
            """{"mode":"include","circle_ids":["$FAMILY","$WORK"],"default_circle_id":"$FAMILY",
                "updated_at":"2026-12-22T08:15:30.123456789Z","in_scope_count":12,
                "total_count":80,"warnings":[]}"""
        )

        val scope = client.getCardDavSyncScope().getOrThrow()

        assertEquals(
            CardDavSyncScope(
                mode = "include",
                circleIds = listOf(FAMILY, WORK),
                defaultCircleId = FAMILY,
                updatedAt = "2026-12-22T08:15:30.123456789Z",
                inScopeCount = 12,
                totalCount = 80,
                warnings = emptyList()
            ),
            scope
        )
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals(PATH, request.path)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `TC1 an account that never set a scope has no default circle and no date`() = runBlocking {
        answerScope()

        assertEquals(
            CardDavSyncScope("all", emptyList(), null, null, 80, 80, emptyList()),
            client.getCardDavSyncScope().getOrThrow()
        )
    }

    @Test
    fun `TC1 all three warning codes are parsed, and one this app does not know`() = runBlocking {
        val codes =
            listOf("scope_empty", "default_circle_missing", "exclusion_empty", "from_the_future")
        val warnings = codes.joinToString { """{"code":"$it","message":"Text of $it."}""" }
        answer(
            """{"mode":"include","circle_ids":[],"default_circle_id":null,
                "updated_at":"2026-12-22T08:15:30Z","in_scope_count":0,"total_count":80,
                "warnings":[$warnings]}"""
        )

        assertEquals(
            codes.map { CardDavSyncScopeWarning(it, "Text of $it.") },
            client.getCardDavSyncScope().getOrThrow().warnings
        )
    }

    @Test
    fun `a mode this app does not know is passed on, not refused`() = runBlocking {
        answer(
            """{"mode":"favorites","circle_ids":[],"default_circle_id":null,"updated_at":null,
                "in_scope_count":3,"total_count":80,"warnings":[]}"""
        )

        assertEquals("favorites", client.getCardDavSyncScope().getOrThrow().mode)
    }

    // --- The bodies of the preview and the save --------------------------------------------------

    /** Compares the whole body, explicit nulls included: exactly these keys and values. */
    private fun assertRequest(method: String, path: String, body: Map<String, Any?>) {
        val request = server.takeRequest()
        assertEquals(method, request.method)
        assertEquals(path, request.path)
        val sent = MoshiProvider.get().adapter(Any::class.java).fromJson(request.body.readUtf8())
        assertEquals(body, sent)
    }

    /** Previews and saves [input]: the same body for both, one request each. */
    private fun assertSends(input: CardDavSyncScopeInput, body: Map<String, Any?>) = runBlocking {
        answerPreview()
        client.previewCardDavSyncScope(input).getOrThrow()
        assertRequest("POST", "$PATH/preview", body)

        answerScope()
        client.saveCardDavSyncScope(input).getOrThrow()
        assertRequest("PUT", PATH, body)

        assertEquals(2, server.requestCount)
    }

    private fun answerPreview() = answer(
        """{"mode":"all","circle_ids":[],"in_scope_count":80,"total_count":80,"warnings":[]}"""
    )

    @Test
    fun `TC1 an include scope is sent with its circles and default circle`() = assertSends(
        CardDavSyncScopeInput("include", listOf(FAMILY, WORK), FAMILY),
        mapOf(
            "mode" to "include",
            "circle_ids" to listOf(FAMILY, WORK),
            "default_circle_id" to FAMILY
        )
    )

    @Test
    fun `TC1 an exclude scope without a default circle is sent with an explicit null`() =
        assertSends(
            CardDavSyncScopeInput("exclude", listOf(WORK), null),
            mapOf(
                "mode" to "exclude",
                "circle_ids" to listOf(WORK),
                "default_circle_id" to null
            )
        )

    @Test
    fun `TC1 an exclude scope with a default circle is sent with it`() = assertSends(
        CardDavSyncScopeInput("exclude", listOf(WORK), FAMILY),
        mapOf(
            "mode" to "exclude",
            "circle_ids" to listOf(WORK),
            "default_circle_id" to FAMILY
        )
    )

    @Test
    fun `TC1 all contacts is sent with an empty circle list and an explicit null`() = assertSends(
        CardDavSyncScopeInput("all", emptyList(), null),
        mapOf(
            "mode" to "all",
            "circle_ids" to emptyList<String>(),
            "default_circle_id" to null
        )
    )

    // --- The answers of the preview and the save -------------------------------------------------

    @Test
    fun `TC1 the preview's answer has counts and warnings, without a default or a date`() =
        runBlocking {
            answer(
                """{"mode":"include","circle_ids":["$FAMILY"],"in_scope_count":12,
                    "total_count":80,"removed_count":5,
                    "warnings":[{"code":"default_circle_missing","message":"No default."}]}"""
            )

            val preview =
                client.previewCardDavSyncScope(CardDavSyncScopeInput("exclude", listOf(WORK), null))

            assertEquals(
                CardDavSyncScopePreview(
                    mode = "include",
                    circleIds = listOf(FAMILY),
                    inScopeCount = 12,
                    totalCount = 80,
                    warnings = listOf(
                        CardDavSyncScopeWarning("default_circle_missing", "No default.")
                    ),
                    removedCount = 5
                ),
                preview.getOrThrow()
            )
        }

    @Test
    fun `a removed count of zero is kept, and one from an older server is unknown`() = runBlocking {
        val input = CardDavSyncScopeInput("exclude", listOf(WORK), null)
        val counts = """"mode":"exclude","circle_ids":["$WORK"],"in_scope_count":75,
            "total_count":80,"warnings":[]"""
        answer("""{$counts,"removed_count":0}""")
        answer("{$counts}")

        assertEquals(0, client.previewCardDavSyncScope(input).getOrThrow().removedCount)
        assertNull(client.previewCardDavSyncScope(input).getOrThrow().removedCount)
    }

    @Test
    fun `saving returns what the server stored, not what was sent`() = runBlocking {
        answer(
            """{"mode":"exclude","circle_ids":["$FAMILY"],"default_circle_id":"$WORK",
                "updated_at":"2026-12-22T08:15:30Z","in_scope_count":68,"total_count":80,
                "warnings":[]}"""
        )

        val stored = client.saveCardDavSyncScope(CardDavSyncScopeInput("all", emptyList(), null))

        assertEquals(
            CardDavSyncScope(
                mode = "exclude",
                circleIds = listOf(FAMILY),
                defaultCircleId = WORK,
                updatedAt = "2026-12-22T08:15:30Z",
                inScopeCount = 68,
                totalCount = 80,
                warnings = emptyList()
            ),
            stored.getOrThrow()
        )
    }

    @Test
    fun `a refused scope keeps its status and reason`() = runBlocking {
        val refusal =
            """
            {"error":{"code":"INVALID_INPUT",
              "message":"default_circle_id is required in include mode",
              "reason_code":"integration_request_invalid"},
             "request_id":"req-1","timestamp":"2026-12-22T00:00:00Z"}
            """.trimIndent()
        val input = CardDavSyncScopeInput("include", listOf(FAMILY), null)
        answer(refusal, code = 400)
        answer(refusal, code = 400)

        listOf(client.previewCardDavSyncScope(input), client.saveCardDavSyncScope(input)).forEach {
            val error = it.exceptionOrNull() as ApiError.Client
            assertEquals(400, error.code)
            assertEquals(ErrorReasonCode.INTEGRATION_REQUEST_INVALID, error.reason?.code)
        }
    }

    private companion object {
        const val PATH = "/api/v1/users/me/carddav-sync-scope"
        const val FAMILY = "3f2c1f9e-3b0c-4a41-8a43-0c2a3c9d9a11"
        const val WORK = "8d0f7a52-6a1e-4c39-9f0b-5b7f0f2f4c22"
    }
}
