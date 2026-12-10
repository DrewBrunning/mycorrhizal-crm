package com.mycorrhizal.crm.network

import com.mycorrhizal.crm.model.MoshiProvider
import com.mycorrhizal.crm.model.network.CRMEnvelope
import com.mycorrhizal.crm.model.network.ContactRecordInput
import com.mycorrhizal.crm.model.network.ConversationAgendaInput
import com.mycorrhizal.crm.model.network.GiftInput
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Issue #3469 — clear semantics were only pinned on mocked repositories
 * (`coVerify` asserting a Kotlin `null` was passed), never on the wire. Moshi's
 * default is to DROP nulls, so the request body is the only place the server's
 * "omitted clears" contract is observable. These tests read
 * `server.takeRequest().body` through the production [MoshiProvider] singleton
 * the app actually uses.
 */
class ApiClientWireClearTest {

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

    @Test
    fun `updateGift sends PUT and omits a cleared date`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"g1"}"""))

        val result = client.updateGift("g1", GiftInput(entityId = "e1", date = null))

        assertTrue("expected success, got $result", result.isSuccess)
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        val body = requestBody(request.body.readUtf8())
        assertFalse("a cleared date must not be on the wire", body.containsKey("date"))
        assertEquals("e1", body["entity_id"])
    }

    @Test
    fun `updateContact clearing gender sends no crm gender`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        val input = ContactRecordInput(
            gender = null,
            crm = CRMEnvelope(gender = null, howWeMet = "Met at work")
        )
        val result = client.updateContact(1, input)

        assertTrue("expected success, got $result", result.isSuccess)
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        val body = requestBody(request.body.readUtf8())
        // ContactRecordInput's legacy top-level gender is a non-pointer string
        // server-side, assigned before ApplyRecordToContact (services/
        // contact_record_write.go), so an absent key lands on "clear". An
        // absent crm.gender alone would preserve the top-level value, but both
        // are omitted here — the shape a full-form save sends when the user
        // empties the field. Sending an explicit null would be a no-op in
        // Moshi (nulls are dropped anyway), so pin the absent shape the
        // server actually consumes.
        assertFalse("the legacy top-level gender must be absent", body.containsKey("gender"))
        val crm = body["crm"] as? Map<*, *>
            ?: error("crm must be present so its other fields survive")
        assertFalse(
            "cleared crm.gender must be absent from the wire",
            crm.containsKey("gender")
        )
        assertEquals("Met at work", crm["how_we_met"])
    }

    @Test
    fun `updateConversationAgenda omits a cleared reference_url`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        val input = ConversationAgendaInput(
            entityId = "e1",
            content = "Ask about the new job",
            referenceUrl = null
        )
        val result = client.updateConversationAgenda("a1", input)

        assertTrue("expected success, got $result", result.isSuccess)
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        val body = requestBody(request.body.readUtf8())
        assertFalse(
            "a cleared reference_url must be absent so the backend clears it",
            body.containsKey("reference_url")
        )
        assertEquals("Ask about the new job", body["content"])
    }

    @Suppress("UNCHECKED_CAST")
    private fun requestBody(raw: String): Map<String, Any?> =
        MoshiProvider.get().adapter(Any::class.java).fromJson(raw) as Map<String, Any?>
}
