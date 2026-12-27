package com.mycorrhizal.crm.testing

import com.mycorrhizal.crm.model.MoshiProvider
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.BaseUrlInterceptor
import com.mycorrhizal.crm.network.BaseUrlProvider
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MockApiServerTest {

    private val server = MockApiServer()
    private val http = OkHttpClient()
    private val client = ApiClient(
        OkHttpClient.Builder()
            .addInterceptor(BaseUrlInterceptor(BaseUrlProvider { server.url }))
            .build(),
        MoshiProvider.get()
    )

    @After
    fun tearDown() = server.close()

    @Test
    fun `every fixture route parses with the app's Moshi models`() = runBlocking {
        val results: Map<String, Result<Any>> = mapOf(
            "health" to client.getHealth(),
            "dashboard" to client.getDashboard(),
            "contacts" to client.listContacts(),
            "counts" to client.getContactCounts(),
            "contact" to client.getContact(CONTACT_ID),
            "contact notes" to client.listContactNotes(CONTACT_ID),
            "contact reminders" to client.listContactReminders(CONTACT_ID),
            "notes" to client.listNotes(),
            "reminders" to client.listReminders(),
            "activities" to client.listActivities(),
            "circles" to client.listCircles(),
            "tags" to client.listTags(),
            "households" to client.listHouseholds(),
            "entities" to client.listEntities(),
            "graph" to client.getGraphWithEntities("uid"),
            "graph connections" to client.getConnections("uid"),
            "search" to client.search("fixture"),
            "life events" to client.listLifeEvents(),
            "me" to client.currentUser()
        )

        results.forEach { (name, result) ->
            assertTrue("$name: ${result.exceptionOrNull()}", result.isSuccess)
        }
        assertEquals(
            "Fixture",
            client.getContact(CONTACT_ID).getOrThrow().card?.name?.components?.first()?.value
        )
        assertTrue(client.listContacts().getOrThrow().contacts.any { it.id == CONTACT_ID })
    }

    @Test
    fun `the composite contact detail fixture and the api health path are served`() {
        listOf("/api/v1/contacts/$CONTACT_ID/detail", "/api/v1/health").forEach { path ->
            get(path).use {
                assertEquals(path, 200, it.code)
                assertTrue(path, it.body.string().startsWith("{"))
            }
        }
    }

    @Test
    fun `login accepts any credentials and hands out a session cookie`() = runBlocking {
        val login = client.login("anyone", "anything").getOrThrow()

        assertNotNull(login.token)
        post("/api/v1/logout").use { assertEquals(200, it.code) }
    }

    @Test
    fun `a write or unknown path answers 501 with the error envelope and is recorded`() {
        post("/api/v1/contacts", """{"a":1}""").use {
            assertEquals(501, it.code)
            assertTrue(it.body.string().contains("\"code\":\"NOT_IMPLEMENTED\""))
        }
        get("/api/v1/contacts/999999").use { assertEquals(501, it.code) }
        get("/api/v1/nothing?x=1").use { assertEquals(501, it.code) }

        assertEquals(
            listOf("POST /api/v1/contacts", "GET /api/v1/contacts/999999", "GET /api/v1/nothing"),
            server.requests.map { "${it.method} ${it.path}" }
        )
        assertEquals("""{"a":1}""", server.requests.first().body)
    }

    @Test
    fun `an override replaces one answer until it is removed`() = runBlocking {
        server.override("GET", "/api/v1/contacts", MockApiServer.Reply.Status(500))

        val failure = client.listContacts().exceptionOrNull()
        assertTrue("$failure", failure is ApiError.Server)
        assertTrue(client.listTags().isSuccess)

        server.removeOverride("GET", "/api/v1/contacts")
        assertTrue(client.listContacts().isSuccess)
    }

    @Test
    fun `an override can carry its own body`() {
        val reply = MockApiServer.Reply.Status(201, """{"ok":true}""")
        server.override("POST", "/api/v1/contacts", reply)

        post("/api/v1/contacts").use {
            assertEquals(201, it.code)
            assertEquals("""{"ok":true}""", it.body.string())
        }
    }

    @Test
    fun `an override can drop the connection`() {
        server.override("GET", "/api/v1/tags", MockApiServer.Reply.DroppedConnection)

        assertThrows(IOException::class.java) { get("/api/v1/tags").close() }
        assertEquals("/api/v1/tags", server.requests.last().path)
    }

    private fun get(path: String) =
        http.newCall(Request.Builder().url(server.url + path).build()).execute()

    private fun post(path: String, body: String = "{}") = http.newCall(
        Request.Builder().url(server.url + path).post(body.toRequestBody()).build()
    ).execute()

    private companion object {
        /** The contact id of `contact-detail.json`. */
        const val CONTACT_ID = 11
    }
}
