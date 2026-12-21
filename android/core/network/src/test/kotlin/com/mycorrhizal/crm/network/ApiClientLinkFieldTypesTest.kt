package com.mycorrhizal.crm.network

import com.mycorrhizal.crm.model.MoshiProvider
import com.mycorrhizal.crm.model.network.LinkFieldTypeInput
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Issue #3870: the link-field-types API surface and its wire shapes. */
class ApiClientLinkFieldTypesTest {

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

    private fun enqueue(body: String, code: Int = 200) {
        server.enqueue(MockResponse().setResponseCode(code).setBody(body))
    }

    private val whatsAppJson =
        """{"id":"lft-1","name":"WhatsApp","protocol":"https://wa.me/{value}","category":"messaging","icon":"mdiWhatsapp","is_default":true,"position":2,"created_at":"2026-12-01T00:00:00Z","updated_at":"2026-12-01T00:00:00Z"}"""
    private val discordJson =
        """{"id":"lft-2","name":"Discord","protocol":"","category":"messaging","is_default":true,"position":4,"created_at":"2026-12-01T00:00:00Z","updated_at":"2026-12-01T00:00:00Z"}"""

    @Test
    fun `list GETs the registry and parses iconless defaults`() = runBlocking {
        enqueue("""{"link_field_types":[$whatsAppJson,$discordJson]}""")

        val page = client.listLinkFieldTypes().getOrThrow()

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/link-field-types", request.requestUrl?.encodedPath)
        assertEquals(listOf("lft-1", "lft-2"), page.linkFieldTypes.map { it.id })
        val whatsapp = page.linkFieldTypes[0]
        assertEquals("WhatsApp", whatsapp.name)
        assertEquals("https://wa.me/{value}", whatsapp.protocol)
        assertEquals("messaging", whatsapp.category)
        assertEquals("mdiWhatsapp", whatsapp.icon)
        assertTrue(whatsapp.isDefault)
        assertEquals(2, whatsapp.position)
        val discord = page.linkFieldTypes[1]
        assertEquals("", discord.protocol)
        assertNull(discord.icon)
    }

    @Test
    fun `list accepts a successful empty registry`() = runBlocking {
        enqueue("""{"link_field_types":[]}""")

        val page = client.listLinkFieldTypes().getOrThrow()

        assertTrue(page.linkFieldTypes.isEmpty())
        assertEquals("/api/v1/link-field-types", server.takeRequest().requestUrl?.encodedPath)
    }

    @Test
    fun `create POSTs the input and unwraps link_field_type`() = runBlocking {
        enqueue(
            """{"message":"Link field type created","link_field_type":{"id":"lft-9","name":"Custom","protocol":"https://example.com/{value}","category":"other","icon":"mdiChat","is_default":false,"position":5,"created_at":"2026-12-01T00:00:00Z","updated_at":"2026-12-01T00:00:00Z"}}""",
            201
        )
        val input = LinkFieldTypeInput(
            name = "Custom",
            protocol = "https://example.com/{value}",
            category = "other",
            icon = "mdiChat",
            position = 5
        )

        val created = client.createLinkFieldType(input).getOrThrow()

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/link-field-types", request.requestUrl?.encodedPath)
        assertEquals(
            """{"name":"Custom","protocol":"https://example.com/{value}","category":"other","icon":"mdiChat","position":5}""",
            request.body.readUtf8()
        )
        assertEquals("lft-9", created.id)
        assertEquals("Custom", created.name)
        assertEquals("mdiChat", created.icon)
        assertFalse(created.isDefault)
        assertEquals(5, created.position)
    }

    @Test
    fun `create omits absent optional fields and unwraps the response`() = runBlocking {
        enqueue(
            """{"message":"Link field type created","link_field_type":$discordJson}""",
            201
        )

        val created = client.createLinkFieldType(
            LinkFieldTypeInput(
                name = "Discord",
                protocol = "",
                category = "messaging"
            )
        ).getOrThrow()

        val request = server.takeRequest()
        assertEquals(
            """{"name":"Discord","protocol":"","category":"messaging"}""",
            request.body.readUtf8()
        )
        assertEquals("lft-2", created.id)
        assertNull(created.icon)
    }

    @Test
    fun `create without a wrapped link_field_type fails as a parse error`() = runBlocking {
        enqueue("""{"message":"Link field type created"}""", 201)

        val result = client.createLinkFieldType(
            LinkFieldTypeInput(name = "Custom", protocol = "", category = "other")
        )

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is ApiError.Parse)
    }

    @Test
    fun `update PUTs a full replace to the id and parses the raw type`() = runBlocking {
        enqueue(
            """{"id":"lft-1","name":"X/Twitter","protocol":"https://x.com/{value}","category":"social","is_default":true,"position":11,"created_at":"2026-12-01T00:00:00Z","updated_at":"2026-12-01T00:00:00Z"}"""
        )
        val input = LinkFieldTypeInput(
            name = "X/Twitter",
            protocol = "https://x.com/{value}",
            category = "social",
            position = 11
        )

        val updated = client.updateLinkFieldType("lft-1", input).getOrThrow()

        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/v1/link-field-types/lft-1", request.requestUrl?.encodedPath)
        assertEquals(
            """{"name":"X/Twitter","protocol":"https://x.com/{value}","category":"social","position":11}""",
            request.body.readUtf8()
        )
        assertEquals("X/Twitter", updated.name)
        assertTrue(updated.isDefault)
        assertEquals(11, updated.position)
    }

    @Test
    fun `delete DELETEs the id`() = runBlocking {
        enqueue("""{"message":"Link field type deleted"}""")

        val result = client.deleteLinkFieldType("lft-1")

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/link-field-types/lft-1", request.requestUrl?.encodedPath)
    }

    @Test
    fun `reorder PUTs the complete order and parses the reordered list`() = runBlocking {
        enqueue(
            """{"link_field_types":[{"id":"lft-2","name":"Discord","protocol":"","category":"messaging","is_default":true,"position":0},{"id":"lft-1","name":"WhatsApp","protocol":"https://wa.me/{value}","category":"messaging","is_default":true,"position":1}]}"""
        )

        val reordered = client.reorderLinkFieldTypes(listOf("lft-2", "lft-1")).getOrThrow()

        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/v1/link-field-types/reorder", request.requestUrl?.encodedPath)
        assertEquals("""{"order":["lft-2","lft-1"]}""", request.body.readUtf8())
        assertEquals(listOf("lft-2", "lft-1"), reordered.linkFieldTypes.map { it.id })
        assertEquals(listOf(0, 1), reordered.linkFieldTypes.map { it.position })
    }

    @Test
    fun `reorder surfaces the server rejection as an ApiError`() = runBlocking {
        enqueue(
            """{"error":{"code":"INVALID_INPUT","message":"order must include every link field type exactly once"}}""",
            400
        )

        val result = client.reorderLinkFieldTypes(listOf("lft-1"))

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError.Client
        assertEquals(400, error.code)
        assertEquals("order must include every link field type exactly once", error.message)
        assertEquals(
            "/api/v1/link-field-types/reorder",
            server.takeRequest().requestUrl?.encodedPath
        )
    }
}
