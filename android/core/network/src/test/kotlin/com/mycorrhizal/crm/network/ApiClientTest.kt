package com.mycorrhizal.crm.network

import com.mycorrhizal.crm.model.LeftBehind
import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.model.network.AddToActivityStatus
import com.mycorrhizal.crm.model.network.CRMEnvelope
import com.mycorrhizal.crm.model.network.Card
import com.mycorrhizal.crm.model.network.ContactFieldVisibilityInput
import com.mycorrhizal.crm.model.network.ContactRecordInput
import com.mycorrhizal.crm.model.network.DeviceRegistrationInput
import com.mycorrhizal.crm.model.network.ImageCrop
import com.mycorrhizal.crm.model.network.ImportConfirmRequest
import com.mycorrhizal.crm.model.network.MeerkatConnectRequest
import com.mycorrhizal.crm.model.network.MonicaConnectRequest
import com.mycorrhizal.crm.model.network.Name
import com.mycorrhizal.crm.model.network.NoteInput
import com.mycorrhizal.crm.model.network.PreferenceInput
import com.mycorrhizal.crm.model.network.PreferenceLevels
import com.mycorrhizal.crm.model.network.RawJsonAdapter
import com.mycorrhizal.crm.model.network.Reminder
import com.mycorrhizal.crm.model.network.ReminderRecurrence
import com.mycorrhizal.crm.model.network.RowImportAction
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ApiClientTest {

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
        val moshi = Moshi.Builder()
            .add(RawJsonAdapter)
            .add(KotlinJsonAdapterFactory())
            .build()
        client = ApiClient(okHttp, moshi)
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    @Test
    fun `login captures the auth_token cookie and parses preferences`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Set-Cookie", "auth_token=eyJhbGciOiJIUzI1NiJ9.abc; Path=/; HttpOnly")
                .setBody("""{"language":"en","date_format":"eu"}""")
        )

        val result = client.login("alice", "secret")

        assertTrue(result.isSuccess)
        val login = result.getOrThrow()
        assertEquals("eyJhbGciOiJIUzI1NiJ9.abc", login.token)
        assertEquals("en", login.language)
        assertEquals("eu", login.dateFormat)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/login", request.path)
    }

    @Test
    fun `login returns null token when no auth cookie is set`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"language":"en","date_format":"eu"}""")
        )

        val result = client.login("alice", "secret")

        assertTrue(result.isSuccess)
        assertEquals(null, result.getOrThrow().token)
    }

    @Test
    fun `login with bad credentials maps to Client 401`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody(
                    """{"error":{"code":"invalid_credentials","message":"Invalid credentials"}}"""
                )
        )

        val result = client.login("alice", "wrong")

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertTrue(error is ApiError.Client)
        assertEquals(401, (error as ApiError.Client).code)
    }

    // --- N8 two-factor login (issue #814) ---

    @Test
    fun `login on a 2fa account reports the challenge and captures the pending cookie`() =
        runBlocking {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader(
                        "Set-Cookie",
                        "2fa_pending=challenge-jwt.abc; Path=/; Max-Age=600; HttpOnly; SameSite=Strict"
                    )
                    .setBody("""{"two_factor_required":true}""")
            )

            val result = client.login("alice", "secret")

            assertTrue(result.isSuccess)
            val login = result.getOrThrow()
            assertTrue(login.twoFactorRequired)
            assertEquals("challenge-jwt.abc", login.pending2faCookie)
            assertEquals(null, login.token)
        }

    @Test
    fun `login on a 2fa account without a pending cookie reports it as null`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"two_factor_required":true}""")
        )

        val result = client.login("alice", "secret")

        assertTrue(result.isSuccess)
        val login = result.getOrThrow()
        assertTrue(login.twoFactorRequired)
        assertEquals(null, login.pending2faCookie)
    }

    @Test
    fun `complete2faLogin forwards the pending cookie and captures the auth token`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Set-Cookie", "auth_token=twofa-session-jwt; Path=/; HttpOnly")
                .setBody("""{"language":"de","date_format":"eu"}""")
        )

        val result = client.complete2faLogin("123456", "challenge-jwt.abc")

        assertTrue(result.isSuccess)
        val login = result.getOrThrow()
        assertEquals("twofa-session-jwt", login.token)
        assertEquals("de", login.language)
        assertEquals("eu", login.dateFormat)

        val request = server.takeRequest()
        assertEquals("/api/v1/login/2fa", request.path)
        assertEquals("2fa_pending=challenge-jwt.abc", request.getHeader("Cookie"))
    }

    @Test
    fun `complete2faLogin maps a wrong code to Client 400`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setBody(
                    """{"error":{"code":"invalid_code","message":"Invalid value for field 'code'"}}"""
                )
        )

        val result = client.complete2faLogin("000000", "challenge-jwt.abc")

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertTrue(error is ApiError.Client)
        assertEquals(400, (error as ApiError.Client).code)
    }

    @Test
    fun `complete2faLogin maps an expired challenge to Client 401`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody(
                    """{"error":{"code":"unauthorized","message":"Invalid or expired two-factor session. Please sign in again."}}"""
                )
        )

        val result = client.complete2faLogin("123456", "stale-challenge")

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertTrue(error is ApiError.Client)
        assertEquals(401, (error as ApiError.Client).code)
    }

    // The lockout body is FLAT (`{error, message, retry_after, ...}`) with no
    // apperrors envelope — the message must be parsed and surfaced verbatim
    // (mirror the web's auth.ts 429 branch), not dumped as raw JSON.
    @Test
    fun `complete2faLogin surfaces the lockout message from a flat 429 body`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .setBody(
                    """{"error":"Account temporarily locked","message":"Too many failed login attempts. Please try again later.","retry_after":300,"retry_after_at":"2026-09-05T12:00:00Z"}"""
                )
        )

        val result = client.complete2faLogin("000000", "challenge-jwt.abc")

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertTrue(error is ApiError.Client)
        assertEquals(429, (error as ApiError.Client).code)
        assertEquals("Too many failed login attempts. Please try again later.", error.message)
    }

    // --- N8 two-factor management (issue #814) ---

    @Test
    fun `two factor status parses enabled`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"enabled":true}"""))

        val result = client.getTwoFactorStatus()

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().enabled)
    }

    @Test
    fun `two factor setup returns the pending secret and otpauth url`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"secret":"JBSWY3DPEHPK3PXP","otpauth_url":"otpauth://totp/Example:alice?secret=JBSWY3DPEHPK3PXP&issuer=Example"}"""
                )
        )

        val result = client.setupTwoFactor()

        assertTrue(result.isSuccess)
        val setup = result.getOrThrow()
        assertEquals("JBSWY3DPEHPK3PXP", setup.secret)
        assertEquals(
            "otpauth://totp/Example:alice?secret=JBSWY3DPEHPK3PXP&issuer=Example",
            setup.otpauthUrl
        )

        val request = server.takeRequest()
        assertEquals("/api/v1/users/2fa/setup", request.path)
    }

    @Test
    fun `two factor confirm returns recovery codes and captures the reissued session token`() =
        runBlocking {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Set-Cookie", "auth_token=reissued-jwt; Path=/; HttpOnly")
                    .setBody(
                        """{"message":"Two-factor authentication enabled","recovery_codes":["ABCDE-FGHIJ-KLMNO","PQRST-UVWXY-ZABCD"]}"""
                    )
            )

            val result = client.confirmTwoFactor("123456")

            assertTrue(result.isSuccess)
            val body = result.getOrThrow()
            assertEquals(2, body.value.recoveryCodes.size)
            assertEquals("ABCDE-FGHIJ-KLMNO", body.value.recoveryCodes[0])
            assertEquals("reissued-jwt", body.reissuedToken)

            val request = server.takeRequest()
            assertEquals("/api/v1/users/2fa/confirm", request.path)
        }

    @Test
    fun `two factor disable returns the message and the reissued session token`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Set-Cookie", "auth_token=reissued-jwt-2; Path=/; HttpOnly")
                .setBody("""{"message":"Two-factor authentication disabled"}""")
        )

        val result = client.disableTwoFactor("654321")

        assertTrue(result.isSuccess)
        val body = result.getOrThrow()
        assertEquals("Two-factor authentication disabled", body.value.message)
        assertEquals("reissued-jwt-2", body.reissuedToken)
    }

    @Test
    fun `list contacts parses the cursor page`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "contacts": [
                        {"id": 1, "uid": "u1", "fn": "Alice Smith", "firstname": "Alice", "lastname": "Smith", "primary_email": "a@x.com"},
                        {"id": 2, "uid": "u2", "fn": "Bob Jones"}
                      ],
                      "next_cursor": "cursor-2",
                      "limit": 50,
                      "sync": {"mode": "incremental", "incremental": ["contacts"]}
                    }
                    """.trimIndent()
                )
        )

        val result = client.listContacts()

        assertTrue(result.isSuccess)
        val page = result.getOrThrow()
        assertEquals(2, page.contacts.size)
        assertEquals("Alice Smith", page.contacts[0].fn)
        assertEquals("cursor-2", page.nextCursor)
        assertEquals("incremental", page.sync?.mode)
    }

    @Test
    fun `list contacts sends query parameters`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"contacts":[],"next_cursor":""}""")
        )

        client.listContacts(cursor = "c1", limit = 25, search = "ali")

        val request = server.takeRequest()
        assertEquals("/api/v1/contacts?cursor=c1&limit=25&search=ali", request.path)
    }

    @Test
    fun `list contacts sends the circle filter and archived toggle on the query string`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody("""{"contacts":[],"next_cursor":""}""")
            )

            client.listContacts(includeArchived = true, circle = "Book club")

            val request = server.takeRequest()
            assertEquals("/api/v1/contacts?include_archived=true&circle=Book%20club", request.path)
        }

    @Test
    fun `list contacts sends the favorites filter on the query string`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"contacts":[],"next_cursor":""}""")
        )

        client.listContacts(favorites = true)

        val request = server.takeRequest()
        assertEquals("/api/v1/contacts?favorites=true", request.path)
    }

    @Test
    fun `list contacts sends only since and limit on the change feed`() = runBlocking {
        // Issue #959: ?since= is sync state, not browsing — the backend ignores
        // the other filters, so the client must not attach them (a silently
        // dropped parameter is worse than an absent one).
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"contacts":[],"next_cursor":""}""")
        )

        client.listContacts(
            since = "CURSOR-1",
            limit = 100,
            cursor = "c1",
            search = "ali",
            includeArchived = true,
            favorites = true
        )

        val request = server.takeRequest()
        assertEquals("/api/v1/contacts?since=CURSOR-1&limit=100", request.path)
    }

    @Test
    fun `list contacts parses a change-feed tombstone row`() = runBlocking {
        // Issue #959: the ONLY tombstone shape the server sends is `deleted:true`
        // via ?since=. A soft-deleted row comes back as a normal summary with the
        // flag set (not an id list), which is what the mirror's delete path reads.
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "contacts": [
                    {"id": 1, "uid": "u1", "fn": "Alice"},
                    {"id": 2, "uid": "u2", "fn": "Gone", "deleted": true}
                  ],
                  "next_cursor": "CURSOR-2",
                  "sync": {"mode": "incremental", "incremental": ["contacts", "notes"]}
                }
                """.trimIndent()
            )
        )

        val result = client.listContacts(since = "CURSOR-1", limit = 100)

        assertTrue(result.isSuccess)
        val page = result.getOrThrow()
        assertFalse(page.contacts[0].deleted)
        assertTrue(page.contacts[1].deleted)
        assertEquals("CURSOR-2", page.nextCursor)
        assertEquals("incremental", page.sync?.mode)
        assertEquals(listOf("contacts", "notes"), page.sync?.incremental)
    }

    @Test
    fun `list contacts omits the favorites filter by default`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"contacts":[],"next_cursor":""}""")
        )

        client.listContacts()

        val request = server.takeRequest()
        assertEquals("/api/v1/contacts", request.path)
    }

    @Test
    fun `list contacts parses is_favorite on summary rows`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "contacts": [
                    {"id": 1, "uid": "u1", "fn": "Alice Smith", "firstname": "Alice", "is_favorite": true},
                    {"id": 2, "uid": "u2", "fn": "Bob Jones", "is_favorite": false},
                    {"id": 3, "uid": "u3", "fn": "Carol"}
                  ],
                  "next_cursor": ""
                }
                """.trimIndent()
            )
        )

        val result = client.listContacts()

        assertTrue(result.isSuccess)
        val page = result.getOrThrow()
        assertTrue(page.contacts[0].isFavorite)
        assertFalse(page.contacts[1].isFavorite)
        // Issue #212: is_favorite is always on the wire server-side, but an
        // absent key must still decode to the default false (never crash).
        assertFalse(page.contacts[2].isFavorite)
    }

    @Test
    fun `list contacts omits a blank circle filter`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"contacts":[],"next_cursor":""}""")
        )

        client.listContacts(circle = "   ")

        val request = server.takeRequest()
        assertEquals("/api/v1/contacts", request.path)
    }

    @Test
    fun `list contacts with vcardUids sends repeatable vcard_uid params and skips pagination params`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody("""{"contacts":[],"next_cursor":""}""")
            )

            client.listContacts(
                cursor = "c1",
                limit = 25,
                search = "ali",
                vcardUids = listOf("uid-1", "uid-2")
            )

            val request = server.takeRequest()
            assertEquals("/api/v1/contacts?vcard_uid=uid-1&vcard_uid=uid-2", request.path)
        }

    @Test
    fun `upload contact photo posts a multipart body with the photo field`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"ID": 9, "firstname": "Carol", "photo": "x_photo.jpg", "photo_thumbnail": "data:image/jpeg;base64,abc"}"""
                )
        )

        val result = client.uploadContactPhoto(9, "fake-jpeg-bytes".toByteArray(), "image/jpeg")

        assertTrue(result.isSuccess)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/contacts/9/profile_picture", request.path)
        assertTrue(
            "Expected multipart/form-data, got ${request.getHeader("Content-Type")}",
            request.getHeader("Content-Type").orEmpty().startsWith("multipart/form-data")
        )
        val body = request.body.readUtf8()
        assertTrue("multipart must use the `photo` form field", body.contains("""name="photo""""))
        assertTrue("the image MIME type must ride along in the part", body.contains("image/jpeg"))
        assertTrue("the photo bytes must be the part's content", body.contains("fake-jpeg-bytes"))
    }

    @Test
    fun `upload contact photo maps the 10MB size rejection to a Client error`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setBody(
                    """{"error":{"code":"validation_failed","message":"File too large. Maximum size is 10MB"}}"""
                )
        )

        val result = client.uploadContactPhoto(9, ByteArray(1024), "image/jpeg")

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertTrue(error is ApiError.Client)
        assertEquals(400, (error as ApiError.Client).code)
    }

    @Test
    fun `list external identities sends the contact filter and parses the page`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "external_identities": [
                        {"id": "i1", "entity_id": "u5", "system": "paperless", "external_id": "doc-1", "sync_status": "synced"},
                        {"id": "i2", "entity_id": "u5", "system": "immich", "external_id": "person-1", "url": "https://immich.example/person"}
                      ],
                      "total": 2,
                      "next_cursor": "",
                      "limit": 100
                    }
                    """.trimIndent()
                )
        )

        val result = client.listExternalIdentities("u5")

        assertTrue(result.isSuccess)
        val page = result.getOrThrow()
        assertEquals(2, page.externalIdentities.size)
        assertEquals("paperless", page.externalIdentities[0].system)
        assertEquals("person-1", page.externalIdentities[1].externalId)
        assertEquals(2, page.total)

        val request = server.takeRequest()
        assertEquals("/api/v1/external-identities?contact_id=u5&limit=100", request.path)
    }

    @Test
    fun `delete external identity sends a DELETE`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                200
            ).setBody("""{"message":"External identity deleted"}""")
        )

        val result = client.deleteExternalIdentity("i1")

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/external-identities/i1", request.path)
    }

    // --- Issue #836: external activities + Immich sync-now ---

    @Test
    fun `list external activities sends the contact filter and parses the page`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "external_activities": [
                        {
                          "id": "a1",
                          "entity_id": "u5",
                          "source_system": "immich",
                          "external_id": "asset-1",
                          "type": "photo-appearance",
                          "occurred_at": "2026-08-01T10:00:00Z",
                          "payload": {"person_name": "Alice", "asset_id": "asset-1"}
                        }
                      ],
                      "total": 1,
                      "next_cursor": "",
                      "limit": 100
                    }
                    """.trimIndent()
                )
        )

        val result = client.listExternalActivities("u5")

        assertTrue(result.isSuccess)
        val page = result.getOrThrow()
        assertEquals(1, page.externalActivities.size)
        assertEquals("photo-appearance", page.externalActivities[0].type)
        assertEquals("Alice", page.externalActivities[0].payload?.get("person_name"))
        assertEquals(1, page.total)

        val request = server.takeRequest()
        assertEquals("/api/v1/external-activities?contact_id=u5&limit=100", request.path)
    }

    @Test
    fun `sync immich now sends a bare POST`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"message": "Immich sync completed"}""")
        )

        val result = client.syncImmichNow()

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/immich/sync", request.path)
    }

    @Test
    fun `immich config parses has_api_key`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"base_url": "https://immich.example", "has_api_key": true, "sync_enabled": true}"""
                )
        )

        val result = client.getImmichConfig()

        assertTrue(result.isSuccess)
        assertEquals(true, result.getOrThrow().hasApiKey)
        assertEquals("https://immich.example", result.getOrThrow().baseUrl)
    }

    @Test
    fun `immich people are unwrapped from the response`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"people": [{"id": "p1", "name": "Alice"}, {"id": "p2", "name": ""}]}"""
                )
        )

        val result = client.listImmichPeople()

        assertTrue(result.isSuccess)
        assertEquals(2, result.getOrThrow().size)
        assertEquals("Alice", result.getOrThrow()[0].name)

        val request = server.takeRequest()
        assertEquals("/api/v1/immich/people", request.path)
    }

    @Test
    fun `link immich contact posts to the contact link path`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(201)
                .setBody("""{"external_identity": {"id": "i1", "system": "immich"}}""")
        )

        val result = client.linkImmichContact("u5", "p1", "Alice")

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/immich/contacts/u5/link", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"person_id\":\"p1\""))
        assertTrue(body.contains("\"person_name\":\"Alice\""))
    }

    @Test
    fun `immich contact summary unwraps the nullable summary`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {"summary": {"identity": {"id": "i1"}, "person_name": "Alice", "photo_count": 7}}
                    """.trimIndent()
                )
        )

        val result = client.getImmichContactSummary("u5")

        assertTrue(result.isSuccess)
        assertEquals("Alice", result.getOrThrow()?.personName)
        assertEquals(7, result.getOrThrow()?.photoCount)
    }

    @Test
    fun `immich contact summary is null when unlinked`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"summary": null}"""))

        val result = client.getImmichContactSummary("u5")

        assertTrue(result.isSuccess)
        assertEquals(null, result.getOrThrow())
    }

    @Test
    fun `immich contact assets are unwrapped from the response`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"assets": [{"id": "a1", "occurred_at": "2026-08-01T10:00:00Z"}]}""")
        )

        val result = client.listImmichContactAssets("u5")

        assertTrue(result.isSuccess)
        assertEquals(1, result.getOrThrow().size)
        assertEquals("a1", result.getOrThrow()[0].id)

        val request = server.takeRequest()
        assertEquals("/api/v1/immich/contacts/u5/assets", request.path)
    }

    @Test
    fun `immich asset image returns the raw bytes`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "image/jpeg")
                .setBody("fake-jpeg-image-bytes")
        )

        val result = client.getImmichAssetImageBytes("u5", "a1")

        assertTrue(result.isSuccess)
        assertEquals("fake-jpeg-image-bytes", result.getOrThrow().toString(Charsets.UTF_8))

        val request = server.takeRequest()
        assertEquals("/api/v1/immich/contacts/u5/assets/a1/image", request.path)
    }

    // --- Issue #236: Immich config CRUD + test-connection ---

    @Test
    fun `save immich config puts to the config path`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"base_url": "https://immich.example", "has_api_key": true, "sync_enabled": true}"""
                )
        )

        val result = client.saveImmichConfig(
            com.mycorrhizal.crm.model.network.ImmichConfigInput(
                baseUrl = "https://immich.example",
                apiKey = "secret"
            )
        )

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/v1/immich/config", request.path)
        assertTrue(request.body.readUtf8().contains("\"api_key\":\"secret\""))
    }

    @Test
    fun `delete immich config deletes the config path`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"message": "Immich config deleted"}""")
        )

        val result = client.deleteImmichConfig()

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/immich/config", request.path)
    }

    @Test
    fun `test immich connection reports a diagnosed failure as a success`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"ok": false, "stage": "auth", "message": "invalid API key"}""")
        )

        val result = client.testImmichConnection()

        assertTrue(result.isSuccess)
        assertFalse(result.getOrThrow().ok)
        assertEquals("invalid API key", result.getOrThrow().message)
    }

    // --- Issue #236: Paperless create/link surface ---

    @Test
    fun `paperless config parses has_api_token`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"base_url": "https://paperless.example", "has_api_token": true}""")
        )

        val result = client.getPaperlessConfig()

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().hasApiToken)
    }

    @Test
    fun `search parses the entities section`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"query":"acme","notes":[],"activities":[],"entities":[
                    {"id":"e1","kind":"organisation","name":"Acme Corp","sensitivity":"normal"}]}"""
            )
        )

        val result = client.search("acme")

        val hit = result.getOrThrow().entities.single()
        assertEquals("e1", hit.id)
        assertEquals("organisation", hit.kind)
        assertEquals("Acme Corp", hit.name)
        assertEquals("normal", hit.sensitivity)
    }

    @Test
    fun `search parses matched_on on contact and entity hits and tolerates its absence`() =
        runBlocking {
            // Wire shape of backend #2757: contact hits list the fields they matched in a fixed
            // order, entity hits are always ["name"], and the key is omitted when unknown.
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"query":"zebracorp","contacts":[
                    {"id":7,"fn":"Beatrix Marlow","org":"Zebracorp Holdings","matched_on":["organization"]},
                    {"id":8,"fn":"Fenn Zebracorp","matched_on":["name","organization"]},
                    {"id":9,"fn":"Older Server"}],
                    "notes":[],"activities":[],"entities":[
                    {"id":"e1","kind":"organisation","name":"Zebracorp Holdings","sensitivity":"normal","matched_on":["name"]},
                    {"id":"e2","kind":"place","name":"Zebracorp Yard","sensitivity":"normal"}]}"""
                )
            )

            val result = client.search("zebracorp").getOrThrow()

            assertEquals(
                mapOf(7 to listOf("organization"), 8 to listOf("name", "organization")),
                result.matchedOnByContactId()
            )
            assertEquals(listOf("name"), result.entities[0].matchedOn)
            assertEquals(null, result.entities[1].matchedOn)
        }

    @Test
    fun `search tolerates a server that omits entities`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"query":"acme","notes":[]}""")
        )
        assertTrue(client.search("acme").getOrThrow().entities.isEmpty())
    }

    @Test
    fun `search paperless documents omits the query param when null`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"documents": [{"id": 1, "title": "Lease"}]}""")
        )

        val result = client.searchPaperlessDocuments()

        assertTrue(result.isSuccess)
        assertEquals(1, result.getOrThrow().size)
        assertEquals("Lease", result.getOrThrow()[0].title)
        val request = server.takeRequest()
        assertEquals("/api/v1/paperless/documents", request.path)
    }

    @Test
    fun `search paperless documents includes the query param when present`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"documents": []}"""))

        client.searchPaperlessDocuments("lease")

        val request = server.takeRequest()
        assertEquals("/api/v1/paperless/documents?query=lease", request.path)
    }

    @Test
    fun `link paperless contact posts the document id`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(201)
                .setBody("""{"external_identity": {"id": "i1", "system": "paperless"}}""")
        )

        val result = client.linkPaperlessContact("u5", "42")

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/paperless/contacts/u5/link", request.path)
        assertTrue(request.body.readUtf8().contains("\"document_id\":\"42\""))
    }

    // --- Issue #236: Seafile create/link surface ---

    @Test
    fun `seafile libraries are unwrapped from the response`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"libraries": [{"id": "r1", "name": "My Library", "type": "library"}]}"""
                )
        )

        val result = client.listSeafileLibraries()

        assertTrue(result.isSuccess)
        assertEquals(1, result.getOrThrow().size)
        assertEquals("My Library", result.getOrThrow()[0].name)
    }

    @Test
    fun `seafile dir listing sends repo id and path`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"items": [{"id": "f1", "name": "doc.pdf", "type": "file", "size": 1024}]}"""
                )
        )

        val result = client.listSeafileDir("r1", "/docs")

        assertTrue(result.isSuccess)
        assertEquals(1, result.getOrThrow().size)
        assertEquals(1024L, result.getOrThrow()[0].size)
        val request = server.takeRequest()
        assertEquals("/api/v1/seafile/libraries/r1/dir?path=%2Fdocs", request.path)
    }

    @Test
    fun `link seafile contact posts the item shape`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(201)
                .setBody("""{"external_identity": {"id": "i1", "system": "seafile"}}""")
        )

        val result = client.linkSeafileContact(
            "u5",
            com.mycorrhizal.crm.model.network.SeafileLinkRequest(
                repoId = "r1",
                path = "/docs/doc.pdf",
                name = "doc.pdf",
                type = "file",
                size = 1024
            )
        )

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/seafile/contacts/u5/link", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"repo_id\":\"r1\""))
        assertTrue(body.contains("\"path\":\"/docs/doc.pdf\""))
    }

    // --- Issue #236: Nextcloud create/link surface ---

    @Test
    fun `nextcloud config parses username and has_app_password`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"base_url": "https://nc.example", "username": "drew", "has_app_password": true}"""
                )
        )

        val result = client.getNextcloudConfig()

        assertTrue(result.isSuccess)
        assertEquals("drew", result.getOrThrow().username)
        assertTrue(result.getOrThrow().hasAppPassword)
    }

    @Test
    fun `nextcloud dir listing defaults to the dav root`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"items": [{"name": "Photos", "path": "/Photos", "type": "dir"}]}""")
        )

        val result = client.listNextcloudDir()

        assertTrue(result.isSuccess)
        assertEquals(1, result.getOrThrow().size)
        assertEquals("Photos", result.getOrThrow()[0].name)
        val request = server.takeRequest()
        assertEquals("/api/v1/nextcloud/dir?path=%2F", request.path)
    }

    @Test
    fun `link nextcloud contact posts the item shape`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(201)
                .setBody("""{"external_identity": {"id": "i1", "system": "nextcloud"}}""")
        )

        val result = client.linkNextcloudContact(
            "u5",
            com.mycorrhizal.crm.model.network.NextcloudLinkRequest(
                path = "/Photos/img.jpg",
                name = "img.jpg",
                type = "file",
                size = 2048
            )
        )

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/nextcloud/contacts/u5/link", request.path)
        assertTrue(request.body.readUtf8().contains("\"path\":\"/Photos/img.jpg\""))
    }

    @Test
    fun `get contact parses the full record`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "id": 7,
                      "uid": "u7",
                      "etag": "abc",
                      "card": {
                        "name": {"full": "Carol King", "components": [{"kind": "given", "value": "Carol"}]},
                        "emails": [{"address": "carol@x.com", "contexts": ["work"]}],
                        "phones": [{"number": "+1-555-0100", "features": ["cell"]}]
                      },
                      "crm": {"circles": ["friends"]},
                      "archived": false
                    }
                    """.trimIndent()
                )
        )

        val result = client.getContact(7)

        assertTrue(result.isSuccess)
        val record = result.getOrThrow()
        assertEquals(7, record.id)
        assertEquals("Carol King", record.card?.name?.full)
        assertEquals("carol@x.com", record.card?.emails?.firstOrNull()?.address)
        assertEquals(listOf("friends"), record.crm?.circles)

        val request = server.takeRequest()
        assertEquals("/api/v1/contacts/7", request.path)
    }

    @Test
    fun `get briefing parses the full prep-view composite`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "contact_id": 7,
                      "uid": "u7",
                      "name": "Carol King",
                      "kind": "human",
                      "photo_thumbnail": "data:image/png;base64,abc",
                      "last_activity": {
                        "id": 41,
                        "title": "Coffee",
                        "type": "visit",
                        "description": "Catch-up",
                        "date": "2026-08-10T14:00:00Z"
                      },
                      "recent_notes": [
                        {"ID": 9, "content": "Talks about her garden"}
                      ],
                      "cadence": {
                        "policy": {
                          "id": "pol-1",
                          "entity_id": "u7",
                          "target_interval_days": 30,
                          "qualifying_types": ["visit", "meal"]
                        },
                        "health": {
                          "has_qualifying_interaction": true,
                          "last_interaction": "2026-08-10T14:00:00Z",
                          "next_due": "2026-09-09T14:00:00Z",
                          "overdue_by": 2
                        }
                      },
                      "open_agenda_items": [
                        {"id": "ag-1", "content": "Ask about the surgery"}
                      ],
                      "relationships": [
                        {
                          "edge": {
                            "id": "edge-1",
                            "source_id": "u7",
                            "target_id": "u8",
                            "type": "spouse_of",
                            "directional": false,
                            "status": "confirmed"
                          },
                          "other_party_contact_id": 8,
                          "other_party_name": "Bob Marley",
                          "other_party_uid": "u8",
                          "display_token": "spouse_of"
                        }
                      ],
                      "life_events": [
                        {"id": "le-1", "entity_id": "u7", "type": "graduated", "description": "MSc"}
                      ],
                      "upcoming_reminders": [
                        {"ID": 3, "message": "Send card", "remind_at": "2026-08-20T09:00:00Z"}
                      ],
                      "upcoming_dates": [
                        {"label": "birthday", "date": "--12-25", "days_until": 5}
                      ]
                    }
                    """.trimIndent()
                )
        )

        val result = client.getBriefing(7)

        assertTrue(result.isSuccess)
        val briefing = result.getOrThrow()
        assertEquals(7, briefing.contactId)
        assertEquals("Carol King", briefing.name)
        assertEquals("human", briefing.kind)
        assertEquals("data:image/png;base64,abc", briefing.photoThumbnail)

        assertEquals("Coffee", briefing.lastActivity?.title)
        assertEquals("visit", briefing.lastActivity?.type)
        assertEquals(1, briefing.recentNotes.size)
        assertEquals("Talks about her garden", briefing.recentNotes.first().content)

        assertEquals(30, briefing.cadence?.policy?.targetIntervalDays)
        assertEquals(listOf("visit", "meal"), briefing.cadence?.policy?.qualifyingTypes)
        assertTrue(briefing.cadence?.health?.hasQualifyingInteraction ?: false)
        assertEquals(2, briefing.cadence?.health?.overdueBy)

        assertEquals(1, briefing.openAgendaItems.size)
        assertEquals("Ask about the surgery", briefing.openAgendaItems.first().content)

        assertEquals(1, briefing.relationships.size)
        val rel = briefing.relationships.first()
        assertEquals("Bob Marley", rel.otherPartyName)
        assertEquals(8, rel.otherPartyContactId)
        assertEquals("spouse_of", rel.displayToken)
        assertEquals("spouse_of", rel.edge?.type)
        assertEquals("u8", rel.edge?.targetId)

        assertEquals(1, briefing.lifeEvents.size)
        assertEquals("graduated", briefing.lifeEvents.first().type)

        assertEquals(1, briefing.upcomingReminders.size)
        assertEquals("Send card", briefing.upcomingReminders.first().message)

        assertEquals(1, briefing.upcomingDates.size)
        assertEquals("birthday", briefing.upcomingDates.first().label)
        assertEquals(5, briefing.upcomingDates.first().daysUntil)

        val request = server.takeRequest()
        assertEquals("/api/v1/contacts/7/briefing", request.path)
    }

    @Test
    fun `get briefing tolerates every collection key being absent`() = runBlocking {
        // The exact web crash: a contact with no history once returned every
        // collection block ABSENT (not `[]`), and PrepViewPage dereferenced
        // `.length` on them — white-screening the page into the ErrorBoundary.
        // Decoding into the Kotlin model makes absent vs [] indistinguishable,
        // so assert against the raw JSON with the keys omitted, exactly the
        // trap /CLAUDE.md frontend trap #8 describes.
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "contact_id": 1,
                      "uid": "u1",
                      "name": "Empty"
                    }
                    """.trimIndent()
                )
        )

        val result = client.getBriefing(1)

        assertTrue(result.isSuccess)
        val briefing = result.getOrThrow()
        assertEquals("Empty", briefing.name)
        assertTrue(briefing.recentNotes.isEmpty())
        assertTrue(briefing.openAgendaItems.isEmpty())
        assertTrue(briefing.relationships.isEmpty())
        assertTrue(briefing.lifeEvents.isEmpty())
        assertTrue(briefing.upcomingReminders.isEmpty())
        assertTrue(briefing.upcomingDates.isEmpty())
        assertEquals(null, briefing.cadence)
        assertEquals(null, briefing.lastActivity)
    }

    @Test
    fun `get briefing normalizes an explicit JSON null collection to an empty list`() =
        runBlocking {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """
                    {
                      "contact_id": 2,
                      "uid": "u2",
                      "name": "Nulls",
                      "recent_notes": null,
                      "relationships": null,
                      "upcoming_dates": null
                    }
                        """.trimIndent()
                    )
            )

            val result = client.getBriefing(2)

            assertTrue(result.isSuccess)
            val briefing = result.getOrThrow()
            assertTrue(briefing.recentNotes.isEmpty())
            assertTrue(briefing.relationships.isEmpty())
            assertTrue(briefing.upcomingDates.isEmpty())
        }

    @Test
    fun `get briefing failure maps to the backend error`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(404)
                .setBody("""{"error":{"code":"not_found","message":"Contact not found"}}""")
        )

        val result = client.getBriefing(999)

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertTrue(error is ApiError.Client)
        assertEquals(404, (error as ApiError.Client).code)
    }

    // --- Issue #383 (ADR-0023): relationship health score ---

    @Test
    fun `getContactScore parses the score, band and all five facets`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "contact_id": 1,
                      "score": 72,
                      "band": "moss",
                      "recency": {"value": 80, "weight": 35, "reason": "Last qualifying interaction 5 day(s) ago (target every 30 days)"},
                      "frequency": {"value": 60, "weight": 20, "reason": "Some cadence"},
                      "closeness": {"value": 85, "weight": 20, "reason": "Close relation"},
                      "reach_out": {"value": 100, "weight": 15, "reason": "No pending reach-out"},
                      "last_updated": {"value": 90, "weight": 10, "reason": "Updated recently"}
                    }
                    """.trimIndent()
                )
        )

        val result = client.getContactScore(1)

        assertTrue(result.isSuccess)
        val score = result.getOrThrow()
        assertEquals(1, score.contactId)
        assertEquals(72, score.score)
        assertEquals("moss", score.band)
        assertEquals(80.0, score.recency.value, 0.0)
        assertEquals(35.0, score.recency.weight, 0.0)
        assertEquals(
            "Last qualifying interaction 5 day(s) ago (target every 30 days)",
            score.recency.reason
        )
        assertEquals(60.0, score.frequency.value, 0.0)
        assertEquals(85.0, score.closeness.value, 0.0)
        assertEquals(100.0, score.reachOut.value, 0.0)
        assertEquals(15.0, score.reachOut.weight, 0.0)
        assertEquals(90.0, score.lastUpdated.value, 0.0)
        assertEquals(10.0, score.lastUpdated.weight, 0.0)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/contacts/1/score", request.path)
    }

    @Test
    fun `getContactScore maps a 404 to a Client error`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(404)
                .setBody("""{"error":{"code":"not_found","message":"Contact not found"}}""")
        )

        val result = client.getContactScore(999)

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertTrue(error is ApiError.Client)
        assertEquals(404, (error as ApiError.Client).code)
    }

    @Test
    fun `current user parses profile`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"id": 3, "username": "alice", "email": "a@x.com", "is_admin": true, "language": "de"}"""
                )
        )

        val result = client.currentUser()

        assertTrue(result.isSuccess)
        val profile = result.getOrThrow()
        assertEquals(3, profile.id)
        assertEquals("alice", profile.username)
        assertTrue(profile.isAdmin)
        assertEquals("de", profile.language)
    }

    @Test
    fun `404 maps to Client error`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(404)
                .setBody("""{"error":{"code":"not_found","message":"Contact not found"}}""")
        )

        val result = client.getContact(999)

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertTrue(error is ApiError.Client)
        assertEquals(404, (error as ApiError.Client).code)
        assertEquals("Contact not found", error.body)
    }

    @Test
    fun `malformed json maps to Parse error`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"contacts": [}""")
        )

        val result = client.listContacts()

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull()
        assertNotNull(error)
    }

    @Test
    fun `create contact sends a POST body and unwraps the wrapped response`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(201)
                .setBody(
                    """
                    {
                      "message": "Contact created successfully",
                      "contact": {
                        "id": 9,
                        "uid": "u9",
                        "card": {"name": {"full": "Carol King"}},
                        "crm": {"circles": ["friends"]}
                      }
                    }
                    """.trimIndent()
                )
        )
        val input = ContactRecordInput(
            card = Card(name = Name(full = "Carol King")),
            crm = CRMEnvelope(circles = listOf("friends"))
        )

        val result = client.createContact(input)

        assertTrue(result.isSuccess)
        // §2.6: the POST wrapper is unwrapped; callers get the bare record.
        assertEquals(9, result.getOrThrow().id)
        assertEquals("Carol King", result.getOrThrow().card?.name?.full)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/contacts", request.path)
        // Body carries the neutral Card; check for the given-name component.
        assertTrue(request.body.readUtf8().contains("Carol"))
    }

    @Test
    fun `create contact with a 400 validation error maps to Client error`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setBody(
                    """{"error":{"code":"validation_failed","message":"at least one name component (kind=given) or name.full is required"}}"""
                )
        )

        val result = client.createContact(ContactRecordInput(card = Card()))

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertTrue(error is ApiError.Client)
        assertEquals(400, (error as ApiError.Client).code)
    }

    @Test
    fun `update contact sends a PUT to the contact path`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "id": 9,
                      "uid": "u9",
                      "card": {"name": {"full": "Carol King Renamed"}}
                    }
                    """.trimIndent()
                )
        )
        val input = ContactRecordInput(card = Card(name = Name(full = "Carol King Renamed")))

        val result = client.updateContact(9, input)

        assertTrue(result.isSuccess)
        assertEquals("Carol King Renamed", result.getOrThrow().card?.name?.full)

        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/v1/contacts/9", request.path)
    }

    @Test
    fun `list contact activities parses the bare activities array`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "activities": [
                        {"ID": 1, "title": "Coffee with Dana", "type": "visit", "date": "2026-08-01T10:00:00Z"},
                        {"ID": 2, "title": "Phone call", "type": "call", "date": "2026-08-02T11:00:00Z"}
                      ]
                    }
                    """.trimIndent()
                )
        )

        val result = client.listContactActivities(5)

        assertTrue(result.isSuccess)
        val activities = result.getOrThrow().activities
        assertEquals(2, activities.size)
        assertEquals(1, activities[0].id)
        assertEquals("Coffee with Dana", activities[0].title)
        assertEquals("call", activities[1].type)

        val request = server.takeRequest()
        assertEquals("/api/v1/contacts/5/activities", request.path)
    }

    // --- Issue #2136: add a contact to existing activities --------------------

    @Test
    fun `addContactToActivities posts activity_ids and parses each status in order`() =
        runBlocking {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """
                    {"contact_id":5,"results":[
                      {"activity_id":1,"status":"added"},
                      {"activity_id":2,"status":"already_member"},
                      {"activity_id":3,"status":"not_found"},
                      {"activity_id":4,"status":"future_status"}
                    ]}
                        """.trimIndent()
                    )
            )

            val result = client.addContactToActivities(5, listOf(1, 2, 3, 4))

            assertTrue(result.isSuccess)
            val response = result.getOrThrow()
            assertEquals(5, response.contactId)
            assertEquals(
                listOf(
                    AddToActivityStatus.ADDED,
                    AddToActivityStatus.ALREADY_MEMBER,
                    AddToActivityStatus.NOT_FOUND,
                    AddToActivityStatus.UNKNOWN
                ),
                response.results.map { it.outcome }
            )
            assertEquals(listOf(1, 2, 3, 4), response.results.map { it.activityId })

            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/v1/contacts/5/activities", request.path)
            assertEquals("""{"activity_ids":[1,2,3,4]}""", request.body.readUtf8())
        }

    @Test
    fun `addContactToActivities maps 404 and 400 to Client errors`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":"not found"}"""))
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"bad ids"}"""))

        val notFound = client.addContactToActivities(5, listOf(1)).exceptionOrNull()
        val badRequest = client.addContactToActivities(5, emptyList()).exceptionOrNull()

        assertEquals(404, (notFound as ApiError.Client).code)
        assertEquals(400, (badRequest as ApiError.Client).code)
    }

    @Test
    fun `listActivities forwards the search term`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"activities":[]}"""))

        client.listActivities(limit = 20, includeContacts = true, search = "coffee")

        assertEquals(
            "/api/v1/activities?limit=20&include=contacts&search=coffee",
            server.takeRequest().path
        )
    }

    @Test
    fun `listActivities sends sort=date only when asked (2360)`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"activities":[]}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"activities":[]}"""))

        client.listActivities(limit = 20)
        client.listActivities(limit = 20, sortByDate = true)

        assertEquals("/api/v1/activities?limit=20", server.takeRequest().path)
        assertEquals("/api/v1/activities?limit=20&sort=date", server.takeRequest().path)
    }

    @Test
    fun `list contact activities sends search date and cursor params and parses next_cursor`() =
        runBlocking {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """{"activities":[{"ID":1,"title":"Coffee with Dana"}],"next_cursor":"cursor-2","limit":25}"""
                    )
            )

            val result = client.listContactActivities(
                5,
                cursor = "c1",
                limit = 25,
                search = "coffee",
                fromDate = "2026-08-01",
                toDate = "2026-08-10"
            )

            assertTrue(result.isSuccess)
            assertEquals("cursor-2", result.getOrThrow().nextCursor)

            val request = server.takeRequest()
            assertEquals(
                "/api/v1/contacts/5/activities?cursor=c1&limit=25&search=coffee&fromDate=2026-08-01&toDate=2026-08-10",
                request.path
            )
        }

    @Test
    fun `delete activity sends a DELETE and succeeds`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"message":"Activity deleted"}""")
        )

        val result = client.deleteActivity(7)

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/activities/7", request.path)
    }

    @Test
    fun `delete activity surfaces a 404 as a failure`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(404).setBody("""{"error":"Activity not found"}""")
        )

        val result = client.deleteActivity(999)

        assertTrue(result.isFailure)
    }

    @Test
    fun `create activity posts and unwraps the wrapped response`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "message": "Activity created successfully",
                      "activity": {"ID": 7, "title": "Lunch", "type": "meal"}
                    }
                    """.trimIndent()
                )
        )

        val result = client.createActivity(
            ActivityInput(title = "Lunch", type = "meal", contactIds = listOf(5))
        )

        assertTrue(result.isSuccess)
        assertEquals(7, result.getOrThrow().id)
        assertEquals("Lunch", result.getOrThrow().title)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/activities", request.path)
        assertTrue(request.body.readUtf8().contains("5"))
    }

    @Test
    fun `create activity sends the idempotency key header when one is supplied`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"message":"ok","activity":{"ID":7,"title":"Call"}}""")
        )

        val result = client.createActivity(
            ActivityInput(title = "Call", date = "2026-09-04T00:00:00Z", type = "call"),
            idempotencyKey = "row-key-1"
        )

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        // ANDROID-02 (issue #479): the outbox's per-row retry key must reach the server on the
        // wire, or an ambiguous-failure retry creates a duplicate Activity (CON-04/ADR-0010).
        assertEquals("row-key-1", request.getHeader("Idempotency-Key"))
    }

    @Test
    fun `create activity sends no idempotency key header when none is supplied`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"message":"ok","activity":{"ID":7,"title":"Call"}}""")
        )

        val result = client.createActivity(ActivityInput(title = "Call", type = "call"))

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals(null, request.getHeader("Idempotency-Key"))
    }

    @Test
    fun `update activity sends a PUT and parses the raw activity`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"ID": 7, "title": "Lunch and coffee", "type": "meal"}"""
                )
        )

        val result = client.updateActivity(7, ActivityInput(title = "Lunch and coffee"))

        assertTrue(result.isSuccess)
        assertEquals("Lunch and coffee", result.getOrThrow().title)

        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/v1/activities/7", request.path)
    }

    @Test
    fun `get activity parses a single activity with participants`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "ID": 7,
                      "title": "Lunch",
                      "type": "meal",
                      "contacts": [{"ID": 5, "firstname": "Dana"}, {"ID": 9, "firstname": "Carol"}],
                      "external_ref": "cal-event-42"
                    }
                    """.trimIndent()
                )
        )

        val result = client.getActivity(7)

        assertTrue(result.isSuccess)
        val activity = result.getOrThrow()
        assertEquals(7, activity.id)
        assertEquals(listOf(5, 9), activity.contacts?.mapNotNull { it.id.takeIf { id -> id != 0 } })
        assertEquals("cal-event-42", activity.externalRef)

        val request = server.takeRequest()
        assertEquals("/api/v1/activities/7", request.path)
    }

    @Test
    fun `list activities parses the cursor page`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "activities": [{"ID": 1, "title": "Visit"}],
                      "next_cursor": "cursor-9",
                      "limit": 25
                    }
                    """.trimIndent()
                )
        )

        val result = client.listActivities(cursor = "cursor-9", limit = 25)

        assertTrue(result.isSuccess)
        val page = result.getOrThrow()
        assertEquals(1, page.activities.size)
        assertEquals("cursor-9", page.nextCursor)
    }

    @Test
    fun `list activities with includeContacts appends the include query param`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"activities": [], "next_cursor": "", "limit": 25}""")
        )

        client.listActivities(includeContacts = true)

        val request = server.takeRequest()
        assertEquals("/api/v1/activities?include=contacts", request.path)
    }

    // Trap-#8 (`/CLAUDE.md`): GetActivities marshals a nil Go slice as JSON `null`, not `[]`, for
    // zero activities — a different failure mode than the absent-key one below. Both must parse.
    @Test
    fun `list activities normalizes an explicit JSON null to an empty list`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"activities": null, "next_cursor": "", "limit": 25}""")
        )

        val result = client.listActivities()

        assertTrue(result.isSuccess)
        assertEquals(0, result.getOrThrow().activities.size)
    }

    @Test
    fun `list activities tolerates the collection key being fully absent`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"next_cursor": "", "limit": 25}""")
        )

        val result = client.listActivities()

        assertTrue(result.isSuccess)
        assertEquals(0, result.getOrThrow().activities.size)
    }

    // M9: the Notes drawer inbox — GET /notes, the N4 unfiled-notes queue (ticket's test case 3).
    @Test
    fun `list notes parses the cursor page and its total`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "notes": [{"ID": 3, "content": "Buy milk", "date": "2026-08-01T10:00:00Z"}],
                  "next_cursor": "cursor-2",
                  "limit": 25,
                  "total": 9
                }
                """.trimIndent()
            )
        )

        val result = client.listNotes(cursor = "cursor-1", limit = 25)

        assertTrue(result.isSuccess)
        val page = result.getOrThrow()
        assertEquals(1, page.notes.size)
        assertEquals("Buy milk", page.notes[0].content)
        assertEquals("cursor-2", page.nextCursor)
        assertEquals(9, page.total)

        val request = server.takeRequest()
        assertEquals("/api/v1/notes?cursor=cursor-1&limit=25", request.path)
    }

    // Issue #2224: additive query parameters from #2223; the defaults above stay untouched.
    @Test
    fun `list notes sends scope and include contacts and parses the nested contact`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                {
                  "notes": [{"ID": 8, "content": "Fair", "contact_id": 5,
                    "contact": {"ID": 5, "firstname": "Ada", "lastname": "Lovelace"}}],
                  "next_cursor": "", "limit": 25, "total": 1
                }
                    """.trimIndent()
                )
            )

            val result = client.listNotes(scope = "all", includeContacts = true)

            assertEquals("Ada Lovelace", result.getOrThrow().notes.single().contact?.displayName)
            assertEquals("/api/v1/notes?scope=all&include=contacts", server.takeRequest().path)
        }

    @Test
    fun `list notes sends only scope when contacts are not requested`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"total": 0}"""))

        client.listNotes(scope = "unfiled")

        assertEquals("/api/v1/notes?scope=unfiled", server.takeRequest().path)
    }

    // Issue #2616 / backend #2744: sort=date orders by the note's own date; the cursor it returns
    // is sort-specific, so the same sort rides along on every page request.
    @Test
    fun `list notes sends sort alongside scope and the resume cursor`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"total": 0}"""))

        client.listNotes(cursor = "c-2", scope = "all", includeContacts = true, sort = "date")

        assertEquals(
            "/api/v1/notes?cursor=c-2&scope=all&include=contacts&sort=date",
            server.takeRequest().path
        )
    }

    @Test
    fun `list notes omits sort unless asked so an older server sees the unchanged request`() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"total": 0}"""))

            client.listNotes(scope = "all")

            assertEquals("/api/v1/notes?scope=all", server.takeRequest().path)
        }

    // Issue #2797 / backend #2813: GET /contacts/{id}/notes takes the same sort=date; its cursor is
    // sort-specific, so the sort rides along with the resume cursor on a load-more request too.
    @Test
    fun `contact notes send sort=date on the first page and with the resume cursor`() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"notes": []}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"notes": []}"""))

            client.listContactNotes(5, limit = 25, sort = "date")
            client.listContactNotes(5, cursor = "c-2", limit = 25, sort = "date")

            assertEquals("/api/v1/contacts/5/notes?limit=25&sort=date", server.takeRequest().path)
            assertEquals(
                "/api/v1/contacts/5/notes?cursor=c-2&limit=25&sort=date",
                server.takeRequest().path
            )
        }

    @Test
    fun `contact notes omit sort unless asked so an older server sees the unchanged request`() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"notes": []}"""))

            client.listContactNotes(5)

            assertEquals("/api/v1/contacts/5/notes", server.takeRequest().path)
        }

    // Trap-#8 (`/CLAUDE.md`): GetUnassignedNotes marshals a nil Go slice as JSON `null`, not
    // `[]`, for zero unfiled notes — a different failure mode than the absent-key one below.
    @Test
    fun `list notes normalizes an explicit JSON null to an empty list`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"notes": null, "next_cursor": "", "limit": 25, "total": 0}""")
        )

        val result = client.listNotes()

        assertTrue(result.isSuccess)
        assertEquals(0, result.getOrThrow().notes.size)
    }

    @Test
    fun `list notes tolerates the collection key being fully absent`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"total": 0}"""))

        val result = client.listNotes()

        assertTrue(result.isSuccess)
        assertEquals(0, result.getOrThrow().notes.size)
    }

    @Test
    fun `list contact notes parses the wrapped notes array`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "notes": [
                        {"ID": 3, "content": "Loves climbing", "date": "2026-08-01T10:00:00Z"},
                        {"ID": 4, "content": "Met at conference", "date": "2026-08-02T11:00:00Z"}
                      ]
                    }
                    """.trimIndent()
                )
        )

        val result = client.listContactNotes(5)

        assertTrue(result.isSuccess)
        val notes = result.getOrThrow().notes
        assertEquals(2, notes.size)
        assertEquals(3, notes[0].id)
        assertEquals("Loves climbing", notes[0].content)

        val request = server.takeRequest()
        assertEquals("/api/v1/contacts/5/notes", request.path)
    }

    @Test
    fun `list contact notes sends search date and cursor params and parses next_cursor`() =
        runBlocking {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """{"notes":[{"ID":3,"content":"Loves climbing"}],"next_cursor":"cursor-2","limit":25}"""
                    )
            )

            val result = client.listContactNotes(
                5,
                cursor = "c1",
                limit = 25,
                search = "climb",
                fromDate = "2026-08-01",
                toDate = "2026-08-10"
            )

            assertTrue(result.isSuccess)
            assertEquals("cursor-2", result.getOrThrow().nextCursor)

            val request = server.takeRequest()
            assertEquals(
                "/api/v1/contacts/5/notes?cursor=c1&limit=25&search=climb&fromDate=2026-08-01&toDate=2026-08-10",
                request.path
            )
        }

    @Test
    fun `list contact notes omits blank filters`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"notes":[],"next_cursor":""}""")
        )

        client.listContactNotes(5, search = "   ")

        val request = server.takeRequest()
        assertEquals("/api/v1/contacts/5/notes", request.path)
    }

    @Test
    fun `delete note sends a DELETE and succeeds`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"message":"Note deleted"}""")
        )

        val result = client.deleteNote(3)

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/notes/3", request.path)
    }

    @Test
    fun `delete note surfaces a 404 as a failure`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(404).setBody("""{"error":"Note not found"}""")
        )

        val result = client.deleteNote(999)

        assertTrue(result.isFailure)
    }

    @Test
    fun `create note posts to the contact path and unwraps`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "message": "Note created successfully",
                      "note": {"ID": 3, "content": "Loves climbing"}
                    }
                    """.trimIndent()
                )
        )

        val result = client.createNote(5, NoteInput(content = "Loves climbing"))

        assertTrue(result.isSuccess)
        assertEquals(3, result.getOrThrow().id)
        assertEquals("Loves climbing", result.getOrThrow().content)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/contacts/5/notes", request.path)
    }

    @Test
    fun `create unassigned note posts to the notes path`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"message": "Note created successfully", "note": {"ID": 3, "content": "Loves climbing"}}"""
                )
        )

        val result = client.createUnassignedNote(NoteInput(content = "Loves climbing"))

        assertTrue(result.isSuccess)
        assertEquals(3, result.getOrThrow().id)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/notes", request.path)
    }

    @Test
    fun `update note sends a PUT and unwraps the wrapped response`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"message": "Note updated successfully", "note": {"ID": 3, "content": "Loves rock climbing"}}"""
                )
        )

        val result = client.updateNote(3, NoteInput(content = "Loves rock climbing"))

        assertTrue(result.isSuccess)
        assertEquals(3, result.getOrThrow().id)
        assertEquals("Loves rock climbing", result.getOrThrow().content)

        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/v1/notes/3", request.path)
    }

    @Test
    fun `get note parses a single note`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"ID": 3, "content": "Loves climbing", "date": "2026-08-01T10:00:00Z"}"""
                )
        )

        val result = client.getNote(3)

        assertTrue(result.isSuccess)
        assertEquals("Loves climbing", result.getOrThrow().content)
    }

    @Test
    fun `list contact reminders parses the wrapped reminders array`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "reminders": [
                        {"ID": 1, "message": "Call Dana", "remind_at": "2026-08-10T14:00:00Z", "recurrence": "weekly"},
                        {"ID": 2, "message": "Birthday gift", "remind_at": "2026-08-15T09:00:00Z", "recurrence": "yearly"}
                      ]
                    }
                    """.trimIndent()
                )
        )

        val result = client.listContactReminders(5)

        assertTrue(result.isSuccess)
        val reminders = result.getOrThrow().reminders
        assertEquals(2, reminders.size)
        assertEquals("Call Dana", reminders[0].message)
        assertEquals("weekly", reminders[0].recurrence)

        val request = server.takeRequest()
        assertEquals("/api/v1/contacts/5/reminders", request.path)
    }

    @Test
    fun `create reminder posts and unwraps the wrapped response`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "message": "Reminder created successfully",
                      "reminder": {"ID": 1, "message": "Call Dana", "recurrence": "once"}
                    }
                    """.trimIndent()
                )
        )
        val reminder = Reminder(
            message = "Call Dana",
            remindAt = "2026-08-10T14:00:00Z",
            recurrence = ReminderRecurrence.ONCE,
            contactId = 5
        )

        val result = client.createReminder(5, reminder)

        assertTrue(result.isSuccess)
        assertEquals(1, result.getOrThrow().id)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/contacts/5/reminders", request.path)
    }

    @Test
    fun `complete reminder parses the complete response`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"message": "Reminder completed", "reminder": {"ID": 1, "message": "Call Dana", "completed": false}}"""
                )
        )

        val result = client.completeReminder(1)

        assertTrue(result.isSuccess)
        assertEquals(1, result.getOrThrow().reminder?.id)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/reminders/1/complete", request.path)
    }

    @Test
    fun `complete reminder with skip true appends the skip query param`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"message": "Reminder skipped", "reminder": {"ID": 1, "message": "Call Dana", "completed": false}}"""
                )
        )

        val result = client.completeReminder(1, skip = true)

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/reminders/1/complete?skip=true", request.path)
    }

    @Test
    fun `get dashboard parses all four widgets from one composite response`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "birthdays": [
                        {"type": "contact", "name": "Alice", "birthday": "--12-25", "photo_thumbnail": "data:image/png;base64,abc", "contact_id": 1}
                      ],
                      "random_contacts": [
                        {"ID": 3, "firstname": "Bob", "lastname": "Smith", "nickname": "Bobby", "photo_thumbnail": "data:image/png;base64,def"}
                      ],
                      "upcoming_reminders": [
                        {"ID": 7, "message": "Call Dana", "remind_at": "2026-08-15T09:00:00Z", "recurrence": "weekly", "by_mail": true, "contact_id": 3, "contact_name": "Bobby Smith"}
                      ],
                      "overdue": [
                        {"policy": {"id": "cadence-1", "entity_id": "u3", "target_interval_days": 30}, "health": {"has_qualifying_interaction": true, "next_due": "2026-08-01T00:00:00Z", "overdue_by": 13}, "contact_id": 3, "contact_name": "Bobby Smith", "photo_thumbnail": "data:image/png;base64,ghi"}
                      ],
                      "reach_out_suggestions": [
                        {"id": "s1", "contact_vcard_uid": "u3", "kind": "organization", "old_value": "OldCo", "new_value": "NewCo", "audit_event_id": 42, "reminder_id": 9, "status": "pending", "contact_id": 3, "contact_name": "Bobby Smith", "photo_thumbnail": "data:image/png;base64,jkl"}
                      ]
                    }
                    """.trimIndent()
                )
        )

        val result = client.getDashboard()

        assertTrue(result.isSuccess)
        val dashboard = result.getOrThrow()
        // Birthdays.
        assertEquals(1, dashboard.birthdays.size)
        assertEquals("Alice", dashboard.birthdays[0].name)
        assertEquals(1L, dashboard.birthdays[0].contactId)
        // Random contacts — id reads the wire's PascalCase `ID` (the random
        // block is ContactResponse/gorm.Model, not the list's slim
        // ContactSummary), so it must NOT default to 0 here.
        assertEquals(1, dashboard.randomContacts.size)
        assertEquals("Bobby", dashboard.randomContacts[0].nickname)
        assertEquals(3, dashboard.randomContacts[0].id)
        // Upcoming reminders — the M3 embedded contact name must survive parsing.
        assertEquals(1, dashboard.upcomingReminders.size)
        assertEquals(7, dashboard.upcomingReminders[0].id)
        assertEquals("Call Dana", dashboard.upcomingReminders[0].message)
        assertEquals("Bobby Smith", dashboard.upcomingReminders[0].contactName)
        assertEquals("weekly", dashboard.upcomingReminders[0].recurrence)
        assertEquals(true, dashboard.upcomingReminders[0].byMail)
        assertEquals(3, dashboard.upcomingReminders[0].contactId)
        // Overdue cadences.
        assertEquals(1, dashboard.overdue.size)
        assertEquals("cadence-1", dashboard.overdue[0].policy?.id)
        assertEquals(13, dashboard.overdue[0].health?.overdueBy)
        // Issue #177: reach-out suggestions.
        assertEquals(1, dashboard.reachOutSuggestions.size)
        assertEquals("s1", dashboard.reachOutSuggestions[0].id)
        assertEquals("organization", dashboard.reachOutSuggestions[0].kind)
        assertEquals("OldCo", dashboard.reachOutSuggestions[0].oldValue)
        assertEquals("NewCo", dashboard.reachOutSuggestions[0].newValue)
        assertEquals(3L, dashboard.reachOutSuggestions[0].contactId)
        assertEquals("Bobby Smith", dashboard.reachOutSuggestions[0].contactName)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/dashboard", request.requestUrl?.encodedPath)
    }

    @Test
    fun `get dashboard normalizes empty arrays to empty lists`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "birthdays": [],
                      "random_contacts": [],
                      "upcoming_reminders": [],
                      "overdue": [],
                      "favorites": [],
                      "reach_out_suggestions": []
                    }
                    """.trimIndent()
                )
        )

        val result = client.getDashboard()

        assertTrue(result.isSuccess)
        val dashboard = result.getOrThrow()
        assertTrue(dashboard.birthdays.isEmpty())
        assertTrue(dashboard.randomContacts.isEmpty())
        assertTrue(dashboard.upcomingReminders.isEmpty())
        assertTrue(dashboard.overdue.isEmpty())
        assertTrue(dashboard.favorites.isEmpty())
        assertTrue(dashboard.reachOutSuggestions.isEmpty())
    }

    @Test
    fun `get dashboard parses the capped-block totals`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {"birthdays": [], "upcoming_reminders": [], "overdue": [],
                 "birthdays_total": 40, "upcoming_reminders_total": 60, "overdue_total": 26,
                 "reach_out_suggestions_total": 30, "data_decay_overdue_total": 27,
                 "contact_sync_conflicts_total": 3}
                """.trimIndent()
            )
        )

        val dashboard = client.getDashboard().getOrThrow()

        assertEquals(40, dashboard.birthdaysTotal)
        assertEquals(60, dashboard.upcomingRemindersTotal)
        assertEquals(26, dashboard.overdueTotal)
        assertEquals(30, dashboard.reachOutSuggestionsTotal)
        assertEquals(27, dashboard.dataDecayOverdueTotal)
    }

    @Test
    fun `get dashboard tolerates every collection key being absent`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{}""")
        )

        val result = client.getDashboard()

        assertTrue(result.isSuccess)
        val dashboard = result.getOrThrow()
        assertTrue(dashboard.birthdays.isEmpty())
        assertTrue(dashboard.randomContacts.isEmpty())
        assertTrue(dashboard.upcomingReminders.isEmpty())
        assertTrue(dashboard.overdue.isEmpty())
        assertTrue(dashboard.favorites.isEmpty())
        assertTrue(dashboard.reachOutSuggestions.isEmpty())
        assertTrue(dashboard.dataDecayOverdue.isEmpty())
        // Issue #1824: an older server omits every `*_total`; absent must stay
        // null (no caption), never default to 0.
        assertNull(dashboard.birthdaysTotal)
        assertNull(dashboard.upcomingRemindersTotal)
        assertNull(dashboard.overdueTotal)
        assertNull(dashboard.reachOutSuggestionsTotal)
        assertNull(dashboard.dataDecayOverdueTotal)
    }

    @Test
    fun `list overdue data decay policies parses the overdue block`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "overdue": [
                    {
                      "policy": {"id": "d1", "entity_id": "u6", "interval_days": 365, "active": true},
                      "health": {"next_due": "2026-08-01T00:00:00Z", "overdue_by": 40},
                      "contact_id": 6,
                      "contact_name": "Eve Stale"
                    }
                  ]
                }
                """.trimIndent()
            )
        )

        val result = client.listOverdueDataDecayPolicies()

        assertTrue(result.isSuccess)
        val overdue = result.getOrThrow().overdue
        assertEquals(1, overdue.size)
        assertEquals("d1", overdue[0].policy?.id)
        assertEquals(40, overdue[0].health?.overdueBy)
        assertEquals("Eve Stale", overdue[0].contactName)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/data-decay-policies/overdue", request.path)
    }

    @Test
    fun `verify data decay policy posts to the policy-specific endpoint with no body`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"id": "d1", "entity_id": "u6", "interval_days": 365, "active": true, "last_verified_at": "2026-09-24T00:00:00Z"}"""
                )
            )

            val result = client.verifyDataDecayPolicy("d1")

            assertTrue(result.isSuccess)
            assertEquals("2026-09-24T00:00:00Z", result.getOrThrow().lastVerifiedAt)

            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/v1/data-decay-policies/d1/verify", request.path)
            assertEquals(0L, request.bodySize)
        }

    @Test
    fun `dismiss reach-out suggestion posts to the suggestion-specific endpoint`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"message": "Suggestion dismissed"}""")
        )

        val result = client.dismissReachOutSuggestion("suggestion-1")

        assertTrue(result.isSuccess)
        assertEquals("Suggestion dismissed", result.getOrThrow().message)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/reach-out-suggestions/suggestion-1/dismiss", request.path)
    }

    @Test
    fun `get dashboard parses the favorites block with PascalCase ID`() = runBlocking {
        // Issue #212: the favorites block is a list of ContactResponse (gorm.Model),
        // exactly like random_contacts — the id reads the wire's PascalCase `ID`.
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "birthdays": [],
                  "random_contacts": [],
                  "upcoming_reminders": [],
                  "overdue": [],
                  "favorites": [
                    {"ID": 9, "firstname": "Zebra", "lastname": "Smith", "nickname": "Z", "photo_thumbnail": "data:image/png;base64,abc"},
                    {"ID": 2, "firstname": "Alice", "lastname": "Jones"}
                  ]
                }
                """.trimIndent()
            )
        )

        val result = client.getDashboard()

        assertTrue(result.isSuccess)
        val favorites = result.getOrThrow().favorites
        assertEquals(2, favorites.size)
        assertEquals(9, favorites[0].id)
        assertEquals("Zebra", favorites[0].firstname)
        assertEquals("Z", favorites[0].nickname)
        assertEquals(2, favorites[1].id)
    }

    @Test
    fun `update reminder sends a PUT and unwraps the wrapped response`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"message": "Reminder updated successfully", "reminder": {"ID": 1, "message": "Call Dana weekly", "recurrence": "weekly"}}"""
                )
        )

        val result = client.updateReminder(
            1,
            Reminder(message = "Call Dana weekly", recurrence = ReminderRecurrence.WEEKLY)
        )

        assertTrue(result.isSuccess)
        assertEquals(1, result.getOrThrow().id)
        assertEquals("Call Dana weekly", result.getOrThrow().message)

        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/v1/reminders/1", request.path)
    }

    @Test
    fun `get reminder parses a single reminder`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"ID": 1, "message": "Call Dana", "recurrence": "weekly"}"""
                )
        )

        val result = client.getReminder(1)

        assertTrue(result.isSuccess)
        assertEquals("Call Dana", result.getOrThrow().message)
    }

    @Test
    fun `delete reminder sends a DELETE and succeeds`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"message":"Reminder deleted"}""")
        )

        val result = client.deleteReminder(7)

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/reminders/7", request.path)
    }

    @Test
    fun `delete reminder surfaces a 404 as a failure`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(404).setBody("""{"error":"Reminder not found"}""")
        )

        val result = client.deleteReminder(999)

        assertTrue(result.isFailure)
    }

    @Test
    fun `list contact reminder completions parses the wrapped completions array`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "completions": [
                    {"ID": 1, "contact_id": 5, "message": "Call Dana", "completed_at": "2026-08-12T10:00:00Z"},
                    {"ID": 2, "reminder_id": 3, "contact_id": 5, "message": "Gift", "completed_at": "2026-08-11T09:00:00Z"}
                  ]
                }
                """.trimIndent()
            )
        )

        val result = client.listContactReminderCompletions(5)

        assertTrue(result.isSuccess)
        val completions = result.getOrThrow().completions
        assertEquals(2, completions.size)
        assertEquals("Call Dana", completions[0].message)
        assertEquals(1, completions[0].id)
        assertEquals(3, completions[1].reminderId)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/contacts/5/reminder-completions", request.path)
    }

    @Test
    fun `list contact reminder completions normalizes an empty completions array`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"completions": []}""")
        )

        val result = client.listContactReminderCompletions(5)

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().completions.isEmpty())
    }

    @Test
    fun `list contact reminder completions normalizes an explicit JSON null to an empty list`() =
        runBlocking {
            // The backend's GetCompletionsForContact uses a nil Go slice when a contact has no
            // completions, which gin.H serializes as JSON null, not []. Must not crash (the
            // /CLAUDE.md trap #8 family — a collection field that's absent OR null).
            server.enqueue(
                MockResponse().setResponseCode(200).setBody("""{"completions": null}""")
            )

            val result = client.listContactReminderCompletions(5)

            assertTrue(result.isSuccess)
            assertTrue(result.getOrThrow().completions.isEmpty())
        }

    @Test
    fun `delete reminder completion sends a DELETE and succeeds`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                200
            ).setBody("""{"message":"Reminder completion deleted"}""")
        )

        val result = client.deleteReminderCompletion(7)

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/reminder-completions/7", request.path)
    }

    @Test
    fun `delete reminder completion surfaces a 404 as a failure`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                404
            ).setBody("""{"error":"Reminder completion not found"}""")
        )

        val result = client.deleteReminderCompletion(999)

        assertTrue(result.isFailure)
    }

    @Test
    fun `search parses notes and activities with snippets and resolved_relation`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "query": "mom",
                      "resolved_relation": "parent_of",
                      "contacts": [{"id": 99, "fn": "Should Be Ignored"}],
                      "notes": [
                        {"ID": 1, "content": "called mom", "date": "2026-01-01", "contact_id": 5, "contact_name": "Dana White", "snippet": "called <b>mom</b>"}
                      ],
                      "activities": [
                        {"ID": 2, "title": "Coffee with mom", "date": "2026-01-02", "snippet": "Coffee with <b>mom</b>"}
                      ]
                    }
                    """.trimIndent()
                )
        )

        val result = client.search("mom", limit = 5)

        assertTrue(result.isSuccess)
        val search = result.getOrThrow()
        assertEquals("parent_of", search.resolvedRelation)
        assertEquals(1, search.notes.size)
        assertEquals("Dana White", search.notes[0].contactName)
        assertEquals("called <b>mom</b>", search.notes[0].snippet)
        assertEquals(1, search.activities.size)
        assertEquals("Coffee with mom", search.activities[0].title)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/search?q=mom&limit=5", request.path)
    }

    @Test
    fun `search response's contacts group is reduced to id and matched_on`() = runBlocking {
        // T87: the contact list is the sole authority for contact results; SearchResult keeps
        // only each hit's id and matched_on (#2630), never a renderable contact.
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"query": "ali", "contacts": [{"id": 1, "fn": "Alice"}], "notes": [], "activities": []}"""
                )
        )

        val result = client.search("ali")

        assertTrue(result.isSuccess)
        assertEquals(0, result.getOrThrow().notes.size)
        assertEquals(0, result.getOrThrow().activities.size)
    }

    @Test
    fun `search omits optional params when not provided`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"notes": [], "activities": []}""")
        )

        client.search("al")

        val request = server.takeRequest()
        assertEquals("/api/v1/search?q=al", request.path)
    }

    @Test
    fun `listFieldDefinitions parses the definitions list`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "field_definitions": [
                    {"id": "d1", "label": "Coffee order", "key": "coffee_order", "target": "contact",
                     "type": "string", "projection": "internal-only", "sensitivity": "normal",
                     "created_at": "2026-01-01T00:00:00Z", "updated_at": "2026-01-01T00:00:00Z"}
                  ],
                  "total": 1, "next_cursor": "", "limit": 100
                }
                """.trimIndent()
            )
        )

        val result = client.listFieldDefinitions()

        assertTrue(result.isSuccess)
        val defs = result.getOrThrow().definitions
        assertEquals(1, defs.size)
        assertEquals("Coffee order", defs[0].label)
        assertEquals("string", defs[0].type)

        val request = server.takeRequest()
        assertEquals("/api/v1/field-definitions", request.path)
    }

    @Test
    fun `listFieldDefinitions normalizes an explicit JSON null to an empty list`() = runBlocking {
        // T84: gin.H always emits the key, but a nil Go slice serializes as JSON null, not [] —
        // a different failure mode than /CLAUDE.md trap #8's absent-key one. Both must not crash.
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody(
                    """{"field_definitions": null, "total": 0, "next_cursor": "", "limit": 100}"""
                )
        )

        val result = client.listFieldDefinitions()

        assertTrue(result.isSuccess)
        assertEquals(0, result.getOrThrow().definitions.size)
    }

    @Test
    fun `listFieldDefinitions tolerates the collection key being fully absent`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"total": 0}"""))

        val result = client.listFieldDefinitions()

        assertTrue(result.isSuccess)
        assertEquals(0, result.getOrThrow().definitions.size)
    }

    @Test
    fun `listContactFieldValues parses the values list`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"field_values": [{"id": 1, "field_definition_id": "d1", "entity_id": "u1", "value": "Latte"}]}"""
            )
        )

        val result = client.listContactFieldValues(5)

        assertTrue(result.isSuccess)
        val values = result.getOrThrow().values
        assertEquals(1, values.size)
        assertEquals("Latte", values[0].value)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/contacts/5/field-values", request.path)
    }

    @Test
    fun `a value written via replaceContactFieldValues round-trips through a subsequent read`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"message": "Field values saved successfully", "field_values": [{"id": 1, "field_definition_id": "d1", "entity_id": "u1", "value": "Latte"}]}"""
                )
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"field_values": [{"id": 1, "field_definition_id": "d1", "entity_id": "u1", "value": "Latte"}]}"""
                )
            )

            val writeResult = client.replaceContactFieldValues(
                5,
                com.mycorrhizal.crm.model.network.ContactFieldValuesInput(
                    fieldValues = listOf(
                        com.mycorrhizal.crm.model.network.FieldValueInput(
                            fieldDefinitionId = "d1",
                            value = "Latte"
                        )
                    )
                )
            )
            val readResult = client.listContactFieldValues(5)

            assertTrue(writeResult.isSuccess)
            assertTrue(readResult.isSuccess)
            assertEquals("Latte", readResult.getOrThrow().values.first().value)

            val putRequest = server.takeRequest()
            assertEquals("PUT", putRequest.method)
            assertEquals("/api/v1/contacts/5/field-values", putRequest.path)
            assertTrue(putRequest.body.readUtf8().contains("\"field_definition_id\":\"d1\""))
        }

    @Test
    fun `getFieldDefinition parses the raw response`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {"id": "d1", "label": "Coffee order", "key": "coffee_order", "target": "contact",
                 "type": "string", "projection": "internal-only", "sensitivity": "normal",
                 "created_at": "2026-01-01T00:00:00Z", "updated_at": "2026-01-01T00:00:00Z"}
                """.trimIndent()
            )
        )

        val result = client.getFieldDefinition("d1")

        assertTrue(result.isSuccess)
        assertEquals("Coffee order", result.getOrThrow().label)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/field-definitions/d1", request.path)
    }

    @Test
    fun `createFieldDefinition sends a POST body and unwraps the wrapped response`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(201).setBody(
                """
                {"message": "Field definition created successfully",
                 "field_definition": {"id": "d1", "label": "Coffee order", "key": "coffee_order",
                 "target": "contact", "type": "string", "projection": "internal-only", "sensitivity": "normal"}}
                """.trimIndent()
            )
        )

        val result = client.createFieldDefinition(
            com.mycorrhizal.crm.model.network.FieldDefinitionInput(
                label = "Coffee order",
                key = "coffee_order",
                type = "string"
            )
        )

        assertTrue(result.isSuccess)
        assertEquals("d1", result.getOrThrow().id)
        assertEquals("Coffee order", result.getOrThrow().label)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/field-definitions", request.path)
        assertTrue(request.body.readUtf8().contains("\"key\":\"coffee_order\""))
    }

    @Test
    fun `createFieldDefinition surfaces the duplicate-key conflict`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(409)
                .setBody(
                    """{"error":{"code":"ALREADY_EXISTS","message":"Field definition already exists","details":{"key":"coffee_order"}}}"""
                )
        )

        val result = client.createFieldDefinition(
            com.mycorrhizal.crm.model.network.FieldDefinitionInput(
                label = "Coffee order",
                key = "coffee_order",
                type = "string"
            )
        )

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertTrue(error is ApiError.Client)
        assertEquals(409, (error as ApiError.Client).code)
    }

    @Test
    fun `updateFieldDefinition sends a PUT and parses the raw response`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {"id": "d1", "label": "Coffee order (renamed)", "key": "coffee_order", "target": "contact",
                 "type": "string", "projection": "internal-only", "sensitivity": "normal"}
                """.trimIndent()
            )
        )

        val result = client.updateFieldDefinition(
            "d1",
            com.mycorrhizal.crm.model.network.FieldDefinitionInput(
                label = "Coffee order (renamed)",
                key = "coffee_order",
                type = "string"
            )
        )

        assertTrue(result.isSuccess)
        assertEquals("Coffee order (renamed)", result.getOrThrow().label)
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/v1/field-definitions/d1", request.path)
    }

    @Test
    fun `deleteFieldDefinition sends a DELETE`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                200
            ).setBody("""{"message": "Field definition deleted"}""")
        )

        val result = client.deleteFieldDefinition("d1")

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/field-definitions/d1", request.path)
    }

    @Test
    fun `listFieldDefinitions decodes retired_at and omits it for an older server payload`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {"field_definitions": [
                      {"id": "old", "label": "Old server", "key": "old", "type": "string"},
                      {"id": "gone", "label": "Retired", "key": "gone", "type": "string",
                       "retired_at": "2026-12-01T10:00:00Z"}
                    ]}
                    """.trimIndent()
                )
            )

            val defs = client.listFieldDefinitions(includeRetired = true).getOrThrow().definitions

            assertEquals(null, defs[0].retiredAt)
            assertFalse(defs[0].isRetired)
            assertEquals("2026-12-01T10:00:00Z", defs[1].retiredAt)
            assertTrue(defs[1].isRetired)
            assertEquals(
                "/api/v1/field-definitions?include_retired=true",
                server.takeRequest().path
            )
        }

    @Test
    fun `listFieldDefinitions never sends include_retired unless asked`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"field_definitions": []}"""))

        client.listFieldDefinitions(limit = 50)

        assertEquals("/api/v1/field-definitions?limit=50", server.takeRequest().path)
    }

    @Test
    fun `restoreFieldDefinition POSTs and unwraps the restored definition`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"message": "Field definition restored",
                    "field_definition": {"id": "d1", "label": "Back", "key": "back", "type": "string"}}"""
            )
        )

        val result = client.restoreFieldDefinition("d1")

        assertEquals("Back", result.getOrThrow().label)
        assertEquals(null, result.getOrThrow().retiredAt)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/field-definitions/d1/restore", request.path)
    }

    @Test
    fun `purgeFieldDefinition DELETEs the purge route with the encoded confirm key`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .setBody("""{"message": "Field definition purged", "values_deleted": 3}""")
            )

            val result = client.purgeFieldDefinition("d1", "coffee order&x")

            assertTrue(result.isSuccess)
            val request = server.takeRequest()
            assertEquals("DELETE", request.method)
            assertEquals(
                "/api/v1/field-definitions/d1/purge?confirm=coffee%20order%26x",
                request.path
            )
        }

    @Test
    fun `purgeFieldDefinition surfaces an active-definition conflict`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(409).setBody(
                """{"error": "conflict", "code": "CONFLICT",
                    "reason": {"code": "contact_field_definition_not_retired"}}"""
            )
        )

        val result = client.purgeFieldDefinition("d1", "k")

        assertTrue(result.exceptionOrNull() is ApiError.Client)
    }

    private fun migrationInput() = com.mycorrhizal.crm.model.network.FieldDefinitionMigrationInput(
        newDefinition = com.mycorrhizal.crm.model.network.FieldDefinitionInput(
            label = "Size",
            key = "size_v2",
            type = "number"
        ),
        mapping = mapOf("small" to 1.0, "true" to true)
    )

    @Test
    fun `previewFieldDefinitionMigration POSTs the input and decodes counts and samples only`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"migration_preview": {"total_values": 5, "migrated": 3, "dropped": 2,
                        "drop_reasons": {"invalid_value": 2},
                        "sample_migrated_entity_ids": ["a", "b"],
                        "sample_dropped_entity_ids": ["c"]}}"""
                )
            )

            val result = client.previewFieldDefinitionMigration("d1", migrationInput())

            val preview = result.getOrThrow()
            assertEquals(5, preview.totalValues)
            assertEquals(3, preview.migrated)
            assertEquals(2, preview.dropped)
            assertEquals(mapOf("invalid_value" to 2), preview.dropReasons)
            assertEquals(listOf("a", "b"), preview.sampleMigratedEntityIds)
            assertEquals(listOf("c"), preview.sampleDroppedEntityIds)
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/v1/field-definitions/d1/migrate/preview", request.path)
            val body = request.body.readUtf8()
            assertTrue(body, body.contains("\"new_definition\""))
            assertTrue(body, body.contains("\"key\":\"size_v2\""))
            assertTrue(body, body.contains("\"mapping\":{\"small\":1.0,\"true\":true}"))
        }

    @Test
    fun `previewFieldDefinitionMigration tolerates absent counts and sample lists`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"migration_preview": {}}"""))

        val preview = client.previewFieldDefinitionMigration("d1", migrationInput()).getOrThrow()

        assertEquals(0, preview.totalValues)
        assertNull(preview.sampleDroppedEntityIds)
    }

    @Test
    fun `migrateFieldDefinitionValues POSTs to migrate and unwraps the 201 result`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(201).setBody(
                """{"migration": {"new_definition": {"id": "n1", "key": "size_v2", "type": "number"},
                    "migrated": 4, "dropped": 1, "drop_reasons": {"invalid_value": 1}}}"""
            )
        )

        val result = client.migrateFieldDefinitionValues("d1", migrationInput()).getOrThrow()

        assertEquals("n1", result.newDefinition?.id)
        assertEquals(4, result.migrated)
        assertEquals(1, result.dropped)
        assertEquals("/api/v1/field-definitions/d1/migrate", server.takeRequest().path)
    }

    @Test
    fun `migrateFieldDefinitionValues surfaces a key conflict`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(409).setBody(
                """{"error": "conflict", "code": "CONFLICT",
                    "reason_code": "contact_field_definition_already_exists", "reason_params": {}}"""
            )
        )

        val error = client.migrateFieldDefinitionValues("d1", migrationInput()).exceptionOrNull()

        assertEquals(
            "contact_field_definition_already_exists",
            (error as ApiError.Client).reason?.code
        )
    }

    @Test
    fun `reorderFieldDefinitions sends a PUT of the full order and parses the response`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                {"field_definitions": [
                  {"id": "b", "label": "Telegram", "key": "telegram", "target": "contact",
                   "type": "string", "projection": "internal-only", "sensitivity": "normal", "position": 0},
                  {"id": "a", "label": "Signal", "key": "signal", "target": "contact",
                   "type": "string", "projection": "internal-only", "sensitivity": "normal", "position": 1}
                ]}
                    """.trimIndent()
                )
            )

            val result = client.reorderFieldDefinitions(listOf("b", "a"))

            assertTrue(result.isSuccess)
            assertEquals(listOf("b", "a"), result.getOrThrow().definitions.map { it.id })
            assertEquals(0, result.getOrThrow().definitions.first().position)
            val request = server.takeRequest()
            assertEquals("PUT", request.method)
            assertEquals("/api/v1/field-definitions/reorder", request.path)
            assertTrue(request.body.readUtf8().contains("\"order\":[\"b\",\"a\"]"))
        }

    @Test
    fun `update relationship edge sends a PUT and parses the raw edge`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"id": "e1", "source_id": "u1", "target_id": "u2", "type": "spouse_of", "sensitivity": "private"}"""
                )
        )

        val result = client.updateRelationshipEdge(
            "e1",
            com.mycorrhizal.crm.model.network.RelationshipEdgeInput(
                sourceId = "u1",
                targetId = "u2",
                type = "spouse_of",
                sensitivity = "private"
            )
        )

        assertTrue(result.isSuccess)
        assertEquals("spouse_of", result.getOrThrow().type)
        assertEquals("private", result.getOrThrow().sensitivity)

        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/v1/relationship-edges/e1", request.path)
    }

    // --- M24: contact-level actions (delete/archive/unarchive/export) ---

    @Test
    fun `delete contact sends a DELETE to the contact route`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"message":"deleted"}"""))

        val result = client.deleteContact(5)

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/contacts/5", request.path)
    }

    @Test
    fun `delete contact failure maps to the backend error`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                404
            ).setBody("""{"error":{"code":"not_found","message":"Contact not found"}}""")
        )

        val result = client.deleteContact(5)

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertTrue(error is ApiError.Client)
        assertEquals(404, (error as ApiError.Client).code)
    }

    @Test
    fun `archive contact posts to the archive route`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id":5,"archived":true,"firstname":"Dana","lastname":"White"}""")
        )

        val result = client.archiveContact(5)

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/contacts/5/archive", request.path)
    }

    @Test
    fun `unarchive contact posts to the unarchive route`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id":5,"archived":false,"firstname":"Dana","lastname":"White"}""")
        )

        val result = client.unarchiveContact(5)

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/contacts/5/unarchive", request.path)
    }

    // --- Issue #212: favorite/unfavorite (web #173) ---

    @Test
    fun `favorite contact posts to the favorite route`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"ID":5,"is_favorite":true,"firstname":"Dana","lastname":"White"}""")
        )

        val result = client.favoriteContact(5)

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/contacts/5/favorite", request.path)
    }

    @Test
    fun `unfavorite contact posts to the unfavorite route`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"ID":5,"is_favorite":false,"firstname":"Dana","lastname":"White"}""")
        )

        val result = client.unfavoriteContact(5)

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/contacts/5/unfavorite", request.path)
    }

    @Test
    fun `favorite contact failure maps to the backend error`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                404
            ).setBody("""{"error":{"code":"not_found","message":"Contact not found"}}""")
        )

        val result = client.favoriteContact(999)

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertTrue(error is ApiError.Client)
        assertEquals(404, (error as ApiError.Client).code)
    }

    // --- Issue #1798: target closeness (ADR 0023 amendment) ---

    @Test
    fun `set target closeness puts the tier and parses the offer`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "contact_id": 5,
                      "target_closeness": "close",
                      "default_interval_days": 30,
                      "cadence_policy_offer": {"entity_id": "u5", "target_interval_days": 30}
                    }
                    """.trimIndent()
                )
        )

        val result = client.setTargetCloseness(5, "close")

        assertTrue("expected success, got $result", result.isSuccess)
        val response = result.getOrThrow()
        assertEquals(5, response.contactId)
        assertEquals("close", response.targetCloseness)
        assertEquals(30, response.defaultIntervalDays)
        assertEquals("u5", response.cadencePolicyOffer?.entityId)
        assertEquals(30, response.cadencePolicyOffer?.targetIntervalDays)

        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/v1/contacts/5/target-closeness", request.path)
        // Toggle-shaped like favorite: exempt from If-Match, so no stale-write header.
        assertNull(request.getHeader("If-Match"))
        assertTrue(request.body.readUtf8().contains("\"tier\":\"close\""))
    }

    @Test
    fun `clear target closeness deletes and parses the all-null response`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"contact_id":5,"target_closeness":null,"default_interval_days":null,"cadence_policy_offer":null}"""
                )
        )

        val result = client.clearTargetCloseness(5)

        assertTrue("expected success, got $result", result.isSuccess)
        val response = result.getOrThrow()
        assertEquals(5, response.contactId)
        assertNull(response.targetCloseness)
        assertNull(response.defaultIntervalDays)
        assertNull(response.cadencePolicyOffer)

        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/contacts/5/target-closeness", request.path)
        assertNull(request.getHeader("If-Match"))
    }

    @Test
    fun `set target closeness failure maps to the backend error`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setBody("""{"error":{"code":"validation_failed","message":"Invalid tier"}}""")
        )

        val result = client.setTargetCloseness(5, "acquaintance")

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertTrue(error is ApiError.Client)
        assertEquals(400, (error as ApiError.Client).code)
        assertEquals("Invalid tier", error.body)
    }

    @Test
    fun `export single contact vcard 4 returns the raw file bytes`() = runBlocking {
        val vcf = "BEGIN:VCARD\r\nVERSION:4.0\r\nFN:Dana White\r\nUID:u1\r\nEND:VCARD\r\n"
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/vcard; charset=utf-8")
                .setBody(vcf)
        )

        val result = client.exportContactVcf("u1")

        assertTrue(result.isSuccess)
        assertEquals(vcf.toByteArray().contentToString(), result.getOrThrow().contentToString())
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/export/vcf?vcard_uid=u1", request.path)
    }

    @Test
    fun `export single contact vcard 3 adds the version param`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/vcard; charset=utf-8")
                .setBody("BEGIN:VCARD\r\nVERSION:3.0\r\nEND:VCARD\r\n")
        )

        val result = client.exportContactVcf("u1", version = 3)

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("/api/v1/export/vcf?vcard_uid=u1&version=3", request.path)
    }

    // Issue #3358: per-contact Markdown export.
    @Test
    fun `exportContactMarkdown returns the verbatim body and the server filename`() = runBlocking {
        val body = "# Dana White\n\n## Emails\n\n- dana@example.com\n"
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/markdown; charset=utf-8")
                .setHeader(
                    "Content-Disposition",
                    "attachment; filename=\"Dana White.md\"; filename*=UTF-8''Dana%20White.md"
                )
                .setBody(body)
        )

        val result = client.exportContactMarkdown(5)

        assertTrue(result.isSuccess)
        val document = result.getOrThrow()
        assertEquals("Dana White.md", document.filename)
        assertEquals(body.toByteArray().contentToString(), document.bytes.contentToString())
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        // Default scope: no include_sensitive flag, same as the single-contact vCard export.
        assertEquals("/api/v1/contacts/5/export.md", request.path)
    }

    @Test
    fun `exportContactMarkdown sends include_sensitive only when asked`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("# X\n"))

        client.exportContactMarkdown(5, includeSensitive = true)

        assertEquals(
            "/api/v1/contacts/5/export.md?include_sensitive=true",
            server.takeRequest().path
        )
    }

    @Test
    fun `exportContactMarkdown falls back to a default filename without a header`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("# X\n"))

        val result = client.exportContactMarkdown(5)

        assertEquals("contact.md", result.getOrThrow().filename)
    }

    @Test
    fun `exportContactMarkdown not found is a client failure with no document`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(404)
                .setBody("""{"error":{"code":"not_found","message":"contact not found"}}""")
        )

        val result = client.exportContactMarkdown(999)

        assertTrue(result.isFailure)
        assertEquals(404, (result.exceptionOrNull() as ApiError.Client).code)
    }

    @Test
    fun `exportContactMarkdown rejects an empty body`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200))

        val result = client.exportContactMarkdown(5)

        assertTrue(result.exceptionOrNull() is ApiError.Parse)
    }

    @Test
    fun `export failure parses the JSON error instead of returning bytes`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                400
            ).setBody("""{"error":{"code":"validation","message":"bad request"}}""")
        )

        val result = client.exportContactVcf("missing")

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertTrue(error is ApiError.Client)
        assertEquals(400, (error as ApiError.Client).code)
    }

    // M9 item 4: confirmVcfImport had zero callers/tests before this ticket wired a VCF import
    // screen to it — same request/response shape as the (also-untested) CSV confirmImport.
    @Test
    fun `confirmVcfImport posts to the vcf confirm path and parses the result`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"total_processed": 3, "created": 2, "updated": 1, "skipped": 0, "errors": []}"""
                )
        )

        val result = client.confirmVcfImport(
            com.mycorrhizal.crm.model.network.ImportConfirmRequest(
                sessionId = "session-1",
                actions = listOf(
                    com.mycorrhizal.crm.model.network.RowImportAction(rowIndex = 0, action = "add"),
                    com.mycorrhizal.crm.model.network.RowImportAction(
                        rowIndex = 1,
                        action = "update"
                    )
                )
            )
        )

        assertTrue(result.isSuccess)
        assertEquals(2, result.getOrThrow().created)
        assertEquals(1, result.getOrThrow().updated)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/contacts/import/vcf/confirm", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("session-1"))
        assertTrue(body.contains("\"action\":\"update\""))
    }

    // Issue #2664/#2734: POST /contacts/import/cancel {session_id} answers {"status":"cancelled"}.
    @Test
    fun `cancelImportSession posts the session id to the cancel path`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"cancelled"}"""))

        val result = client.cancelImportSession("session-9")

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/contacts/import/cancel", request.path)
        assertEquals("""{"session_id":"session-9"}""", request.body.readUtf8())
    }

    @Test
    fun `cancelImportSession reports a failure as a failed result and does not throw`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(404).setBody("""{"error":{"message":"nf"}}""")
            )

            assertTrue(client.cancelImportSession("session-9").isFailure)
        }

    // Issues #2186/#2187: confirm carries row_edits; the result carries the per-row issues.
    @Test
    fun `confirmVcfImport sends row_edits and parses the itemized issues`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"total_processed": 2, "created": 1, "updated": 0, "skipped": 1, "errors": [],
                    "issues": [{"row": 2, "name": "Erin", "email": "e@x.io", "phone": "",
                    "status": "skipped", "reason": "Invalid email"}]}"""
                )
        )

        val result = client.confirmVcfImport(
            com.mycorrhizal.crm.model.network.ImportConfirmRequest(
                sessionId = "session-1",
                actions = listOf(
                    com.mycorrhizal.crm.model.network.RowImportAction(rowIndex = 1, action = "add")
                ),
                rowEdits = listOf(
                    com.mycorrhizal.crm.model.network.ImportRowEdit(rowIndex = 1, email = "")
                )
            )
        )

        val issue = result.getOrThrow().issues.single()
        assertEquals(2, issue.row)
        assertEquals("skipped", issue.status)
        assertEquals("Invalid email", issue.reason)
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body, body.contains("\"row_edits\":[{\"row_index\":1,\"email\":\"\"}]"))
    }

    // Issue #4427: a value the merge could not carry; the import history has it without the value.
    @Test
    fun `an issue's field and value are parsed, and are blank when the server omits them`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"issues": [{"row": 1, "status": "warning", "concept": "not_carried",
                    "field": "pronouns", "value": "she/her", "reason": "x"},
                    {"row": 2, "status": "warning", "concept": "not_carried",
                    "field": "calendars", "reason": "x"},
                    {"row": 3, "status": "warning", "concept": "birthday", "reason": "x"}]}"""
                )
            )

            val issues = client.confirmVcfImport(
                com.mycorrhizal.crm.model.network.ImportConfirmRequest(
                    sessionId = "session-1",
                    actions = emptyList()
                )
            ).getOrThrow().issues

            assertEquals(
                listOf(
                    Triple("not_carried", "pronouns", "she/her"),
                    Triple("not_carried", "calendars", ""),
                    Triple("birthday", "", "")
                ),
                issues.map { Triple(it.concept, it.field, it.value) }
            )
        }

    // Issue #514/#2523: the VCF preview carries per-row custom_field_candidates; confirm sends
    // the user's decisions back as field_mappings with the backend's snake_case keys.
    @Test
    fun `uploadVcfImport parses custom_field_candidates and tolerates their absence`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"session_id":"s-1","total_rows":2,"rows":[
                {"row_index":0,"suggested_action":"add","custom_field_candidates":[
                  {"name":"x-favorite-color","value":"green"},
                  {"name":"x-shirt","value":"M","matched_definition_id":"def-9",
                   "matched_definition_label":"Shirt size"}]},
                {"row_index":1,"suggested_action":"add"}]}"""
                )
            )

            val preview = client.uploadVcfImport("BEGIN:VCARD".toByteArray(), "c.vcf").getOrThrow()

            val candidates = preview.rows[0].customFieldCandidates!!
            assertEquals("x-favorite-color", candidates[0].name)
            assertEquals("green", candidates[0].value)
            assertNull(candidates[0].matchedDefinitionId)
            assertEquals("def-9", candidates[1].matchedDefinitionId)
            assertEquals("Shirt size", candidates[1].matchedDefinitionLabel)
            assertNull(preview.rows[1].customFieldCandidates)
        }

    @Test
    fun `confirmVcfImport sends field_mappings with the backend keys and omits them when absent`() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"created":1}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"created":1}"""))

            client.confirmVcfImport(
                com.mycorrhizal.crm.model.network.ImportConfirmRequest(
                    sessionId = "s-1",
                    actions = emptyList(),
                    fieldMappings = listOf(
                        com.mycorrhizal.crm.model.network.ImportFieldMapping(
                            propertyName = "x-a",
                            action = "map",
                            fieldDefinitionId = "def-1"
                        ),
                        com.mycorrhizal.crm.model.network.ImportFieldMapping(
                            propertyName = "x-b",
                            action = "create",
                            label = "B",
                            type = "date"
                        ),
                        com.mycorrhizal.crm.model.network.ImportFieldMapping(
                            propertyName = "x-c",
                            action = "ignore"
                        )
                    )
                )
            )
            client.confirmVcfImport(
                com.mycorrhizal.crm.model.network.ImportConfirmRequest(
                    sessionId = "s-1",
                    actions = emptyList()
                )
            )

            val with = server.takeRequest().body.readUtf8()
            assertTrue(
                with,
                with.contains(
                    "\"field_mappings\":[{\"property_name\":\"x-a\",\"action\":\"map\"," +
                        "\"field_definition_id\":\"def-1\"},{\"property_name\":\"x-b\"," +
                        "\"action\":\"create\",\"label\":\"B\",\"type\":\"date\"}," +
                        "{\"property_name\":\"x-c\",\"action\":\"ignore\"}]"
                )
            )
            assertFalse(server.takeRequest().body.readUtf8().contains("field_mappings"))
        }

    @Test
    fun `an import result without issues parses to an empty list`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody(
                    """{"total_processed": 1, "created": 1, "updated": 0, "skipped": 0, "errors": []}"""
                )
        )
        val result = client.confirmVcfImport(
            com.mycorrhizal.crm.model.network.ImportConfirmRequest("s", emptyList())
        )
        assertEquals(
            emptyList<com.mycorrhizal.crm.model.network.ImportRowIssue>(),
            result.getOrThrow().issues
        )
    }

    // Issue #834: previewCsvImport was previously mistyped to take an
    // ImportConfirmRequest ({session_id, actions}) — the backend's
    // /contacts/import/preview route validates {session_id, mappings} and
    // would have 400'd on the very first real call. Pins the corrected
    // ImportPreviewRequest shape.
    @Test
    fun `previewCsvImport posts session id and column mappings to the preview path`() =
        runBlocking {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """{"session_id": "session-1", "rows": [{"row_index": 0, "suggested_action": "add"}],
                        "total_rows": 1, "valid_rows": 1, "duplicate_count": 0, "error_count": 0}"""
                    )
            )

            val result = client.previewCsvImport(
                com.mycorrhizal.crm.model.network.ImportPreviewRequest(
                    sessionId = "session-1",
                    mappings = listOf(
                        com.mycorrhizal.crm.model.network.ColumnMapping(
                            csvColumn = "Name",
                            contactField = "firstname",
                            group = 0
                        )
                    )
                )
            )

            assertTrue(result.isSuccess)
            assertEquals("session-1", result.getOrThrow().sessionId)
            assertEquals(1, result.getOrThrow().rows.size)

            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/v1/contacts/import/preview", request.path)
            val body = request.body.readUtf8()
            assertTrue(body.contains("\"session_id\":\"session-1\""))
            assertTrue(body.contains("\"mappings\""))
            assertTrue(body.contains("\"csv_column\":\"Name\""))
            assertTrue(body.contains("\"contact_field\":\"firstname\""))
            assertFalse(body.contains("\"actions\""))
        }

    // Issue #834 (web parity, issue #651): GET /contacts/import/history existed with zero
    // Android caller before this ticket wired an import-history screen to it.
    @Test
    fun `getImportHistory gets the history path and parses the run list newest first`() =
        runBlocking {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """[
                        {"id": 2, "format": "csv", "total_processed": 4, "created": 3, "updated": 1, "skipped": 0, "error_count": 0, "created_at": "2026-09-20T12:00:00Z"},
                        {"id": 1, "format": "vcf", "total_processed": 3, "created": 1, "updated": 0, "skipped": 2, "error_count": 1, "created_at": "2026-09-19T12:00:00Z"}
                    ]"""
                    )
            )

            val result = client.getImportHistory()

            assertTrue(result.isSuccess)
            val runs = result.getOrThrow()
            assertEquals(2, runs.size)
            assertEquals(2L, runs[0].id)
            assertEquals("csv", runs[0].format)
            assertEquals(3, runs[0].created)
            assertEquals(1, runs[1].errorCount)

            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/api/v1/contacts/import/history", request.path)
        }

    @Test
    fun `getImportHistory parses an empty history as an empty list`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))

        val result = client.getImportHistory()

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().isEmpty())
    }

    // Issue #2464/#2210: issue_count on the list, and the per-run detail endpoint.
    @Test
    fun `getImportHistory parses issue_count and defaults it for older payloads`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """[{"id": 2, "format": "csv", "issue_count": 3}, {"id": 1, "format": "vcf"}]"""
            )
        )

        val runs = client.getImportHistory().getOrThrow()

        assertEquals(3, runs[0].issueCount)
        assertEquals(0, runs[1].issueCount)
    }

    @Test
    fun `getImportRun gets the run by id and parses its issues`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id": 7, "format": "csv", "total_processed": 4, "created": 3, "updated": 0, "skipped": 1, "error_count": 0, "issue_count": 1, "created_at": "2026-09-20T12:00:00Z",
                "issues": [{"row": 2, "name": "Erin", "email": "", "phone": "", "status": "skipped", "reason": "Invalid email"}]}"""
            )
        )

        val result = client.getImportRun(7)

        assertTrue(result.isSuccess)
        val run = result.getOrThrow()
        assertEquals(7L, run.id)
        assertEquals(1, run.issueCount)
        assertEquals(1, run.issues.size)
        assertEquals("Invalid email", run.issues[0].reason)
        assertEquals("skipped", run.issues[0].status)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/contacts/import/history/7", request.path)
    }

    @Test
    fun `getImportRun treats missing issues as empty`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"id": 7, "format": "csv"}""")
        )

        assertTrue(client.getImportRun(7).getOrThrow().issues.isEmpty())
    }

    @Test
    fun `getImportRun surfaces a 404 as a failure`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(404).setBody("""{"error": "Import run not found"}""")
        )

        assertTrue(client.getImportRun(99).isFailure)
    }

    @Test
    fun `the source-import status result parses per-row issues`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"session_id": "s", "phase": "done", "result": {"created": 1, "skipped": 1,
                "issues": [{"row": 3, "name": "Ada", "email": "", "phone": "", "status": "skipped", "reason": "dup"}]}}"""
            )
        )

        val issues = client.getMeerkatImportStatus("s").getOrThrow().result?.issues

        assertEquals(1, issues?.size)
        assertEquals("dup", issues?.first()?.reason)
    }

    // --- M12: cadence policies (5 new client methods) ---

    @Test
    fun `list cadence policies sends the entity_id filter and parses the wrapped list`() =
        runBlocking {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """{"cadence_policies": [
                        {"id": "p1", "entity_id": "u1", "target_interval_days": 30,
                         "qualifying_types": ["call"], "health": {"has_qualifying_interaction": true, "overdue_by": 2}}
                    ], "total": 1, "next_cursor": "", "limit": 25}"""
                    )
            )

            val result = client.listCadencePolicies("u1")

            assertTrue(result.isSuccess)
            val page = result.getOrThrow()
            assertEquals(1, page.cadencePolicies.size)
            assertEquals(30, page.cadencePolicies[0].targetIntervalDays)
            assertEquals(listOf("call"), page.cadencePolicies[0].qualifyingTypes)
            assertEquals(2, page.cadencePolicies[0].health?.overdueBy)

            val request = server.takeRequest()
            assertEquals("/api/v1/cadence-policies?entity_id=u1", request.path)
        }

    @Test
    fun `list cadence policies normalizes an absent policy array to empty`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                200
            ).setBody("""{"total": 0, "next_cursor": "", "limit": 25}""")
        )

        val result = client.listCadencePolicies("u1")

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().cadencePolicies.isEmpty())
    }

    @Test
    fun `get cadence policy parses the raw policy with health`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"id": "p1", "entity_id": "u1", "target_interval_days": 30,
                        "health": {"has_qualifying_interaction": false, "overdue_by": 0}}"""
                )
        )

        val result = client.getCadencePolicy("p1")

        assertTrue(result.isSuccess)
        assertEquals("p1", result.getOrThrow().id)
        assertTrue(result.getOrThrow().qualifyingTypes.isEmpty())
        assertTrue(result.getOrThrow().health?.hasQualifyingInteraction == false)

        val request = server.takeRequest()
        assertEquals("/api/v1/cadence-policies/p1", request.path)
    }

    @Test
    fun `create cadence policy posts the input and unwraps the created policy`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(201)
                .setBody(
                    """{"message": "Cadence policy created", "cadence_policy":
                        {"id": "p1", "entity_id": "u1", "target_interval_days": 14, "qualifying_types": []}}"""
                )
        )

        val result = client.createCadencePolicy(
            com.mycorrhizal.crm.model.network.CadencePolicyInput(
                entityId = "u1",
                targetIntervalDays = 14
            )
        )

        assertTrue(result.isSuccess)
        assertEquals("p1", result.getOrThrow().id)
        assertEquals(14, result.getOrThrow().targetIntervalDays)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/cadence-policies", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"entity_id\":\"u1\""))
        assertTrue(body.contains("\"target_interval_days\":14"))
        // An empty selection is sent as an empty array, never defaulted away.
        assertTrue(body.contains("\"qualifying_types\":[]"))
    }

    @Test
    fun `update cadence policy sends a PUT and parses the raw policy`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"id": "p1", "entity_id": "u1", "target_interval_days": 90,
                        "qualifying_types": ["visit"], "health": {"has_qualifying_interaction": true, "overdue_by": 0}}"""
                )
        )

        val result = client.updateCadencePolicy(
            "p1",
            com.mycorrhizal.crm.model.network.CadencePolicyInput(
                entityId = "u1",
                targetIntervalDays = 90,
                qualifyingTypes = listOf("visit")
            )
        )

        assertTrue(result.isSuccess)
        assertEquals(90, result.getOrThrow().targetIntervalDays)
        assertEquals(listOf("visit"), result.getOrThrow().qualifyingTypes)

        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/v1/cadence-policies/p1", request.path)
        assertTrue(request.body.readUtf8().contains("\"qualifying_types\":[\"visit\"]"))
    }

    @Test
    fun `delete cadence policy sends a DELETE to the policy route`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"message": "Cadence policy deleted"}""")
        )

        val result = client.deleteCadencePolicy("p1")

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/cadence-policies/p1", request.path)
    }

    // --- M15: contact sharing (7 new client methods) ---

    @Test
    fun `list incoming contact shares parses the cursor page with usernames`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "contact_shares": [
                        {"id": "s1", "from_user_id": 7, "to_user_id": 1, "contact_display_name": "Dana White", "status": "pending"},
                        {"id": "s2", "from_user_id": 7, "to_user_id": 1, "contact_display_name": "Riley Stone", "status": "declined", "responded_at": "2026-08-01T10:00:00Z"}
                      ],
                      "usernames": {"7": "dana"},
                      "total": 2,
                      "next_cursor": "cursor-2",
                      "limit": 25
                    }
                    """.trimIndent()
                )
        )

        val result = client.listIncomingContactShares()

        assertTrue(result.isSuccess)
        val page = result.getOrThrow()
        assertEquals(2, page.contactShares.size)
        assertEquals("s1", page.contactShares[0].id)
        assertEquals(7, page.contactShares[0].fromUserId)
        assertEquals("Dana White", page.contactShares[0].contactDisplayName)
        assertEquals("pending", page.contactShares[0].status)
        assertEquals("dana", page.usernames["7"])
        assertEquals("cursor-2", page.nextCursor)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/contact-shares/incoming", request.path)
    }

    @Test
    fun `list incoming contact shares sends cursor and limit query parameters`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                200
            ).setBody(
                """{"contact_shares":[],"usernames":{},"total":0,"next_cursor":"","limit":25}"""
            )
        )

        client.listIncomingContactShares(cursor = "c1", limit = 10)

        val request = server.takeRequest()
        assertEquals("/api/v1/contact-shares/incoming?cursor=c1&limit=10", request.path)
    }

    @Test
    fun `list outgoing contact shares parses the cursor page`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "contact_shares": [
                        {"id": "s3", "from_user_id": 1, "to_user_id": 9, "contact_display_name": "Casey Tran", "status": "accepted", "responded_at": "2026-08-02T09:00:00Z"}
                      ],
                      "usernames": {"9": "casey"},
                      "total": 1,
                      "next_cursor": "",
                      "limit": 25
                    }
                    """.trimIndent()
                )
        )

        val result = client.listOutgoingContactShares()

        assertTrue(result.isSuccess)
        val page = result.getOrThrow()
        assertEquals(1, page.contactShares.size)
        assertEquals("s3", page.contactShares[0].id)
        assertEquals(9, page.contactShares[0].toUserId)
        assertEquals("accepted", page.contactShares[0].status)
        assertEquals("casey", page.usernames["9"])

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/contact-shares/outgoing", request.path)
    }

    @Test
    fun `create contact share posts the input and unwraps the created share`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"message": "Share created", "contact_share":
                        {"id": "s1", "from_user_id": 1, "to_user_id": 9, "contact_display_name": "Casey Tran", "status": "pending"}}"""
                )
        )

        val result = client.createContactShare(
            com.mycorrhizal.crm.model.network.ContactShareInput(
                toUserId = 9,
                vcardUid = "uid-1",
                sections = listOf("emails", "phones"),
                includeSensitive = true
            )
        )

        assertTrue(result.isSuccess)
        assertEquals("s1", result.getOrThrow().id)
        assertEquals("Casey Tran", result.getOrThrow().contactDisplayName)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/contact-shares", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"to_user_id\":9"))
        assertTrue(body.contains("\"vcard_uid\":\"uid-1\""))
        assertTrue(body.contains("\"include_sensitive\":true"))
    }

    @Test
    fun `accept contact share posts to the accept route and parses the preview`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"session_id": "import-1", "rows": [
                        {"row_index": 0, "parsed_contact": {"firstname": "Dana", "lastname": "White"},
                         "duplicate_match": {"existing_contact_id": 3, "existing_firstname": "Dana", "existing_lastname": "White", "match_reason": "name"},
                         "suggested_action": "update"}],
                        "total_rows": 1, "valid_rows": 1, "duplicate_count": 1, "error_count": 0}"""
                )
        )

        val result = client.acceptContactShare("s1")

        assertTrue(result.isSuccess)
        val preview = result.getOrThrow()
        assertEquals("import-1", preview.sessionId)
        assertEquals(1, preview.rows.size)
        assertEquals("update", preview.rows[0].suggestedAction)
        assertEquals(3L, preview.rows[0].duplicateMatch?.existingContactId)
        assertEquals("name", preview.rows[0].duplicateMatch?.matchReason)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/contact-shares/s1/accept", request.path)
    }

    @Test
    fun `confirm contact share posts the session and per-row actions to the confirm route`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(
                    200
                ).setBody(
                    """{"total_processed": 1, "created": 1, "updated": 0, "skipped": 0, "errors": []}"""
                )
            )

            val result = client.confirmContactShare(
                "s1",
                com.mycorrhizal.crm.model.network.ImportConfirmRequest(
                    sessionId = "import-1",
                    actions = listOf(
                        com.mycorrhizal.crm.model.network.RowImportAction(
                            rowIndex = 0,
                            action = "update"
                        )
                    )
                )
            )

            assertTrue(result.isSuccess)
            assertEquals(1, result.getOrThrow().created)

            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/v1/contact-shares/s1/confirm", request.path)
            val body = request.body.readUtf8()
            assertTrue(body.contains("import-1"))
            assertTrue(body.contains("\"action\":\"update\""))
        }

    @Test
    fun `decline contact share posts to the decline route`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"message": "Share declined"}""")
        )

        val result = client.declineContactShare("s1")

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/contact-shares/s1/decline", request.path)
    }

    @Test
    fun `get user directory parses the users list`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"users": [{"id": 9, "username": "casey"}, {"id": 7, "username": "dana"}]}"""
                )
        )

        val result = client.getUserDirectory()

        assertTrue(result.isSuccess)
        val users = result.getOrThrow()
        assertEquals(2, users.size)
        assertEquals(9, users[0].id)
        assertEquals("casey", users[0].username)
        assertEquals("dana", users[1].username)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/users/directory", request.path)
    }

    // Issues #2787 / #2658: SHARE_DIRECTORY_MODE=search takes the typed username prefix as `q`.
    @Test
    fun `get user directory sends the trimmed query as q`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"users": []}"""))

        val result = client.getUserDirectory("  ali&x=1 ")

        assertTrue(result.isSuccess)
        assertEquals("/api/v1/users/directory?q=ali%26x%3D1", server.takeRequest().path)
    }

    // An older server never reads `q`, and an empty query adds no parameter at all.
    @Test
    fun `get user directory sends no q for a blank query`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"users": []}"""))

        client.getUserDirectory("   ")

        assertEquals("/api/v1/users/directory", server.takeRequest().path)
    }

    // --- M25: settings surfaces (profile prefs, webhooks, notification channels) ---

    @Test
    fun `update language sends a PATCH to the language route with the body`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                200
            ).setBody("""{"message": "Language updated successfully", "language": "de"}""")
        )

        val result = client.updateLanguage("de")

        assertTrue(result.isSuccess)
        assertEquals("Language updated successfully", result.getOrThrow().message)
        val request = server.takeRequest()
        assertEquals("PATCH", request.method)
        assertEquals("/api/v1/users/language", request.path)
        assertTrue(request.body.readUtf8().contains("\"language\":\"de\""))
    }

    @Test
    fun `update date format sends a PATCH to the date-format route with the body`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                200
            ).setBody("""{"message": "Date format updated successfully", "date_format": "us"}""")
        )

        val result = client.updateDateFormat("us")

        assertTrue(result.isSuccess)
        assertEquals("Date format updated successfully", result.getOrThrow().message)
        val request = server.takeRequest()
        assertEquals("PATCH", request.method)
        assertEquals("/api/v1/users/date-format", request.path)
        assertTrue(request.body.readUtf8().contains("\"date_format\":\"us\""))
    }

    @Test
    fun `update time format sends a PATCH to the time-format route with the body`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"message":"Time format updated successfully","time_format":"24h"}""")
        )

        val result = client.updateTimeFormat("24h")

        assertEquals("Time format updated successfully", result.getOrThrow().message)
        val request = server.takeRequest()
        assertEquals("PATCH", request.method)
        assertEquals("/api/v1/users/time-format", request.path)
        assertEquals("""{"time_format":"24h"}""", request.body.readUtf8())
    }

    // --- T90 / issue #831: Mark as Me / Unmark as Me (Android parity) ---

    @Test
    fun `update self contact sends a PATCH to the self-contact route with the vcard uid`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .setBody(
                        """{"message": "Self contact updated", "self_contact_vcard_uid": "uid-1"}"""
                    )
            )

            val result = client.updateSelfContact("uid-1")

            assertTrue(result.isSuccess)
            assertEquals("Self contact updated", result.getOrThrow().message)
            val request = server.takeRequest()
            assertEquals("PATCH", request.method)
            assertEquals("/api/v1/users/me/self-contact", request.path)
            assertTrue(request.body.readUtf8().contains("\"vcard_uid\":\"uid-1\""))
        }

    @Test
    fun `update self contact with null omits vcard_uid so the server clears the pointer`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .setBody(
                        """{"message": "Self contact cleared", "self_contact_vcard_uid": null}"""
                    )
            )

            val result = client.updateSelfContact(null)

            assertTrue(result.isSuccess)
            assertEquals("Self contact cleared", result.getOrThrow().message)
            val request = server.takeRequest()
            assertEquals("PATCH", request.method)
            assertEquals("/api/v1/users/me/self-contact", request.path)
            assertFalse(request.body.readUtf8().contains("vcard_uid"))
        }

    @Test
    fun `update self contact maps a 404 unknown contact to a Client error`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(404)
                .setBody(
                    """{"error":{"code":"NOT_FOUND","message":"Contact not found","details":{"vcard_uid":"ghost"}}}"""
                )
        )

        val result = client.updateSelfContact("ghost")

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertTrue(error is ApiError.Client)
        assertEquals(404, (error as ApiError.Client).code)
    }

    // --- #3206 / #3205: favourite countries ---

    @Test
    fun `get favorite countries parses the ordered list`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"favorite_countries": ["NZ","JP"]}""")
        )

        val result = client.getFavoriteCountries()

        assertEquals(listOf("NZ", "JP"), result.getOrThrow().favoriteCountries)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/users/favorite-countries", request.path)
    }

    // --- Issue #832: Contact field settings (Android parity) ---

    @Test
    fun `get enabled contact fields parses a null list as never configured`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"enabled_contact_fields": null}""")
        )

        val result = client.getEnabledContactFields()

        assertTrue(result.isSuccess)
        assertNull(result.getOrThrow().enabledContactFields)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/users/enabled-contact-fields", request.path)
    }

    @Test
    fun `get enabled contact fields parses an explicit empty list distinctly from null`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody("""{"enabled_contact_fields": []}""")
            )

            val result = client.getEnabledContactFields()

            assertTrue(result.isSuccess)
            assertEquals(emptyList<String>(), result.getOrThrow().enabledContactFields)
        }

    @Test
    fun `get enabled contact fields parses a populated list`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"enabled_contact_fields": ["emails", "phones", "speakToAs"]}""")
        )

        val result = client.getEnabledContactFields()

        assertTrue(result.isSuccess)
        assertEquals(
            listOf("emails", "phones", "speakToAs"),
            result.getOrThrow().enabledContactFields
        )
    }

    @Test
    fun `update enabled contact fields sends a PATCH with the fields array and parses the echoed list`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .setBody(
                        """{"message": "Enabled contact fields updated successfully", "enabled_contact_fields": ["emails", "gender"]}"""
                    )
            )

            val result = client.updateEnabledContactFields(listOf("emails", "gender"))

            assertTrue(result.isSuccess)
            assertEquals(listOf("emails", "gender"), result.getOrThrow().enabledContactFields)
            val request = server.takeRequest()
            assertEquals("PATCH", request.method)
            assertEquals("/api/v1/users/enabled-contact-fields", request.path)
            assertTrue(request.body.readUtf8().contains("\"fields\":[\"emails\",\"gender\"]"))
        }

    @Test
    fun `update enabled contact fields with an empty list sends an explicit empty array, not an omitted field`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .setBody(
                        """{"message": "Enabled contact fields updated successfully", "enabled_contact_fields": []}"""
                    )
            )

            val result = client.updateEnabledContactFields(emptyList())

            assertTrue(result.isSuccess)
            assertEquals(emptyList<String>(), result.getOrThrow().enabledContactFields)
            val request = server.takeRequest()
            assertTrue(request.body.readUtf8().contains("\"fields\":[]"))
        }

    // --- Issue #1997: per-contact field visibility and hide-empty ---

    @Test
    fun `get contact field visibility parses overrides and the resolved set`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"overrides":{"emails":"hide"},"hide_empty":"show","defaults":{"fields":{"emails":true},"hide_empty":false},"resolved":{"fields":{"emails":false},"hide_empty":true}}"""
            )
        )

        val result = client.getContactFieldVisibility(5)

        assertTrue(result.isSuccess)
        assertEquals("hide", result.getOrThrow().overrides["emails"])
        assertEquals("show", result.getOrThrow().hideEmpty)
        assertFalse(result.getOrThrow().resolved.fields.getValue("emails"))
        assertTrue(result.getOrThrow().resolved.hideEmpty)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/contacts/5/field-visibility", request.path)
    }

    @Test
    fun `put contact field visibility sends the complete override set`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"overrides":{},"hide_empty":"inherit","defaults":{"fields":{},"hide_empty":false},"resolved":{"fields":{},"hide_empty":false}}"""
            )
        )

        val result = client.putContactFieldVisibility(
            5,
            ContactFieldVisibilityInput(mapOf("emails" to "hide"), "hide")
        )

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/v1/contacts/5/field-visibility", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"emails\":\"hide\""))
        assertTrue(body.contains("\"hide_empty\":\"hide\""))
    }

    @Test
    fun `reset contact field visibility deletes and parses the response`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"overrides":{},"hide_empty":"inherit","defaults":{"fields":{},"hide_empty":false},"resolved":{"fields":{},"hide_empty":false}}"""
            )
        )

        val result = client.resetContactFieldVisibility(5)

        assertTrue(result.isSuccess)
        assertEquals("inherit", result.getOrThrow().hideEmpty)
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/contacts/5/field-visibility", request.path)
    }

    @Test
    fun `update hide empty fields patches the account default`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"message":"ok","hide_empty_fields":true}""")
        )

        val result = client.updateHideEmptyFields(true)

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().hideEmptyFields)
        val request = server.takeRequest()
        assertEquals("PATCH", request.method)
        assertEquals("/api/v1/users/hide-empty-fields", request.path)
        assertTrue(request.body.readUtf8().contains("\"hide_empty_fields\":true"))
    }

    @Test
    fun `change password posts current and new password and parses the message`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                200
            ).setBody("""{"message": "Password updated successfully"}""")
        )

        val result = client.changePassword("old-pass", "new-pass")

        assertTrue(result.isSuccess)
        assertEquals("Password updated successfully", result.getOrThrow().message)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/users/change-password", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"current_password\":\"old-pass\""))
        assertTrue(body.contains("\"new_password\":\"new-pass\""))
    }

    @Test
    fun `change password surfaces a wrong-current-password 400`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(400).setBody(
                """{"error":{"code":"INVALID_INPUT","message":"Invalid value for field 'current_password'",
                    "details":{"reason":"Current password is incorrect","field":"current_password"}}}"""
            )
        )

        val result = client.changePassword("wrong", "new-pass")

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertTrue(error is ApiError.Client)
        assertEquals(400, (error as ApiError.Client).code)
        assertTrue(error.displayMessage.contains("Invalid value for field 'current_password'"))
    }

    @Test
    fun `get notification config parses the flat config`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"ntfy_url":"https://ntfy.sh","ntfy_topic":"my-reminders",
                    "gotify_url":"http://gotify:8080","gotify_has_token":true,
                    "notify_ntfy":true,"notify_gotify":false,"notify_push":false,
                    "vapid_public_key":"key"}"""
            )
        )

        val result = client.getNotificationConfig()

        assertTrue(result.isSuccess)
        val config = result.getOrThrow()
        assertEquals("https://ntfy.sh", config.ntfyUrl)
        assertEquals("my-reminders", config.ntfyTopic)
        assertTrue(config.gotifyHasToken)
        assertTrue(config.notifyNtfy)
        val request = server.takeRequest()
        assertEquals("/api/v1/notifications/config", request.path)
    }

    @Test
    fun `list mcp calls sends only the set filters and parses the page`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"items":[{"id":12,"api_token_id":3,"token_name":"Claude Desktop",
                "credential_kind":"api_token","tool":"search_contacts","operation":"searchAll",
                "result":"refused","reason_code":"a_future_code","duration_ms":18,
                "request_id":"r1","params_truncated":true,"response_truncated":false,
                "created_at":"2026-12-08T10:15:00Z","a_future_field":{"x":1}},{"id":11}],
                "next_cursor":"abc","limit":25}"""
            )
        )

        val page = client.listMcpCalls(
            com.mycorrhizal.crm.model.network.McpCallFilters(
                tool = "search_contacts",
                result = "refused",
                since = "2026-12-01",
                limit = 25,
                cursor = "c0"
            )
        ).getOrThrow()

        assertEquals("abc", page.nextCursor)
        val first = page.items[0]
        assertEquals("refused", first.result)
        assertEquals("a_future_code", first.reasonCode)
        assertTrue(first.paramsTruncated)
        assertEquals(3, first.apiTokenId)
        // A sparse row still parses with safe defaults (null token id = deleted token).
        assertEquals(null, page.items[1].apiTokenId)
        assertEquals("", page.items[1].reasonCode)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/mcp-calls", request.requestUrl?.encodedPath)
        assertEquals("search_contacts", request.requestUrl?.queryParameter("tool"))
        assertEquals("refused", request.requestUrl?.queryParameter("result"))
        assertEquals("2026-12-01", request.requestUrl?.queryParameter("since"))
        assertEquals(null, request.requestUrl?.queryParameter("until"))
        assertEquals("25", request.requestUrl?.queryParameter("limit"))
        assertEquals("c0", request.requestUrl?.queryParameter("cursor"))
    }

    @Test
    fun `list mcp calls with no filters sends no query`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                200
            ).setBody("""{"items":[],"next_cursor":"","limit":25}""")
        )
        client.listMcpCalls().getOrThrow()
        assertEquals("/api/v1/mcp-calls", server.takeRequest().path)
    }

    @Test
    fun `get mcp call parses the masked summaries and ignores unknown fields`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":12,"tool":"search_contacts","result":"succeeded","duration_ms":18,
                "params":{"query":"Alice","limit":5},
                "response":{"keys":["contacts"],"counts":{"contacts":2}},"zzz":1}"""
            )
        )

        val detail = client.getMcpCall(12).getOrThrow()

        assertEquals("Alice", detail.params?.get("query"))
        assertEquals(listOf("contacts"), detail.response?.get("keys"))
        assertEquals("/api/v1/mcp-calls/12", server.takeRequest().path)
    }

    @Test
    fun `get mcp call tolerates absent params and response`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":12}"""))
        val detail = client.getMcpCall(12).getOrThrow()
        assertEquals(null, detail.params)
        assertEquals(null, detail.response)
    }

    @Test
    fun `mcp calls against an older server and a missing call fail cleanly`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                404
            ).setBody("""{"error":{"code":"NOT_FOUND","message":"x"}}""")
        )
        server.enqueue(
            MockResponse().setResponseCode(
                404
            ).setBody("""{"error":{"code":"NOT_FOUND","message":"x"}}""")
        )
        assertTrue(client.listMcpCalls().isFailure)
        assertTrue(client.getMcpCall(1).isFailure)
    }

    @Test
    fun `api token list parses explicit scopes and tolerates their absence`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"tokens":[{"id":1,"name":"a","scope":"custom","scopes":["mcp"]},{"id":2,"name":"b","scope":"full"}]}"""
            )
        )
        val tokens = client.listApiTokens().getOrThrow()
        assertEquals(listOf("mcp"), tokens[0].scopes)
        assertEquals(null, tokens[1].scopes)
    }

    @Test
    fun `get notification health parses the model and tolerates absent and unknown fields`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"auto_disable_enabled":true,"failing_threshold":3,"disable_threshold":10,
                    "email_bounce_handling":"unavailable","a_future_field":1,
                    "channels":[
                      {"channel":"push","enabled":true,"state":"failing","consecutive_failures":10,
                       "last_success_at":null,"last_failure_at":"2026-12-02T06:00:00Z",
                       "reason":"endpoint_not_found","reason_params":{"status":404},
                       "disabled_at":null,"only_enabled_channel":false,
                       "devices":[{"kind":"fcm","id":9,"label":"","state":"disabled",
                                   "consecutive_failures":10,"reason":"endpoint_not_found",
                                   "reason_params":{"status":404},"disabled_at":"2026-12-02T06:00:00Z"}]},
                      {"channel":"ntfy"}]}"""
                )
            )

            val health = client.getNotificationHealth().getOrThrow()

            assertTrue(health.autoDisableEnabled)
            assertEquals(10, health.disableThreshold)
            val push = health.channels[0]
            assertEquals("failing", push.state)
            assertEquals(404, push.reasonParams?.status)
            assertEquals("fcm", push.devices.single().kind)
            assertEquals("disabled", push.devices.single().state)
            // A channel row missing every optional field still parses with safe defaults.
            assertEquals("ok", health.channels[1].state)
            assertTrue(health.channels[1].devices.isEmpty())
            assertEquals("/api/v1/notifications/health", server.takeRequest().path)
        }

    @Test
    fun `notification health against an older server fails cleanly`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                404
            ).setBody("""{"error":{"code":"NOT_FOUND","message":"x"}}""")
        )
        assertTrue(client.getNotificationHealth().isFailure)
    }

    @Test
    fun `re-enable posts the target and parses the refreshed health`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"ok":false,"reason":"unreachable","reason_params":{},"health":{"channels":[{"channel":"ntfy","state":"ok"}]}}"""
            )
        )

        val result = client.reenableNotificationChannel(
            com.mycorrhizal.crm.model.network.NotificationReenableRequest("push", "fcm", 9)
        ).getOrThrow()

        assertEquals(false, result.ok)
        assertEquals("unreachable", result.reason)
        assertEquals("ok", result.health?.channels?.single()?.state)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/notifications/health/reenable", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"channel\":\"push\""))
        assertTrue(body.contains("\"target_kind\":\"fcm\""))
        assertTrue(body.contains("\"target_id\":9"))
    }

    @Test
    fun `re-enable omits the target for a whole channel`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true}"""))
        client.reenableNotificationChannel(
            com.mycorrhizal.crm.model.network.NotificationReenableRequest("ntfy")
        ).getOrThrow()
        val body = server.takeRequest().body.readUtf8()
        assertTrue(!body.contains("target_kind"))
        assertTrue(!body.contains("target_id"))
    }

    @Test
    fun `save notification config sends a PUT and parses the echoed config`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"ntfy_url":"https://ntfy.sh","ntfy_topic":"t","gotify_url":"","gotify_has_token":false,
                    "notify_ntfy":true,"notify_gotify":false,"notify_push":false,"vapid_public_key":"key"}"""
            )
        )

        val result = client.saveNotificationConfig(
            com.mycorrhizal.crm.model.network.NotificationConfigInput(
                ntfyUrl = "https://ntfy.sh",
                ntfyTopic = "t",
                notifyNtfy = true
            )
        )

        assertTrue(result.isSuccess)
        assertEquals("https://ntfy.sh", result.getOrThrow().ntfyUrl)
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/v1/notifications/config", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"ntfy_url\":\"https://ntfy.sh\""))
        // Unset fields are omitted, not serialized as null — the backend's pointer
        // semantics rely on absent keys keeping the stored value.
        assertTrue(!body.contains("notify_gotify"))
        assertTrue(!body.contains("gotify_token"))
    }

    @Test
    fun `4412 the push choice is sent as notify_push and only when set`() = runBlocking {
        val config = com.mycorrhizal.crm.model.network.NotificationConfigInput(notifyPush = true)
        val off = config.copy(notifyPush = false)
        val unset = config.copy(notifyPush = null)
        for (input in listOf(config, off, unset)) {
            server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
            client.saveNotificationConfig(input).getOrThrow()
        }

        assertEquals(
            listOf("""{"notify_push":true}""", """{"notify_push":false}""", "{}"),
            List(3) { server.takeRequest().body.readUtf8() }
        )
    }

    @Test
    fun `test notification channel posts the channel and parses ok true`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok": true}"""))

        val result = client.testNotificationChannel("ntfy")

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().ok)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/notifications/config/test", request.path)
        assertTrue(request.body.readUtf8().contains("\"channel\":\"ntfy\""))
    }

    @Test
    fun `test notification channel parses a diagnosed failure as ok false`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"ok": false, "reason": "not_configured", "reason_params": {}}"""
            )
        )

        val result = client.testNotificationChannel("ntfy")

        assertTrue(result.isSuccess)
        assertTrue(!result.getOrThrow().ok)
        assertEquals("not_configured", result.getOrThrow().reason)
    }

    @Test
    fun `register device posts token client and label and parses the 201 row`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(201).setBody(
                """{"id":7,"created_at":"2026-08-18T10:00:00Z","updated_at":"2026-08-18T10:00:00Z","token":"fcm-token-abc","client":"fcm","device_label":"Pixel 8a"}"""
            )
        )

        val result = client.registerDevice(
            DeviceRegistrationInput(
                token = "fcm-token-abc",
                client = "fcm",
                deviceLabel = "Pixel 8a"
            )
        )

        assertTrue(result.isSuccess)
        val device = result.getOrThrow()
        assertEquals(7, device.id)
        assertEquals("fcm", device.client)
        assertEquals("Pixel 8a", device.deviceLabel)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/notifications/devices", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"token\":\"fcm-token-abc\""))
        assertTrue(body.contains("\"client\":\"fcm\""))
        assertTrue(body.contains("\"device_label\":\"Pixel 8a\""))
    }

    @Test
    fun `delete device issues DELETE against the device id`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                200
            ).setBody("""{"message":"Device registration deleted"}""")
        )

        val result = client.deleteDevice(7)

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/notifications/devices/7", request.path)
    }

    @Test
    fun `list device registrations unwraps the devices array`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"devices":[
                    {"id":1,"created_at":"2026-08-01T00:00:00Z","updated_at":"2026-08-01T00:00:00Z","token":"a","client":"fcm","device_label":"Pixel"},
                    {"id":2,"created_at":"2026-08-02T00:00:00Z","updated_at":"2026-08-02T00:00:00Z","token":"b","client":"apns","device_label":"iPhone"}
                ]}"""
            )
        )

        val result = client.listDeviceRegistrations()

        assertTrue(result.isSuccess)
        assertEquals(2, result.getOrThrow().size)
        assertEquals("fcm", result.getOrThrow()[0].client)
        assertEquals("iPhone", result.getOrThrow()[1].deviceLabel)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/notifications/devices", request.path)
    }

    @Test
    fun `list sessions unwraps the sessions array`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"sessions":[
                    {"id":"sid-1","created_at":"2026-08-01T00:00:00Z","last_seen_at":"2026-08-18T00:00:00Z","expires_at":"2026-09-01T00:00:00Z","user_agent":"okhttp/Android","ip":"10.0.0.1","current":true},
                    {"id":"sid-2","created_at":"2026-08-02T00:00:00Z","last_seen_at":"2026-08-17T00:00:00Z","expires_at":"2026-09-02T00:00:00Z","user_agent":"Mozilla/5.0","ip":"10.0.0.2","current":false}
                ]}"""
            )
        )

        val result = client.listSessions()

        assertTrue(result.isSuccess)
        val sessions = result.getOrThrow()
        assertEquals(2, sessions.size)
        assertEquals("sid-1", sessions[0].id)
        assertTrue(sessions[0].current)
        assertFalse(sessions[1].current)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/sessions", request.path)
    }

    @Test
    fun `revoke session issues DELETE against the session id`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"message":"Session revoked"}""")
        )

        val result = client.revokeSession("sid-1")

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/sessions/sid-1", request.path)
    }

    // Issue #4029: a call deadline bounds a request the server never answers.
    @Test(timeout = 20_000)
    fun `sign-out requests give up at their call timeout against a silent server`() = runBlocking {
        repeat(3) {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        }

        assertTrue(client.deleteDevice(7, callTimeoutSeconds = 1).isFailure)
        assertTrue(client.listSessions(callTimeoutSeconds = 1).isFailure)
        assertTrue(client.revokeSession("sid-1", callTimeoutSeconds = 1).isFailure)
    }

    @Test
    fun `list webhooks parses and unwraps the webhooks array`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"webhooks":[
                    {"id":1,"name":"Hook A","url":"https://example.com/a","events":["contact.created"],"is_active":true,"created_at":"2026-08-01T00:00:00Z"},
                    {"id":2,"name":"Hook B","url":"https://example.com/b","events":["note.created","note.updated"],"is_active":false,"created_at":"2026-08-02T00:00:00Z"}
                ]}"""
            )
        )

        val result = client.listWebhooks()

        assertTrue(result.isSuccess)
        val webhooks = result.getOrThrow()
        assertEquals(2, webhooks.size)
        assertEquals("Hook A", webhooks[0].name)
        assertTrue(webhooks[0].isActive)
        assertEquals(listOf("note.created", "note.updated"), webhooks[1].events)
        val request = server.takeRequest()
        assertEquals("/api/v1/webhooks", request.path)
    }

    @Test
    fun `4433 webhooks carry their delivery health, or none from an older server`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"webhooks":[
                    {"id":1,"name":"Hook A","delivery_health":{"last_delivery_at":"2026-08-01T00:00:00Z",
                     "last_status_code":410,"last_error":"gone","failed_permanently":true,
                     "terminal_reason":"remote-resource-deleted","retrying":false}},
                    {"id":2,"name":"Hook B"}
                ]}"""
            )
        )

        val webhooks = client.listWebhooks().getOrThrow()

        val health = webhooks[0].deliveryHealth
        assertEquals(true, health?.failedPermanently)
        assertEquals("remote-resource-deleted", health?.terminalReason)
        assertEquals(410, health?.lastStatusCode)
        assertNull(webhooks[1].deliveryHealth)
    }

    @Test
    fun `4433 a delivery says when it will not be retried`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"deliveries":[
                    {"id":2,"status_code":401,"failed_permanently":true,"terminal_reason":"auth-expiry"},
                    {"id":1,"status_code":500}
                ]}"""
            )
        )

        val deliveries = client.getWebhookDeliveries(9).getOrThrow()

        assertEquals(true, deliveries[0].failedPermanently)
        assertEquals("auth-expiry", deliveries[0].terminalReason)
        assertNull(deliveries[1].failedPermanently)
    }

    @Test
    fun `create webhook posts the input and returns the secret once`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(201).setBody(
                """{"id": 9, "name": "Hook A", "url": "https://example.com/a",
                    "events": ["contact.created"], "is_active": true,
                    "created_at": "2026-08-01T00:00:00Z", "secret": "base64secret"}"""
            )
        )

        val result = client.createWebhook(
            com.mycorrhizal.crm.model.network.WebhookInput(
                name = "Hook A",
                url = "https://example.com/a",
                events = listOf("contact.created"),
                isActive = true
            )
        )

        assertTrue(result.isSuccess)
        assertEquals(9, result.getOrThrow().id)
        assertEquals("base64secret", result.getOrThrow().secret)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/webhooks", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"name\":\"Hook A\""))
        assertTrue(body.contains("\"is_active\":true"))
    }

    @Test
    fun `update webhook sends a PUT and parses the raw webhook`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id": 9, "name": "Hook A2", "url": "https://example.com/a2",
                    "events": ["contact.created","contact.updated"], "is_active": false,
                    "created_at": "2026-08-01T00:00:00Z"}"""
            )
        )

        val result = client.updateWebhook(
            9,
            com.mycorrhizal.crm.model.network.WebhookInput(
                name = "Hook A2",
                url = "https://example.com/a2",
                events = listOf("contact.created", "contact.updated"),
                isActive = false
            )
        )

        assertTrue(result.isSuccess)
        assertEquals("Hook A2", result.getOrThrow().name)
        assertTrue(!result.getOrThrow().isActive)
        assertEquals(2, result.getOrThrow().events.size)
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/v1/webhooks/9", request.path)
        assertTrue(request.body.readUtf8().contains("\"is_active\":false"))
    }

    @Test
    fun `delete webhook sends a DELETE to the webhook route`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"message": "Webhook deleted"}""")
        )

        val result = client.deleteWebhook(9)

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/webhooks/9", request.path)
    }

    @Test
    fun `test webhook posts and unwraps the delivery`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"delivery": {"id": 1, "webhook_id": 9, "event_type": "test", "status_code": 200,
                    "error": null, "attempts": 1, "next_retry_at": null, "created_at": "2026-08-01T00:00:00Z"}}"""
            )
        )

        val result = client.testWebhook(9)

        assertTrue(result.isSuccess)
        assertEquals("test", result.getOrThrow().eventType)
        assertEquals(200, result.getOrThrow().statusCode)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/webhooks/9/test", request.path)
    }

    @Test
    fun `test webhook parses a failed delivery with a status code and error`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"delivery": {"id": 2, "webhook_id": 9, "event_type": "test", "status_code": 500,
                    "error": "connection refused", "attempts": 3, "next_retry_at": "2026-08-01T01:00:00Z",
                    "created_at": "2026-08-01T00:00:00Z"}}"""
            )
        )

        val result = client.testWebhook(9)

        assertTrue(result.isSuccess)
        val delivery = result.getOrThrow()
        assertEquals(500, delivery.statusCode)
        assertEquals("connection refused", delivery.error)
        assertEquals(3, delivery.attempts)
        assertNotNull(delivery.nextRetryAt)
    }

    @Test
    fun `get webhook deliveries parses and unwraps the deliveries array`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"deliveries":[
                    {"id": 1, "webhook_id": 9, "event_type": "contact.created", "status_code": 200,
                     "error": null, "attempts": 1, "next_retry_at": null, "created_at": "2026-08-01T00:00:00Z"},
                    {"id": 2, "webhook_id": 9, "event_type": "test", "status_code": 500,
                     "error": "boom", "attempts": 2, "next_retry_at": null, "created_at": "2026-08-01T00:01:00Z"}
                ]}"""
            )
        )

        val result = client.getWebhookDeliveries(9)

        assertTrue(result.isSuccess)
        val deliveries = result.getOrThrow()
        assertEquals(2, deliveries.size)
        assertEquals("contact.created", deliveries[0].eventType)
        assertEquals(500, deliveries[1].statusCode)
        assertEquals("boom", deliveries[1].error)
        val request = server.takeRequest()
        assertEquals("/api/v1/webhooks/9/deliveries", request.path)
    }

    @Test
    fun `get webhook deliveries normalizes an empty array`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"deliveries": []}"""))

        val result = client.getWebhookDeliveries(9)

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().isEmpty())
    }

    // --- Issue #3301: enrolled biometric devices ---

    @Test
    fun `list device grants parses the enrolled-device rows and never a token`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"device_grants":[
                    {"id":1,"label":"Pixel 8a","created_at":"2026-11-01T10:00:00Z","last_used_at":"2026-12-01T09:00:00Z","revoked_at":null},
                    {"id":2,"label":"Tablet","created_at":"2026-10-01T10:00:00Z","last_used_at":null,"revoked_at":null}
                ]}"""
            )
        )

        val result = client.listDeviceGrants()

        assertTrue(result.isSuccess)
        val grants = result.getOrThrow()
        assertEquals(2, grants.size)
        assertEquals("Pixel 8a", grants[0].label)
        assertEquals("2026-12-01T09:00:00Z", grants[0].lastUsedAt)
        assertNull(grants[1].lastUsedAt)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/auth/device/grants", request.path)
    }

    // Issue #4378: a passkey proof is the body's `assertion` object, verbatim, with no code.
    @Test
    fun `create device grant embeds a passkey assertion as an object`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"id":5,"token":"grant"}"""))
        val assertion = """{"id":"abc","type":"public-key","response":{"signature":"c2ln"}}"""

        assertTrue(
            client.createDeviceGrant("Pixel", "hunter22", assertionJson = assertion).isSuccess
        )

        val body = server.takeRequest().body.readUtf8()
        assertTrue(body, body.contains("\"assertion\":$assertion"))
        assertFalse(body, body.contains("\"code\""))
    }

    @Test
    fun `create device grant with a malformed assertion sends nothing`() = runBlocking {
        listOf("not json", "[1]", "\"text\"", "{\"id\":1} trailing", "").forEach { bad ->
            val result = client.createDeviceGrant("Pixel", "hunter22", assertionJson = bad)
            assertTrue("$bad: $result", result.exceptionOrNull() is ApiError.Parse)
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `create device grant sends the re-authentication fields only when given`() = runBlocking {
        val created = """{"id":5,"label":"Pixel","token":"grant"}"""
        server.enqueue(MockResponse().setResponseCode(201).setBody(created))
        server.enqueue(MockResponse().setResponseCode(201).setBody(created))

        assertTrue(client.createDeviceGrant("Pixel", "hunter22", "123456").isSuccess)
        val withReauth = server.takeRequest().body.readUtf8()
        assertTrue(withReauth, withReauth.contains("\"current_password\":\"hunter22\""))
        assertTrue(withReauth, withReauth.contains("\"code\":\"123456\""))

        assertTrue(client.createDeviceGrant("Pixel").isSuccess)
        val bare = server.takeRequest().body.readUtf8()
        assertFalse(bare, bare.contains("current_password"))
        assertFalse(bare, bare.contains("\"code\""))
    }

    @Test
    fun `list device grants normalizes an empty array`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"device_grants":[]}"""))

        val result = client.listDeviceGrants()

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().isEmpty())
    }

    // --- Issue #413 / #573: API token lifecycle ---

    @Test
    fun `list api tokens parses and unwraps the tokens array`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"tokens":[
                    {"id":1,"name":"Sync script","created_at":"2026-08-01T00:00:00Z","last_used_at":null,"revoked_at":null,"expires_at":"2026-11-01T00:00:00Z","scope":"full"},
                    {"id":2,"name":"Old token","created_at":"2026-07-01T00:00:00Z","last_used_at":"2026-08-01T00:00:00Z","revoked_at":"2026-08-02T00:00:00Z","expires_at":null,"scope":"carddav"}
                ]}"""
            )
        )

        val result = client.listApiTokens()

        assertTrue(result.isSuccess)
        val tokens = result.getOrThrow()
        assertEquals(2, tokens.size)
        assertEquals("Sync script", tokens[0].name)
        assertEquals("full", tokens[0].scope)
        assertNotNull(tokens[1].revokedAt)
        val request = server.takeRequest()
        assertEquals("/api/v1/api-tokens", request.path)
    }

    @Test
    fun `create api token posts the input and returns the plaintext once`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(201).setBody(
                """{"id": 9, "name": "New token", "created_at": "2026-08-01T00:00:00Z",
                    "last_used_at": null, "revoked_at": null, "expires_at": "2026-11-01T00:00:00Z",
                    "scope": "full", "token": "mcrh_live_abc123"}"""
            )
        )

        val result = client.createApiToken(
            com.mycorrhizal.crm.model.network.ApiTokenInput(
                name = "New token",
                expiresInDays = 90,
                scope = "full"
            )
        )

        assertTrue(result.isSuccess)
        assertEquals(9, result.getOrThrow().id)
        assertEquals("mcrh_live_abc123", result.getOrThrow().token)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/api-tokens", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"name\":\"New token\""))
        assertTrue(body.contains("\"expires_in_days\":90"))
    }

    @Test
    fun `4432 a token that never expires sends the flag and no expiry`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"id": 9}"""))

        client.createApiToken(
            com.mycorrhizal.crm.model.network.ApiTokenInput(
                name = "Phone",
                scopes = listOf("carddav"),
                neverExpires = true
            )
        )

        assertEquals(
            """{"name":"Phone","scopes":["carddav"],"never_expires":true}""",
            server.takeRequest().body.readUtf8()
        )
    }

    @Test
    fun `revoke api token sends a DELETE to the token route`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                200
            ).setBody("""{"message": "Token revoked successfully"}""")
        )

        val result = client.revokeApiToken(9)

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/api-tokens/9", request.path)
    }

    @Test
    fun `revoke all api tokens posts an empty body and returns the revoked count`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"revoked": 3}"""))

        val result = client.revokeAllApiTokens()

        assertTrue(result.isSuccess)
        assertEquals(3, result.getOrThrow().revoked)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/api-tokens/revoke-all", request.path)
        assertEquals(0L, request.bodySize)
    }

    @Test
    fun `rotate api token posts an empty body and returns the new plaintext once`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(201).setBody(
                """{"id": 10, "name": "Sync script", "created_at": "2026-08-02T00:00:00Z",
                    "last_used_at": null, "revoked_at": null, "expires_at": "2026-11-02T00:00:00Z",
                    "scope": "full", "token": "mcrh_live_rotated456"}"""
            )
        )

        val result = client.rotateApiToken(9)

        assertTrue(result.isSuccess)
        assertEquals(10, result.getOrThrow().id)
        assertEquals("mcrh_live_rotated456", result.getOrThrow().token)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/api-tokens/9/rotate", request.path)
        assertEquals(0L, request.bodySize)
    }

    // --- Issue #390's Android follow-up (#628): calendar/contact subscription sync-health ---

    @Test
    fun `list calendar subscriptions parses and unwraps the calendars array`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"calendars":[
                    {"id":1,"name":"Personal","url":"https://example.com/a.ics","username":"","has_password":false,
                     "sync_enabled":true,"past_days":5,"future_days":10,"last_synced_at":"2026-08-01T00:00:00Z",
                     "last_sync_status":"success","last_sync_error":"","created_at":"2026-07-01T00:00:00Z",
                     "last_attempt_at":"2026-08-01T00:00:00Z","last_success_at":"2026-08-01T00:00:00Z","last_failure_at":null,
                     "consecutive_failures":0,"incident_first_failure_at":null,"last_run_duration_ms":150,
                     "last_run_stats":{"created":2,"updated":1,"skipped":0},"terminal_failure_at":null,"terminal_reason":""}
                ]}"""
            )
        )

        val result = client.listCalendarSubscriptions()

        assertTrue(result.isSuccess)
        val calendars = result.getOrThrow()
        assertEquals(1, calendars.size)
        assertEquals("Personal", calendars[0].name)
        assertEquals(2, calendars[0].lastRunStats["created"])
        assertEquals(150L, calendars[0].lastRunDurationMs)
        val request = server.takeRequest()
        assertEquals("/api/v1/calendars", request.path)
    }

    @Test
    fun `list calendar subscriptions parses the redirected terminal reason and its url param`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"calendars":[
                        {"id":1,"name":"Moved","url":"https://example.com/a/","username":"","has_password":false,
                         "sync_enabled":true,"past_days":5,"future_days":10,"last_sync_status":"error",
                         "terminal_failure_at":"2026-12-11T00:00:00Z","terminal_reason":"redirected",
                         "terminal_reason_params":{"url":"https://example.com/new/"}}
                    ]}"""
                )
            )

            val calendar = client.listCalendarSubscriptions().getOrThrow().single()

            assertEquals("redirected", calendar.terminalReason)
            assertEquals("https://example.com/new/", calendar.terminalReasonParams["url"])
        }

    @Test
    fun `create calendar subscription posts the input and returns the raw subscription`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(201).setBody(
                    """{"id":9,"name":"Personal","url":"https://example.com/a.ics","username":"","has_password":false,
                    "sync_enabled":true,"past_days":5,"future_days":10,"last_synced_at":null,
                    "last_sync_status":"","last_sync_error":"","created_at":"2026-08-01T00:00:00Z",
                    "last_attempt_at":null,"last_success_at":null,"last_failure_at":null,
                    "consecutive_failures":0,"incident_first_failure_at":null,"last_run_duration_ms":null,
                    "last_run_stats":{},"terminal_failure_at":null,"terminal_reason":""}"""
                )
            )

            val result = client.createCalendarSubscription(
                com.mycorrhizal.crm.model.network.CalendarSubscriptionInput(
                    name = "Personal",
                    url = "https://example.com/a.ics"
                )
            )

            assertTrue(result.isSuccess)
            assertEquals(9, result.getOrThrow().id)
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/v1/calendars", request.path)
            assertTrue(request.body.readUtf8().contains("\"name\":\"Personal\""))
        }

    @Test
    fun `update calendar subscription sends a PUT and parses the raw subscription`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id":9,"name":"Renamed","url":"https://example.com/a.ics","username":"","has_password":false,
                    "sync_enabled":false,"past_days":5,"future_days":10,"last_synced_at":null,
                    "last_sync_status":"","last_sync_error":"","created_at":"2026-08-01T00:00:00Z",
                    "last_attempt_at":null,"last_success_at":null,"last_failure_at":null,
                    "consecutive_failures":0,"incident_first_failure_at":null,"last_run_duration_ms":null,
                    "last_run_stats":{},"terminal_failure_at":null,"terminal_reason":""}"""
            )
        )

        val result = client.updateCalendarSubscription(
            9,
            com.mycorrhizal.crm.model.network.CalendarSubscriptionInput(
                name = "Renamed",
                url = "https://example.com/a.ics",
                syncEnabled = false
            )
        )

        assertTrue(result.isSuccess)
        assertEquals("Renamed", result.getOrThrow().name)
        assertFalse(result.getOrThrow().syncEnabled)
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/v1/calendars/9", request.path)
    }

    @Test
    fun `delete calendar subscription sends a DELETE to the subscription route`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"message": "Deleted"}"""))

        val result = client.deleteCalendarSubscription(9)

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/calendars/9", request.path)
    }

    @Test
    fun `sync calendar subscription posts an empty body and returns the tallies`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"message":"Sync completed","created":2,"updated":1,"skipped":0}"""
            )
        )

        val result = client.syncCalendarSubscription(9)

        assertTrue(result.isSuccess)
        assertEquals(2, result.getOrThrow().created)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/calendars/9/sync", request.path)
        assertEquals(0L, request.bodySize)
    }

    @Test
    fun `list contact subscriptions parses and unwraps the contact_subscriptions array`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"contact_subscriptions":[
                    {"id":1,"name":"Address Book","url":"https://example.com/carddav/","username":"","has_password":false,
                     "sync_enabled":true,"last_synced_at":"2026-08-01T00:00:00Z","last_sync_status":"success",
                     "last_sync_error":"","created_at":"2026-07-01T00:00:00Z","last_attempt_at":"2026-08-01T00:00:00Z",
                     "last_success_at":"2026-08-01T00:00:00Z","last_failure_at":null,"consecutive_failures":0,
                     "incident_first_failure_at":null,"last_run_duration_ms":80,
                     "last_run_stats":{"created":1,"updated":0,"archived":0,"skipped":0},
                     "terminal_failure_at":null,"terminal_reason":"","pending_conflicts":2}
                ]}"""
                )
            )

            val result = client.listContactSubscriptions()

            assertTrue(result.isSuccess)
            val subscriptions = result.getOrThrow()
            assertEquals(1, subscriptions.size)
            assertEquals("Address Book", subscriptions[0].name)
            assertEquals(2, subscriptions[0].pendingConflicts)
            val request = server.takeRequest()
            assertEquals("/api/v1/contact-subscriptions", request.path)
        }

    // --- M16: audit trail ---

    @Test
    fun `get audit events parses the event list and defaults the limit`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "audit_events": [
                        {"id": 3, "created_at": "2026-08-14T10:00:00Z", "entity_type": "contact", "entity_id": "uid-1", "operation": "update", "before_snapshot": "{}"},
                        {"id": 2, "created_at": "2026-08-14T09:00:00Z", "entity_type": "note", "entity_id": "7", "operation": "create"},
                        {"id": 1, "created_at": "2026-08-14T08:00:00Z", "entity_type": "contact", "entity_id": "uid-2", "operation": "delete", "before_snapshot": "{}"}
                      ],
                      "total": 3
                    }
                    """.trimIndent()
                )
        )

        val result = client.getAuditEvents()

        assertTrue(result.isSuccess)
        val page = result.getOrThrow()
        assertEquals(3, page.auditEvents.size)
        assertEquals(3, page.total)
        val first = page.auditEvents[0]
        assertEquals(3L, first.id)
        assertEquals("contact", first.entityType)
        assertEquals("update", first.operation)
        assertTrue(first.canUndo)
        assertFalse(page.auditEvents[2].canUndo)
        assertEquals("2026-08-14T10:00:00Z", first.createdAt)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/audit?limit=100", request.path)
    }

    @Test
    fun `get audit events sends the entity filters on the query string`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"audit_events":[],"total":0}""")
        )

        client.getAuditEvents(entityType = "contact", entityId = "uid-1", limit = 250)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/audit?limit=250&entity_type=contact&entity_id=uid-1", request.path)
    }

    @Test
    fun `get audit events omits blank filters`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"audit_events":[],"total":0}""")
        )

        client.getAuditEvents(entityType = "  ", entityId = "")

        val request = server.takeRequest()
        assertEquals("/api/v1/audit?limit=100", request.path)
    }

    @Test
    fun `undo audit event posts to the event's undo route`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                200
            ).setBody("""{"message": "Contact restored to its previous state"}""")
        )

        val result = client.undoAuditEvent(42L)

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/audit/42/undo", request.path)
    }

    @Test
    fun `undo audit event maps a 410 to a client error with the backend message`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                410
            ).setBody("""{"error":{"code":"gone","message":"past retention window"}}""")
        )

        val result = client.undoAuditEvent(42L)

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertTrue(error is ApiError.Client)
        assertEquals(410, (error as ApiError.Client).code)
    }

    // --- Issue #2498: entity trash ---

    @Test
    fun `get trashed entities requests the page and parses kind and merge origin`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"entities":[{"entity":{"id":"e1","kind":"pet","name":"Rex"},""" +
                    """"deleted_at":"2026-10-01T00:00:00Z","purge_at":null,""" +
                    """"merged_into":"e2","merged_into_name":"Rexy"}],""" +
                    """"total":1,"page":2,"limit":10,"retention_days":0}"""
            )
        )

        val response = client.getTrashedEntities(page = 2, limit = 10).getOrThrow()

        val row = response.entitiesOrEmpty.single()
        assertEquals("pet", row.entity.kind)
        assertEquals("Rexy", row.mergedIntoName)
        assertEquals(null, row.purgeAt)
        assertEquals(1, response.total)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/trash/entities?page=2&limit=10", request.path)
    }

    @Test
    fun `get trashed entities tolerates a null collection`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"entities":null,"total":0,"page":1,"limit":100,"retention_days":30}"""
            )
        )

        assertEquals(0, client.getTrashedEntities().getOrThrow().entitiesOrEmpty.size)
    }

    // --- Issue #2002: contact trash ---

    @Test
    fun `get trashed contacts requests the page and parses rows`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"contacts":[{"contact":{"id":7,"uid":"u7","firstname":"Ada","lastname":"L"},""" +
                    """"deleted_at":"2026-10-01T00:00:00Z","purge_at":null}],""" +
                    """"total":1,"page":2,"limit":10,"retention_days":0}"""
            )
        )

        val result = client.getTrashedContacts(page = 2, limit = 10)

        val response = result.getOrThrow()
        assertEquals(7, response.contacts.single().contact.id)
        assertEquals(null, response.contacts.single().purgeAt)
        assertEquals(0, response.retentionDays)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/trash/contacts?page=2&limit=10", request.path)
    }

    @Test
    fun `restore trashed contact posts to the restore route and parses skipped rows`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"contact":{"id":7},"skipped":[{"table":"relationship_edges",""" +
                        """"reason":"x","count":2}]}"""
                )
            )

            val result = client.restoreTrashedContact(7)

            assertEquals(2, result.getOrThrow().skipped.single().count)
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/v1/trash/contacts/7/restore", request.path)
        }

    @Test
    fun `restore trashed contact maps a 409 to a client error`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(409)
                .setBody("""{"error":{"code":"CONFLICT","message":"uid in use"}}""")
        )

        val error = client.restoreTrashedContact(7).exceptionOrNull() as ApiError.Client

        assertEquals(409, error.code)
    }

    @Test
    fun `purge trashed contact deletes the item route`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"message":"ok","purged":1}""")
        )

        assertTrue(client.purgeTrashedContact(7).isSuccess)

        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/trash/contacts/7", request.path)
    }

    @Test
    fun `empty trash deletes the collection and returns the purged count`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"message":"ok","purged":4}""")
        )

        assertEquals(4, client.emptyTrash().getOrThrow())

        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/trash/contacts", request.path)
    }

    // --- M22: household relationship & shared-address suggestions ---

    @Test
    fun `suggest household relationships posts an empty body and parses the response`() =
        runBlocking {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """
                    {
                      "message": "Relationship suggestions generated",
                      "household_id": "h1",
                      "suggested_edges": [
                        {"id": "e1", "source_id": "u1", "target_id": "u2", "type": "spouse_of", "status": "suggested", "source": "household-inferred", "confidence": 0.8}
                      ],
                      "total": 1
                    }
                        """.trimIndent()
                    )
            )

            val result = client.suggestHouseholdRelationships("h1")

            assertTrue(result.isSuccess)
            assertEquals("h1", result.getOrThrow().householdId)
            assertEquals(1, result.getOrThrow().suggestedEdges.size)
            assertEquals("spouse_of", result.getOrThrow().suggestedEdges[0].type)
            assertEquals("suggested", result.getOrThrow().suggestedEdges[0].status)

            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/v1/households/h1/suggest-relationships", request.path)
            assertEquals(0, request.body.size)
        }

    @Test
    fun `suggest household relationships tolerates an absent suggested_edges key`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"message": "Relationship suggestions generated", "household_id": "h1", "total": 0}"""
                )
        )

        val result = client.suggestHouseholdRelationships("h1")

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().suggestedEdges.isEmpty())
    }

    @Test
    fun `suggest address households parses the suggestions`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "suggestions": [
                        {
                          "address_hash": "ah1",
                          "member_hash": "mh1",
                          "member_vcard_uids": ["u1", "u2"],
                          "address": {"components": [{"kind": "locality", "value": "Berlin"}], "full": "1 Main St, Berlin"}
                        }
                      ],
                      "total": 1
                    }
                    """.trimIndent()
                )
        )

        val result = client.suggestAddressHouseholds()

        assertTrue(result.isSuccess)
        val suggestions = result.getOrThrow().suggestions
        assertEquals(1, suggestions.size)
        assertEquals(listOf("u1", "u2"), suggestions[0].memberVCardUids)
        assertEquals("Berlin", suggestions[0].address?.components?.get(0)?.value)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/households/suggest-addresses", request.path)
    }

    @Test
    fun `suggest address households tolerates an absent suggestions key`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"total": 0}""")
        )

        val result = client.suggestAddressHouseholds()

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().suggestions.isEmpty())
    }

    @Test
    fun `accept household suggestion posts member uids and unwraps the household`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(201)
                .setBody(
                    """{"household": {"id": "h9", "name": "Alice & Bob", "type": "family_unit"}}"""
                )
        )

        val input = com.mycorrhizal.crm.model.network.AcceptHouseholdSuggestionInput(
            memberVCardUids = listOf("u1", "u2")
        )
        val result = client.acceptHouseholdSuggestion(input)

        assertTrue(result.isSuccess)
        assertEquals("h9", result.getOrThrow().id)
        assertEquals("Alice & Bob", result.getOrThrow().name)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/households/suggestions/accept", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("member_vcard_uids"))
        assertTrue(body.contains("u1"))
        assertTrue(body.contains("u2"))
    }

    // Issue #3172 (#3163): PUT distinguishes an absent `address` (unchanged) from null (clear).
    @Test
    fun `update household sends the address when set`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"id": "h1", "name": "Home", "type": "family_unit"}""")
        )
        val address = com.mycorrhizal.crm.model.network.Address(
            components = listOf(
                com.mycorrhizal.crm.model.network.AddressComponent(
                    kind = "locality",
                    value = "Leeds"
                )
            )
        )

        val result = client.updateHousehold(
            "h1",
            com.mycorrhizal.crm.model.network.HouseholdInput("Home", "family_unit", address)
        )

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/v1/households/h1", request.path)
        val body = request.body.readUtf8()
        assertTrue(body, body.contains(""""address":{"""))
        assertTrue(body, body.contains(""""value":"Leeds""""))
    }

    @Test
    fun `update household sends an explicit null address when cleared`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"id": "h1", "name": "Home", "type": "family_unit"}""")
        )

        client.updateHousehold(
            "h1",
            com.mycorrhizal.crm.model.network.HouseholdInput(
                "Home",
                "family_unit",
                clearAddress = true
            )
        )

        val body = server.takeRequest().body.readUtf8()
        assertTrue(body, body.contains(""""address":null"""))
    }

    @Test
    fun `household body omits the address key when it is neither set nor cleared`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(201)
                .setBody("""{"household": {"id": "h1", "name": "Home", "type": "family_unit"}}""")
        )

        client.createHousehold(
            com.mycorrhizal.crm.model.network.HouseholdInput("Home", "family_unit")
        )

        val body = server.takeRequest().body.readUtf8()
        assertEquals("""{"name":"Home","type":"family_unit"}""", body)
    }

    @Test
    fun `list households sends member_vcard_uid and include_members`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"households": [], "total": 0, "limit": 100}""")
        )

        client.listHouseholds(includeMembers = true, memberVcardUid = "uid-1")

        val path = server.takeRequest().path.orEmpty()
        assertTrue(path, path.contains("member_vcard_uid=uid-1"))
        assertTrue(path, path.contains("include_members=true"))
    }

    @Test
    fun `dismiss household suggestion posts member uids`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"message": "Household suggestion dismissed"}""")
        )

        val input = com.mycorrhizal.crm.model.network.DismissHouseholdSuggestionInput(
            memberVCardUids = listOf("u1", "u2")
        )
        val result = client.dismissHouseholdSuggestion(input)

        assertTrue(result.isSuccess)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/households/suggestions/dismiss", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("member_vcard_uids"))
        assertTrue(body.contains("u1"))
    }

    // --- T104: graph-inferred relationship suggestions + address suggestions ---

    @Test
    fun `suggest relationship edges posts an empty body to the suggest path`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "message": "Relationship suggestions generated",
                      "suggested_edges": [
                        {"id": "e1", "source_id": "u1", "target_id": "u2", "type": "parent_of", "status": "suggested", "source": "graph-inferred", "confidence": 0.7}
                      ],
                      "total": 1
                    }
                    """.trimIndent()
                )
        )

        val result = client.suggestRelationshipEdges()

        assertTrue(result.isSuccess)
        assertEquals(1, result.getOrThrow().suggestedEdges.size)
        assertEquals("graph-inferred", result.getOrThrow().suggestedEdges[0].source)
        assertEquals("parent_of", result.getOrThrow().suggestedEdges[0].type)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/relationship-edges/suggest", request.path)
        assertEquals(0, request.body.size)
    }

    @Test
    fun `suggest relationship edges tolerates an absent suggested_edges key`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"message": "Relationship suggestions generated", "total": 0}""")
        )

        val result = client.suggestRelationshipEdges()

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().suggestedEdges.isEmpty())
    }

    @Test
    fun `suggest contact addresses parses the suggestions`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "suggestions": [
                        {
                          "contact_vcard_uid": "alice-uid",
                          "contact_name": "Alice Anderson",
                          "source_kind": "relationship",
                          "source_id": "bob-uid",
                          "source_name": "Bob Brown",
                          "relation_type": "spouse_of",
                          "address": {"components": [{"kind": "name", "value": "742 Clark St"}], "full": "742 Clark St, Springfield"},
                          "address_key": "742 clark st|springfield"
                        }
                      ],
                      "total": 1
                    }
                    """.trimIndent()
                )
        )

        val result = client.suggestContactAddresses()

        assertTrue(result.isSuccess)
        val suggestions = result.getOrThrow().suggestions
        assertEquals(1, suggestions.size)
        assertEquals("alice-uid", suggestions[0].contactVCardUid)
        assertEquals("spouse_of", suggestions[0].relationType)
        assertEquals("742 clark st|springfield", suggestions[0].addressKey)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/contacts/address-suggestions", request.path)
        assertEquals(0, request.body.size)
    }

    @Test
    fun `suggest contact addresses tolerates an absent suggestions key`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"total": 0}""")
        )

        val result = client.suggestContactAddresses()

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().suggestions.isEmpty())
    }

    @Test
    fun `apply contact address suggestion posts the suggestion identity`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"message": "Address added to contact", "contact_vcard_uid": "alice-uid"}"""
                )
        )

        val input = com.mycorrhizal.crm.model.network.ApplyContactAddressSuggestionInput(
            contactVCardUid = "alice-uid",
            sourceKind = "relationship",
            sourceId = "bob-uid",
            addressKey = "742 clark st|springfield"
        )
        val result = client.applyContactAddressSuggestion(input)

        assertTrue(result.isSuccess)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/contacts/address-suggestions/apply", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("alice-uid"))
        assertTrue(body.contains("relationship"))
        assertTrue(body.contains("742 clark st|springfield"))
    }

    // --- M14: ego-centric network graph ---

    @Test
    fun `getConnections sends from, depth and relation on the query string`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "from_vcard_uid": "from-1",
                      "from_name": "Alice",
                      "depth": 3,
                      "chains": []
                    }
                    """.trimIndent()
                )
        )

        // relation is a registry synonym — it must be passed through verbatim,
        // never resolved on-device (M14 design: the server resolves it).
        val result = client.getConnections(from = "from-1", depth = 3, relation = "brother")

        assertTrue(result.isSuccess)
        assertEquals("from-1", result.getOrThrow().fromVCardUid)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/graph/connections?from=from-1&depth=3&relation=brother", request.path)
    }

    @Test
    fun `getConnections omits depth and relation when not set`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"from_vcard_uid":"from-1","from_name":"Alice","depth":2,"chains":[]}"""
                )
        )

        val result = client.getConnections(from = "from-1")

        assertTrue(result.isSuccess)
        assertEquals("/api/v1/graph/connections?from=from-1", server.takeRequest().path)
    }

    @Test
    fun `getConnections parses resolved names, inverse relations and step chains`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "from_vcard_uid": "from-1",
                      "from_name": "Alice",
                      "depth": 2,
                      "chains": [
                        {
                          "target_id": 10,
                          "target_vcard_uid": "t1",
                          "target_name": "Carol",
                          "depth": 1,
                          "steps": [
                            {"contact_id": 10, "contact_vcard_uid": "t1", "contact_name": "Carol", "relation": "child_of"}
                          ]
                        },
                        {
                          "target_id": 20,
                          "target_vcard_uid": "t2",
                          "target_name": "Dave",
                          "depth": 2,
                          "steps": [
                            {"contact_id": 11, "contact_vcard_uid": "t1", "contact_name": "Carol", "relation": "sibling_of"},
                            {"contact_id": 20, "contact_vcard_uid": "t2", "contact_name": "Dave", "relation": "spouse_of"}
                          ]
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )

        val result = client.getConnections(from = "from-1")

        assertTrue(result.isSuccess)
        val chains = result.getOrThrow().chainsOrEmpty
        assertEquals(2, chains.size)
        assertEquals("Carol", chains[0].targetName)
        assertEquals("child_of", chains[0].stepsOrEmpty[0].relation)
        assertEquals(2, chains[1].stepsOrEmpty.size)
        assertEquals("Dave", chains[1].stepsOrEmpty[1].contactName)
    }

    @Test
    fun `getConnections tolerates an absent chains key`() = runBlocking {
        // The backend always serializes [], but the contract must not break on
        // an absent key either (`/CLAUDE.md` frontend trap #8).
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"from_vcard_uid":"from-1","from_name":"Alice","depth":2}""")
        )

        val result = client.getConnections(from = "from-1")

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().chainsOrEmpty.isEmpty())
    }

    @Test
    fun `getConnections tolerates an explicit null chains value`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"from_vcard_uid":"from-1","from_name":"Alice","depth":2,"chains":null}"""
                )
        )

        val result = client.getConnections(from = "from-1")

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().chainsOrEmpty.isEmpty())
    }

    @Test
    fun `getConnections maps a 404 unknown-from to a Client error`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(404)
                .setBody(
                    """{"error":{"code":"NOT_FOUND","message":"Contact not found","details":{"vcard_uid":"ghost"}}}"""
                )
        )

        val result = client.getConnections(from = "ghost")

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertTrue(error is ApiError.Client)
        assertEquals(404, (error as ApiError.Client).code)
    }

    @Test
    fun `currentUser parses has_password false and leaves it null on older servers`() =
        runBlocking {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """{"id":3,"username":"alice","has_password":false}"""
                    )
            )
            val passwordless = client.currentUser().getOrThrow()
            assertEquals(false, passwordless.hasPassword)

            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"id":3,"username":"alice"}""")
            )
            val older = client.currentUser().getOrThrow()
            assertEquals(null, older.hasPassword)
        }

    @Test
    fun `currentUser parses every time format, and none from an older server`() = runBlocking {
        listOf("auto", "12h", "24h").forEach { token ->
            server.enqueue(
                MockResponse().setBody("""{"id":1,"username":"alice","time_format":"$token"}""")
            )
            assertEquals(token, client.currentUser().getOrThrow().timeFormat)
        }

        server.enqueue(MockResponse().setBody("""{"id":1,"username":"alice"}"""))
        assertEquals(null, client.currentUser().getOrThrow().timeFormat)
    }

    @Test
    fun `currentUser parses the self contact vcard uid`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"id":1,"username":"alice","email":"a@x.com","language":"en","date_format":"eu","is_admin":false,"self_contact_vcard_uid":"self-uid"}"""
                )
        )

        val result = client.currentUser()

        assertTrue(result.isSuccess)
        assertEquals("self-uid", result.getOrThrow().selfContactVCardUid)
    }

    // --- M18: conversation-agenda discuss sends the activity link ---

    @Test
    fun `discussConversationAgenda with an activity sends activity_id`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"id":"a1","entity_id":"uid","content":"Ask","activity_id":7,"discussed_at":"2026-08-01T10:00:00Z"}"""
                )
        )

        val result = client.discussConversationAgenda("a1", activityId = 7)

        assertTrue(result.isSuccess)
        assertEquals(7, result.getOrThrow().activityId)
        val request = server.takeRequest()
        assertEquals("PATCH", request.method)
        assertEquals("/api/v1/conversation-agenda/a1/discuss", request.path)
        // Moshi omits nulls by default, so an explicit id serializes as {activity_id: 7}.
        assertTrue(request.body.readUtf8().contains("""{"activity_id":7}"""))
    }

    @Test
    fun `discussConversationAgenda without an activity sends an empty body`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id":"a1","entity_id":"uid","content":"Ask"}""")
        )

        val result = client.discussConversationAgenda("a1", activityId = null)

        assertTrue(result.isSuccess)
        assertNull(result.getOrThrow().activityId)
        val request = server.takeRequest()
        assertEquals("PATCH", request.method)
        // Marking discussed without a link is an empty object — matching web's
        // MarkDiscussedDialog (`{}` when unlinked).
        assertEquals("{}", request.body.readUtf8())
    }

    // --- M26: registration + password reset ---

    @Test
    fun `register posts username email and password`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(201)
                .setBody("""{"message":"User registered successfully"}""")
        )

        val result = client.register("alice", "alice@example.com", "hunter2hunter2")

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/register", request.path)
        val body = request.body.readUtf8()
        assertTrue(
            body.contains(
                """{"username":"alice","email":"alice@example.com","password":"hunter2hunter2"}"""
            )
        )
    }

    @Test
    fun `register surfaces the duplicate-account conflict message`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(409)
                .setBody(
                    """{"error":{"code":"ALREADY_EXISTS","message":"User already exists","details":{"email":"alice@example.com"}}}"""
                )
        )

        val result = client.register("alice", "alice@example.com", "hunter2hunter2")

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertTrue(error is ApiError.Client)
        assertEquals(409, (error as ApiError.Client).code)
    }

    @Test
    fun `checkPasswordStrength posts the password and parses the verdict`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """{"is_valid":false,"entropy":18.3,"score":1,"feedback":"Password is too short","min_entropy":50.0,"char_set_size":26,"length":8}"""
                )
        )

        val result = client.checkPasswordStrength("shortpw")

        assertTrue(result.isSuccess)
        val strength = result.getOrThrow()
        assertFalse(strength.isValid)
        assertEquals(18.3, strength.entropy!!, 0.001)
        assertEquals("Password is too short", strength.feedback)
        val request = server.takeRequest()
        assertEquals("/api/v1/check-password-strength", request.path)
        assertTrue(request.body.readUtf8().contains("""{"password":"shortpw"}"""))
    }

    @Test
    fun `requestPasswordReset posts the email and reads the anti-enumeration message`() =
        runBlocking {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """{"message":"If an account exists, password reset instructions were sent"}"""
                    )
            )

            val result = client.requestPasswordReset("alice@example.com")

            assertTrue(result.isSuccess)
            assertEquals(
                "If an account exists, password reset instructions were sent",
                result.getOrThrow().message
            )
            val request = server.takeRequest()
            assertEquals("/api/v1/password-reset/request", request.path)
            assertTrue(request.body.readUtf8().contains("""{"email":"alice@example.com"}"""))
        }

    @Test
    fun `confirmPasswordReset posts the token and password`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"message":"Password reset successful"}""")
        )

        val result = client.confirmPasswordReset("reset-token-123", "newpassword123")

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("/api/v1/password-reset/confirm", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("""{"token":"reset-token-123","password":"newpassword123"}"""))
    }

    // --- M26: circle/tag triage ---

    @Test
    fun `listLegacyCircles parses a bare JSON array`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""["Friends from school","Ski club"]""")
        )

        val result = client.listLegacyCircles()

        assertTrue(result.isSuccess)
        assertEquals(listOf("Friends from school", "Ski club"), result.getOrThrow())
        val request = server.takeRequest()
        assertEquals("/api/v1/contacts/circles?legacy=true", request.path)
    }

    @Test
    fun `listContacts sends circle_legacy for the triage contact lookup`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"contacts":[{"id":1,"uid":"u1","fn":"Alice"}],"limit":500}""")
        )

        val result = client.listContacts(circleLegacy = "Ski club", limit = 500)

        assertTrue(result.isSuccess)
        assertEquals(1, result.getOrThrow().contacts.size)
        val request = server.takeRequest()
        assertEquals("/api/v1/contacts?limit=500&circle_legacy=Ski%20club", request.path)
    }

    // --- Admin user management (issue #348) ---

    @Test
    fun `listUsers sends the page and limit query params and parses the page`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {"users": [
                   {"id": 1, "username": "alice", "email": "alice@example.com",
                    "language": "en", "date_format": "eu", "is_admin": true,
                    "created_at": "2026-08-01T00:00:00Z", "updated_at": "2026-08-01T00:00:00Z"}
                 ], "total": 1, "page": 1, "limit": 100, "total_pages": 1}
                """.trimIndent()
            )
        )

        val result = client.listUsers(page = 1, limit = 100)

        assertTrue(result.isSuccess)
        val page = result.getOrThrow()
        assertEquals(1, page.total)
        assertEquals("alice", page.users[0].username)
        assertTrue(page.users[0].isAdmin)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/admin/users?page=1&limit=100", request.path)
    }

    @Test
    fun `createUser posts the input to the admin route and parses the user`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(201).setBody(
                """{"id": 3, "username": "bob", "email": "bob@example.com",
                    "language": "en", "date_format": "eu", "is_admin": false,
                    "created_at": "2026-08-02T00:00:00Z", "updated_at": "2026-08-02T00:00:00Z"}"""
            )
        )

        val result = client.createUser(
            com.mycorrhizal.crm.model.network.AdminUserCreateInput(
                username = "bob",
                email = "bob@example.com",
                password = "password123",
                isAdmin = false
            )
        )

        assertTrue(result.isSuccess)
        assertEquals(3, result.getOrThrow().id)
        assertEquals("bob", result.getOrThrow().username)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/admin/users", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"username\":\"bob\""))
        assertTrue(body.contains("\"password\":\"password123\""))
        assertTrue(body.contains("\"is_admin\":false"))
    }

    @Test
    fun `getUser parses a single user`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id": 3, "username": "bob", "email": "bob@example.com",
                    "language": "de", "date_format": "eu", "is_admin": true,
                    "created_at": "2026-08-02T00:00:00Z", "updated_at": "2026-08-02T00:00:00Z"}"""
            )
        )

        val result = client.getUser(3)

        assertTrue(result.isSuccess)
        assertEquals(3, result.getOrThrow().id)
        assertTrue(result.getOrThrow().isAdmin)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/admin/users/3", request.path)
    }

    @Test
    fun `updateUser sends a PATCH and only includes the provided fields`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id": 3, "username": "bob2", "email": "bob@example.com",
                    "language": "en", "date_format": "eu", "is_admin": true,
                    "created_at": "2026-08-02T00:00:00Z", "updated_at": "2026-08-03T00:00:00Z"}"""
            )
        )

        val result = client.updateUser(
            3,
            com.mycorrhizal.crm.model.network.AdminUserUpdateInput(
                username = "bob2",
                isAdmin = true
            )
        )

        assertTrue(result.isSuccess)
        assertEquals("bob2", result.getOrThrow().username)
        val request = server.takeRequest()
        assertEquals("PATCH", request.method)
        assertEquals("/api/v1/admin/users/3", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"username\":\"bob2\""))
        assertTrue(body.contains("\"is_admin\":true"))
        // Null fields are omitted — the password is not part of this edit.
        assertFalse(body.contains("password"))
    }

    @Test
    fun `updateUser sends is_admin false when explicitly set`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id": 3, "username": "bob", "email": "bob@example.com",
                    "language": "en", "date_format": "eu", "is_admin": false,
                    "created_at": "2026-08-02T00:00:00Z", "updated_at": "2026-08-03T00:00:00Z"}"""
            )
        )

        val result = client.updateUser(
            3,
            com.mycorrhizal.crm.model.network.AdminUserUpdateInput(isAdmin = false)
        )

        assertTrue(result.isSuccess)
        assertFalse(result.getOrThrow().isAdmin)
        val request = server.takeRequest()
        assertTrue(request.body.readUtf8().contains("\"is_admin\":false"))
    }

    @Test
    fun `deleteUser sends a DELETE to the admin route`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                200
            ).setBody("""{"message": "User deleted successfully"}""")
        )

        val result = client.deleteUser(3)

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/admin/users/3", request.path)
    }

    @Test
    fun `deleteUser surfaces a server-side guard as a client error`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(403).setBody(
                """{"error":{"code":"forbidden","message":"Cannot delete the last admin"}}"""
            )
        )

        val result = client.deleteUser(1)

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertTrue(error is ApiError.Client)
        assertEquals(403, (error as ApiError.Client).code)
    }

    @Test
    fun `resetUserTwoFactor POSTs an empty body to the admin reset-2fa route`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"id": 3, "username": "bob", "email": "bob@example.com",
                    "language": "en", "date_format": "eu", "is_admin": false,
                    "created_at": "2026-08-02T00:00:00Z", "updated_at": "2026-08-03T00:00:00Z"}"""
            )
        )

        val result = client.resetUserTwoFactor(3)

        assertTrue(result.isSuccess)
        assertEquals(3, result.getOrThrow().id)
        assertEquals("bob", result.getOrThrow().username)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/admin/users/3/reset-2fa", request.path)
        assertEquals(0L, request.body.size)
    }

    @Test
    fun `resetUserTwoFactor maps 403 and 404 to client errors carrying the server message`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(403).setBody(
                    """{"error":{"code":"forbidden","message":"Admin access required"}}"""
                )
            )
            server.enqueue(
                MockResponse().setResponseCode(404).setBody(
                    """{"error":{"code":"not_found","message":"User not found"}}"""
                )
            )

            val forbidden = client.resetUserTwoFactor(3).exceptionOrNull() as ApiError.Client
            assertEquals(403, forbidden.code)
            assertEquals("Admin access required", forbidden.message)

            val missing = client.resetUserTwoFactor(999).exceptionOrNull() as ApiError.Client
            assertEquals(404, missing.code)
            assertEquals("User not found", missing.message)
        }

    // --- T93 duplicate scan (issue #710, web parity) ---

    @Test
    fun `listDuplicatePairs sends the page query and parses pairs`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "pairs": [
                    {
                      "a": {"id": 1, "uid": "uid-a", "firstname": "Dana", "lastname": "White"},
                      "b": {"id": 2, "uid": "uid-b", "firstname": "Dan", "lastname": "White"},
                      "reasons": ["email", "name"],
                      "confidence": 0.85
                    }
                  ],
                  "total": 1, "page": 1, "limit": 100
                }
                """.trimIndent()
            )
        )

        val result = client.listDuplicatePairs(page = 1, limit = 100)

        assertTrue(result.isSuccess)
        val response = result.getOrThrow()
        assertEquals(1, response.pairs.size)
        assertEquals("uid-a", response.pairs[0].a.uid)
        assertEquals(listOf("email", "name"), response.pairs[0].reasons)
        assertEquals(0.85, response.pairs[0].confidence, 0.0001)
        assertEquals(1, response.total)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/contacts/duplicates?page=1&limit=100", request.path)
    }

    @Test
    fun `dismissDuplicatePair posts the ordered uid pair`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"message":"Pair dismissed"}""")
        )

        val result = client.dismissDuplicatePair("uid-a", "uid-b")

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/contacts/duplicates/dismiss", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"uid_a\":\"uid-a\""))
        assertTrue(body.contains("\"uid_b\":\"uid-b\""))
    }

    @Test
    fun `listDuplicatePairs failure maps to the backend error`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(401).setBody(
                """{"error":{"code":"unauthorized","message":"Not authenticated"}}"""
            )
        )

        val result = client.listDuplicatePairs()

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertTrue(error is ApiError.Client)
        assertEquals(401, (error as ApiError.Client).code)
    }

    // --- N7 contact attachments (issue #710, web parity) ---

    @Test
    fun `listContactAttachments parses the attachment list`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "attachments": [
                    {"id": 7, "contact_vcard_uid": "uid-a", "original_name": "scan.pdf",
                     "content_type": "application/pdf", "size_bytes": 2048}
                  ],
                  "total": 1
                }
                """.trimIndent()
            )
        )

        val result = client.listContactAttachments(5)

        assertTrue(result.isSuccess)
        val response = result.getOrThrow()
        assertEquals(1, response.total)
        assertEquals("scan.pdf", response.attachments[0].originalName)
        assertEquals(2048L, response.attachments[0].sizeBytes)

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/contacts/5/attachments", request.path)
    }

    @Test
    fun `uploadContactAttachment posts multipart with the file field`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"attachment":{"id":8}}"""))

        val result = client.uploadContactAttachment(
            5,
            "notes.txt",
            "text/plain",
            "hello".toByteArray()
        )

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/contacts/5/attachments", request.path)
        assertTrue(request.getHeader("Content-Type").orEmpty().startsWith("multipart/form-data"))
    }

    @Test
    fun `downloadAttachment returns the raw bytes`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("file-bytes-here")
        )

        val result = client.downloadAttachment(7)

        assertTrue(result.isSuccess)
        assertEquals("file-bytes-here", result.getOrThrow().decodeToString())

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/attachments/7/download", request.path)
    }

    @Test
    fun `deleteAttachment sends a DELETE to the attachment route`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"message":"deleted"}"""))

        val result = client.deleteAttachment(7)

        assertTrue(result.isSuccess)
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/api/v1/attachments/7", request.path)
    }

    // --- Full-dataset export (issue #710, web parity) ---

    @Test
    fun `exportDataCsv returns the CSV bytes`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("CONTACTS\nalice;..."))

        val result = client.exportDataCsv()

        assertTrue(result.isSuccess)
        assertTrue(result.getOrThrow().decodeToString().startsWith("CONTACTS"))
        val request = server.takeRequest()
        assertEquals("/api/v1/export", request.path)
    }

    // --- Issue #1264: account bundle export + mycorrhizal import source ---

    @Test
    fun `exportAccountBundle GETs the account route and returns the raw bytes`() = runBlocking {
        val json = """{"format":"mycorrhizal-account","version":1}"""
        server.enqueue(MockResponse().setResponseCode(200).setBody(json))

        val result = client.exportAccountBundle()

        assertEquals(json, result.getOrThrow().bytes.decodeToString())
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/export/account", request.path)
    }

    @Test
    fun `exportAccountBundle maps a server error to a failure`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                500
            ).setBody("""{"error":{"code":"x","message":"boom"}}""")
        )

        assertTrue(client.exportAccountBundle().isFailure)
    }

    @Test
    fun `uploadMycorrhizalBundle posts a multipart file and parses the session and totals`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"session_id":"s1","version":1,"totals":{"contacts":3,"notes":2,"life_events":1}}"""
                )
            )

            val result = client.uploadMycorrhizalBundle("{}".toByteArray(), "b.json").getOrThrow()

            assertEquals("s1", result.sessionId)
            assertEquals(1, result.version)
            assertEquals(3, result.totals.contacts)
            assertEquals(2, result.totals.notes)
            assertEquals(1, result.totals.lifeEvents)
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/v1/import/mycorrhizal/upload", request.path)
            assertTrue(
                request.getHeader("Content-Type").orEmpty().startsWith("multipart/form-data")
            )
            assertTrue(request.body.readUtf8().contains("filename=\"b.json\""))
        }

    @Test
    fun `startMycorrhizalFetch posts the session id as JSON`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(202).setBody("{}"))

        assertTrue(client.startMycorrhizalFetch("s1").isSuccess)

        val request = server.takeRequest()
        assertEquals("/api/v1/import/mycorrhizal/fetch", request.path)
        assertEquals("""{"session_id":"s1"}""", request.body.readUtf8())
    }

    @Test
    fun `getMycorrhizalImportStatus sends session_id and parses phase progress and result`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"session_id":"s1","phase":"done","phase_done":5,"phase_total":5,
                    "result":{"created":4,"updated":1,"skipped":0,"notes_created":7}}"""
                )
            )

            val status = client.getMycorrhizalImportStatus("s 1").getOrThrow()

            assertEquals("done", status.phase)
            assertEquals(5, status.phaseDone)
            assertEquals(4, status.result?.created)
            assertEquals(7, status.result?.notesCreated)
            assertEquals(
                "/api/v1/import/mycorrhizal/status?session_id=s%201",
                server.takeRequest().path
            )
        }

    @Test
    fun `getMycorrhizalImportPreview parses rows and the loss report`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"session_id":"s1","rows":[{"row_index":0,"suggested_action":"add",
                    "parsed_contact":{},"validation_errors":[],"has_photo":true}],
                    "total_rows":1,"valid_rows":1,
                    "loss_report":[{"record":"contact","field":"photo","category":"skipped","message":"omitted"}]}"""
            )
        )

        val preview = client.getMycorrhizalImportPreview("s1").getOrThrow()

        assertEquals(1, preview.rows.size)
        assertEquals("add", preview.rows[0].suggestedAction)
        assertEquals("omitted", preview.lossReport.single().message)
        assertEquals("/api/v1/import/mycorrhizal/preview?session_id=s1", server.takeRequest().path)
    }

    @Test
    fun `confirmMycorrhizalImport posts the session id and per-row actions`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(202).setBody("{}"))

        val request = ImportConfirmRequest(
            "s1",
            listOf(RowImportAction(0, "add"), RowImportAction(1, "skip"))
        )
        assertTrue(client.confirmMycorrhizalImport(request).isSuccess)

        val recorded = server.takeRequest()
        assertEquals("/api/v1/import/mycorrhizal/confirm", recorded.path)
        val body = recorded.body.readUtf8()
        assertTrue(body, body.contains("\"session_id\":\"s1\""))
        assertTrue(body, body.contains("\"row_index\":1"))
        assertTrue(body, body.contains("\"action\":\"skip\""))
    }

    @Test
    fun `cancelMycorrhizalImport posts to cancel with the session id`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        assertTrue(client.cancelMycorrhizalImport("s1").isSuccess)

        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/api/v1/import/mycorrhizal/cancel?session_id=s1", recorded.path)
    }

    @Test
    fun `exportAllContactsVcf hits the vcf route without vcard_uid and version 3 adds the param`() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(200).setBody("BEGIN:VCARD"))
            server.enqueue(MockResponse().setResponseCode(200).setBody("BEGIN:VCARD"))

            val v4 = client.exportAllContactsVcf()
            assertTrue(v4.isSuccess)
            assertEquals("/api/v1/export/vcf", server.takeRequest().path)

            val v3 = client.exportAllContactsVcf(version = 3)
            assertTrue(v3.isSuccess)
            assertEquals("/api/v1/export/vcf?version=3", server.takeRequest().path)
        }

    @Test
    fun `exportAllContactsJsContact and exportAuditLogCsv hit their routes`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("a,b"))

        val jscontact = client.exportAllContactsJsContact()
        assertTrue(jscontact.isSuccess)
        assertEquals("/api/v1/export/jscontact", server.takeRequest().path)

        val audit = client.exportAuditLogCsv()
        assertTrue(audit.isSuccess)
        assertEquals("/api/v1/audit/export", server.takeRequest().path)
    }

    // --- Issue #835: T9 selective-export params (Android parity) ---

    @Test
    fun `exportAllContactsVcf sends comma-joined sections and include_sensitive`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("BEGIN:VCARD"))

        val result = client.exportAllContactsVcf(
            version = 3,
            sections = listOf("emails", "phones"),
            includeSensitive = true
        )

        assertTrue(result.isSuccess)
        assertEquals(
            "/api/v1/export/vcf?version=3&sections=emails%2Cphones&include_sensitive=true",
            server.takeRequest().path
        )
    }

    @Test
    fun `exportAllContactsJsContact sends comma-joined sections without include_sensitive when false`() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(200).setBody("[]"))

            val result = client.exportAllContactsJsContact(
                sections = listOf("notes"),
                includeSensitive = false
            )

            assertTrue(result.isSuccess)
            assertEquals("/api/v1/export/jscontact?sections=notes", server.takeRequest().path)
        }

    @Test
    fun `exportPreflight sends format, sections, and include_sensitive and decodes the response`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"format":"vcard4","contact_count":2,"diagnostics":[{"format":"vcard4","contact_id":1,"contact_name":"Alice","vcard_uid":"a-uid","severity":"warn","concept":"custom_field","bucket":"unsupported","reason":"no home","message":"lost"}]}"""
                )
            )

            val result = client.exportPreflight("vcard4", listOf("custom_fields"), true)

            assertTrue(result.isSuccess)
            val response = result.getOrThrow()
            assertEquals("vcard4", response.format)
            assertEquals(2, response.contactCount)
            assertEquals(1, response.diagnostics.size)
            assertEquals("Alice", response.diagnostics[0].contactName)
            assertEquals(
                "/api/v1/export/preflight?format=vcard4&sections=custom_fields&include_sensitive=true",
                server.takeRequest().path
            )
        }

    // --- Issue #965: Android OIDC native-return exchange ---

    @Test
    fun `exchangeOidcNativeCode posts the code and verifier and returns the token`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"token":"session-jwt","language":"de","date_format":"eu"}""")
        )

        val result = client.exchangeOidcNativeCode("single-use-code", "pkce-verifier")

        assertTrue(result.isSuccess)
        assertEquals("session-jwt", result.getOrThrow())

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/auth/oidc/native/exchange", request.path)
        val body = request.body.readUtf8()
        assertTrue("body must carry the code", body.contains("\"code\":\"single-use-code\""))
        assertTrue(
            "body must carry the verifier",
            body.contains("\"code_verifier\":\"pkce-verifier\"")
        )
    }

    @Test
    fun `exchangeOidcNativeCode maps a rejected code to Client 401`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody(
                    """{"error":{"code":"invalid_credentials","message":"Invalid or expired authorization code"}}"""
                )
        )

        val result = client.exchangeOidcNativeCode("stale-code", "pkce-verifier")

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull() as ApiError
        assertTrue(error is ApiError.Client)
        assertEquals(401, (error as ApiError.Client).code)
    }

    @Test
    fun `exchangeOidcNativeCode maps a blank token to a Parse error`() = runBlocking {
        // A 200 whose body carries no usable session must not be treated as a
        // successful login; the caller's getOrElse then leaves the session out.
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"token":""}"""))

        val result = client.exchangeOidcNativeCode("code", "pkce-verifier")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is ApiError.Parse)
    }

    // --- Preferences proficiency level (issue #246) ---

    @Test
    fun `createPreference serializes and parses the proficiency level`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setResponseCode(201)
                .setBody(
                    """{"message":"Preference created successfully","preference":""" +
                        """{"id":"p1","entity_id":"c1","category":"hobby","value":"Piano","level":"high","sensitivity":"normal"}}"""
                )
        )

        val result = client.createPreference(
            PreferenceInput(
                entityId = "c1",
                category = "hobby",
                value = "Piano",
                level = PreferenceLevels.HIGH
            )
        )

        assertTrue(result.isSuccess)
        assertEquals("high", result.getOrThrow().level)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/preferences", request.path)
        val body = request.body.readUtf8()
        assertTrue("the level must ride the create body", body.contains("\"level\":\"high\""))
    }

    // --- Account-bundle attach (ADR 0028 Decision 3; issue #1265) ---

    @Test
    fun `exportAccountBundle GETs the account export and returns the raw bytes`() = runBlocking {
        val bundle = """{"format":"mycorrhizal-account","version":1}"""
        server.enqueue(MockResponse().setResponseCode(200).setBody(bundle))

        val result = client.exportAccountBundle()

        assertEquals(bundle, String(result.getOrThrow().bytes))
        val recorded = server.takeRequest()
        assertEquals("GET", recorded.method)
        assertEquals("/api/v1/export/account", recorded.path)
    }

    @Test
    fun `connectMeerkat posts the credential and parses version, counts and transport`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"session_id":"m1","version":{"generation":"v1.5-v1.7","supported":true,"reason":""},""" +
                        """"source_user":{"id":4,"username":"me","name":"Me","contacts":12},""" +
                        """"totals":{"contacts":12,"notes":3},"insecure_transport":true,""" +
                        """"estimated_fetch_seconds":2}"""
                )
            )

            val result = client.connectMeerkat(
                MeerkatConnectRequest(baseUrl = "https://m", apiToken = "tok")
            ).getOrThrow()

            assertEquals("m1", result.sessionId)
            assertEquals("v1.5-v1.7", result.version.generation)
            assertTrue(result.version.supported)
            assertEquals(12, result.totals.contacts)
            assertEquals(4L, result.sourceUser.id)
            assertTrue(result.insecureTransport)
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/v1/contacts/import/meerkat/connect", request.path)
            // Only the credential in use is sent: nulls are omitted.
            assertEquals("""{"base_url":"https://m","api_token":"tok"}""", request.body.readUtf8())
        }

    @Test
    fun `connectMeerkat tolerates a sparse response and defaults the missing fields`() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"session_id":"m2"}"""))

            val result = client.connectMeerkat(
                MeerkatConnectRequest(baseUrl = "https://m", username = "u", password = "p")
            ).getOrThrow()

            assertEquals("m2", result.sessionId)
            assertFalse(result.version.supported)
            assertEquals("", result.version.reason)
            assertEquals(0, result.totals.contacts)
            assertEquals(0, result.totals.relationships)
            assertEquals(0, result.totals.activities)
            assertEquals(0, result.sourceUser.contacts)
            assertEquals("", result.sourceUser.email)
            assertFalse(result.insecureTransport)
            assertEquals(0, result.estimatedFetchSeconds)
            assertEquals(
                """{"base_url":"https://m","username":"u","password":"p"}""",
                server.takeRequest().body.readUtf8()
            )
        }

    @Test
    fun `startMeerkatFetch posts the session id and accept_untested`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(202).setBody("{}"))

        assertTrue(client.startMeerkatFetch("m1", true).isSuccess)

        val request = server.takeRequest()
        assertEquals("/api/v1/contacts/import/meerkat/fetch", request.path)
        assertEquals("""{"session_id":"m1","accept_untested":true}""", request.body.readUtf8())
    }

    @Test
    fun `startMeerkatFetch defaults accept_untested to false on the wire`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(202).setBody("{}"))

        assertTrue(client.startMeerkatFetch("m1", false).isSuccess)

        assertEquals(
            """{"session_id":"m1","accept_untested":false}""",
            server.takeRequest().body.readUtf8()
        )
    }

    @Test
    fun `meerkat status and preview send session_id and parse`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"session_id":"m1","phase":"ready","phase_done":1,"phase_total":2}""")
        )
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"session_id":"m1","rows":[],"total_rows":0,"valid_rows":0}""")
        )

        assertEquals("ready", client.getMeerkatImportStatus("m1").getOrThrow().phase)
        assertEquals("m1", client.getMeerkatImportPreview("m1").getOrThrow().sessionId)

        assertEquals(
            "/api/v1/contacts/import/meerkat/status?session_id=m1",
            server.takeRequest().path
        )
        assertEquals(
            "/api/v1/contacts/import/meerkat/preview?session_id=m1",
            server.takeRequest().path
        )
    }

    @Test
    fun `meerkat confirm and cancel post to the meerkat path`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(202).setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        assertTrue(
            client.confirmMeerkatImport(
                ImportConfirmRequest("m1", listOf(RowImportAction(0, "add")))
            ).isSuccess
        )
        assertTrue(client.cancelMeerkatImport("m1").isSuccess)

        val confirm = server.takeRequest()
        assertEquals("/api/v1/contacts/import/meerkat/confirm", confirm.path)
        assertTrue(confirm.body.readUtf8().contains("\"session_id\":\"m1\""))
        val cancel = server.takeRequest()
        assertEquals("POST", cancel.method)
        assertEquals("/api/v1/contacts/import/meerkat/cancel?session_id=m1", cancel.path)
    }

    @Test
    fun `uploadMycorrhizalBundle posts multipart with the Idempotency-Key and parses the session`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"session_id":"s-1","version":1,"totals":{"contacts":3,"notes":2}}"""
                )
            )

            val result = client.uploadMycorrhizalBundle(
                """{"plan":{}}""".toByteArray(),
                "b.json",
                "key-123"
            ).getOrThrow()

            assertEquals("s-1", result.sessionId)
            assertEquals(3, result.totals.contacts)
            assertEquals(2, result.totals.notes)
            val recorded = server.takeRequest()
            assertEquals("POST", recorded.method)
            assertEquals("/api/v1/import/mycorrhizal/upload", recorded.path)
            assertEquals("key-123", recorded.getHeader("Idempotency-Key"))
            assertTrue(
                recorded.getHeader("Content-Type").orEmpty().startsWith("multipart/form-data")
            )
            assertTrue(recorded.body.readUtf8().contains("""{"plan":{}}"""))
        }

    @Test
    fun `a keyed upload retry sends a byte-identical body so the server fingerprint matches`() =
        runBlocking {
            // The backend fingerprints a keyed POST by its raw body; a random
            // multipart boundary per attempt would make every retry a 422.
            server.enqueue(MockResponse().setResponseCode(500))
            server.enqueue(
                MockResponse().setResponseCode(
                    200
                ).setBody("""{"session_id":"s-1","version":1,"totals":{}}""")
            )
            val bundle = """{"plan":{}}""".toByteArray()

            client.uploadMycorrhizalBundle(bundle, "b.json", "8f14e45f-ceea-467a-9575-1f2e3d4c5b6a")
            client.uploadMycorrhizalBundle(bundle, "b.json", "8f14e45f-ceea-467a-9575-1f2e3d4c5b6a")

            val first = server.takeRequest()
            val second = server.takeRequest()
            assertEquals(first.getHeader("Content-Type"), second.getHeader("Content-Type"))
            assertEquals(first.body.readUtf8(), second.body.readUtf8())
        }

    @Test
    fun `different keys use different boundaries`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                200
            ).setBody("""{"session_id":"a","version":1,"totals":{}}""")
        )
        server.enqueue(
            MockResponse().setResponseCode(
                200
            ).setBody("""{"session_id":"b","version":1,"totals":{}}""")
        )

        client.uploadMycorrhizalBundle("{}".toByteArray(), "b.json", "key-one")
        client.uploadMycorrhizalBundle("{}".toByteArray(), "b.json", "key-two")

        assertFalse(
            server.takeRequest().getHeader(
                "Content-Type"
            ) == server.takeRequest().getHeader("Content-Type")
        )
    }

    @Test
    fun `existing multipart uploads carry no Idempotency-Key`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"session_id":"x"}"""))

        client.uploadVcfImport("BEGIN:VCARD".toByteArray(), "c.vcf")

        assertNull(server.takeRequest().getHeader("Idempotency-Key"))
    }

    @Test
    fun `mycorrhizal fetch status preview confirm and cancel hit the documented routes`() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(202).setBody("{}"))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"session_id":"s-1","phase":"building_preview","phase_done":2,"phase_total":9}"""
                )
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"session_id":"s-1","rows":[{"row_index":0,"suggested_action":"add"}],"total_rows":1,
                   "valid_rows":1,"duplicate_count":0,"error_count":0,
                   "loss_report":[{"record":"contact:1","field":"x","category":"lossy","message":"m"}]}"""
                )
            )
            server.enqueue(MockResponse().setResponseCode(202).setBody("{}"))
            server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

            assertTrue(client.startMycorrhizalFetch("s-1").isSuccess)
            val status = client.getMycorrhizalImportStatus("s-1").getOrThrow()
            val preview = client.getMycorrhizalImportPreview("s-1").getOrThrow()
            assertTrue(
                client.confirmMycorrhizalImport(
                    com.mycorrhizal.crm.model.network.ImportConfirmRequest(
                        "s-1",
                        listOf(com.mycorrhizal.crm.model.network.RowImportAction(0, "add"))
                    )
                ).isSuccess
            )
            assertTrue(client.cancelMycorrhizalImport("s-1").isSuccess)

            assertEquals("building_preview", status.phase)
            assertEquals(9, status.phaseTotal)
            assertFalse(status.isReady)
            assertEquals(1, preview.rows.size)
            assertEquals(1, preview.lossReport.size)
            assertEquals("lossy", preview.lossReport.single().category)

            assertEquals("/api/v1/import/mycorrhizal/fetch", server.takeRequest().path)
            assertEquals(
                "/api/v1/import/mycorrhizal/status?session_id=s-1",
                server.takeRequest().path
            )
            assertEquals(
                "/api/v1/import/mycorrhizal/preview?session_id=s-1",
                server.takeRequest().path
            )
            val confirm = server.takeRequest()
            assertEquals("/api/v1/import/mycorrhizal/confirm", confirm.path)
            assertTrue(confirm.body.readUtf8().contains(""""session_id":"s-1""""))
            val cancel = server.takeRequest()
            assertEquals("POST", cancel.method)
            assertEquals("/api/v1/import/mycorrhizal/cancel?session_id=s-1", cancel.path)
        }

    @Test
    fun `mycorrhizal status phase helpers classify ready done and failed`() {
        val ready = com.mycorrhizal.crm.model.network.SourceImportStatus(phase = "ready")
        val done = com.mycorrhizal.crm.model.network.SourceImportStatus(phase = "done")
        val failed = com.mycorrhizal.crm.model.network.SourceImportStatus(phase = "failed")
        val cancelled = com.mycorrhizal.crm.model.network.SourceImportStatus(phase = "cancelled")

        assertTrue(ready.isReady && !ready.isDone && !ready.isFailed)
        assertTrue(done.isDone && !done.isReady && !done.isFailed)
        assertTrue(failed.isFailed && cancelled.isFailed)
    }

    // --- issue #1337: 2fa setup proof on a passkey-only account ---

    private val setupBody = """{"secret":"JBSWY3DPEHPK3PXP","otpauth_url":"otpauth://totp/x?secret=JBSWY3DPEHPK3PXP"}"""

    @Test
    fun `two factor setup without a proof posts an empty body`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody(setupBody))

        client.setupTwoFactor().getOrThrow()

        val request = server.takeRequest()
        assertEquals("/api/v1/users/2fa/setup", request.path)
        assertEquals(0L, request.bodySize)
    }

    @Test
    fun `two factor setup sends a code proof`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody(setupBody))

        val setup = client.setupTwoFactor(code = "AAAAA-BBBBB-CCCCC").getOrThrow()

        assertEquals("JBSWY3DPEHPK3PXP", setup.secret)
        val request = server.takeRequest()
        assertEquals("/api/v1/users/2fa/setup", request.path)
        assertEquals("""{"code":"AAAAA-BBBBB-CCCCC"}""", request.body.readUtf8())
    }

    @Test
    fun `two factor setup embeds an assertion proof verbatim`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody(setupBody))
        val assertion = """{"id":"AAA","response":{"signature":"sig"}}"""

        client.setupTwoFactor(assertionJson = assertion).getOrThrow()

        assertEquals("""{"assertion":$assertion}""", server.takeRequest().body.readUtf8())
    }

    @Test
    fun `two factor setup rejects a non-object assertion without a request`() = runBlocking {
        val error = client.setupTwoFactor(assertionJson = "[1]").exceptionOrNull()
        assertTrue(error is ApiError.Parse)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `two factor setup maps a rejected proof to Client 400`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                400
            ).setBody("""{"error":{"code":"x","message":"Invalid code"}}""")
        )

        val error = client.setupTwoFactor(code = "0").exceptionOrNull()

        assertTrue(error is ApiError.Client)
        assertEquals(400, (error as ApiError.Client).code)
    }

    // --- issue #1354: recovery-code regeneration with a code or a passkey assertion ---

    private val regenBody = """{"recovery_codes":["AAAAA-BBBBB-CCCCC"]}"""

    @Test
    fun `regenerate recovery codes sends a code proof`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody(regenBody))

        val result = client.regenerateRecoveryCodes(code = "123456").getOrThrow()

        assertEquals(listOf("AAAAA-BBBBB-CCCCC"), result.value.recoveryCodes)
        val request = server.takeRequest()
        assertEquals("/api/v1/users/2fa/recovery-codes/regenerate", request.path)
        assertEquals("""{"code":"123456"}""", request.body.readUtf8())
    }

    @Test
    fun `regenerate recovery codes embeds an assertion proof verbatim`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody(regenBody))
        val assertion = """{"id":"AAA","response":{"signature":"sig"}}"""

        client.regenerateRecoveryCodes(assertionJson = assertion).getOrThrow()

        assertEquals("""{"assertion":$assertion}""", server.takeRequest().body.readUtf8())
    }

    @Test
    fun `regenerate recovery codes rejects a non-object assertion without a request`() =
        runBlocking {
            val error = client.regenerateRecoveryCodes(assertionJson = "[1]").exceptionOrNull()
            assertTrue(error is ApiError.Parse)
            assertEquals(0, server.requestCount)
        }

    @Test
    fun `regenerate recovery codes maps a lockout to Client 429`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                429
            ).setBody(
                """{"error":"Account temporarily locked","message":"Too many failed verification attempts."}"""
            )
        )

        val error = client.regenerateRecoveryCodes(code = "0").exceptionOrNull()

        assertTrue(error is ApiError.Client)
        assertEquals(429, (error as ApiError.Client).code)
    }

    // --- ADR 0031 / issue #1287: the contact map ---

    @Test
    fun `getMapConfig GETs the public config endpoint and parses the style url`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(
                200
            ).setBody("""{"tile_style_url":"https://tiles.example/style"}""")
        )

        val result = client.getMapConfig()

        assertEquals("https://tiles.example/style", result.getOrThrow().tileStyleUrl)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/config/map", request.path)
    }

    @Test
    fun `getContactMap GETs the bulk endpoint and parses points and truncation`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"points":[{"contact_id":2,"contact_uid":"u","contact_name":"Ada","address_id":"a1","label":"10 Downing St","coordinates":"geo:51.5034,-0.1276"}],"truncated":true}"""
            )
        )

        val response = client.getContactMap().getOrThrow()

        assertTrue(response.truncated)
        assertEquals(1, response.pointsOrEmpty.size)
        assertEquals("Ada", response.pointsOrEmpty[0].contactName)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/api/v1/contacts/map", request.path)
    }

    @Test
    fun `geocodeAddressDraft POSTs the postal draft to the stateless route`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"coordinates":"geo:48.85,2.35","cached":false}""")
        )

        val result = client.geocodeAddressDraft(
            contactId = 7,
            draft = com.mycorrhizal.crm.model.network.GeocodeDraftRequest(
                street = "1 Rue X",
                city = "Paris",
                region = "",
                postal = "75001",
                country = "FR",
                sensitivity = "normal"
            )
        )

        assertEquals("geo:48.85,2.35", result.getOrThrow().coordinates)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        // The draft route, NOT the per-address one that stores the coordinate.
        assertEquals("/api/v1/contacts/7/addresses/geocode", request.path)
        val body = request.body.readUtf8()
        assertEquals(
            """{"street":"1 Rue X","city":"Paris","region":"","postal":"75001","country":"FR","sensitivity":"normal"}""",
            body
        )
        // No address id/coordinates are ever sent (the body can't write an address),
        // and Android never opts a private/secret address in via include_sensitive.
        assertFalse(body.contains("coordinates"))
        assertFalse(request.path.orEmpty().contains("include_sensitive"))
    }

    @Test
    fun `geocodeAddressDraft maps the server's refusal to a Client error carrying its message`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(422)
                    .setBody(
                        """{"error":{"code":"BUSINESS_LOGIC_ERROR","message":"geocoding is not enabled on this server"}}"""
                    )
            )

            val result = client.geocodeAddressDraft(
                contactId = 7,
                draft = com.mycorrhizal.crm.model.network.GeocodeDraftRequest()
            )

            val error = result.exceptionOrNull() as ApiError
            assertTrue(error is ApiError.Client)
            assertEquals("geocoding is not enabled on this server", error.displayMessage)
        }

    @Test
    fun `activity images list upload and delete use the owner-nested routes`() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"images":[{"id":9,"uuid":"u","activity_id":4,"mime_type":"image/jpeg","width":10,"height":10,"size_bytes":100,"sensitivity":"normal","created_at":"2026-01-01T00:00:00Z","file_url":"/api/v1/activities/4/images/9/file","thumbnail_url":"/api/v1/activities/4/images/9/thumbnail"}],"total":1}"""
            )
        )
        val listed = client.listActivityImages(4)
        assertEquals(1, listed.getOrThrow().images.size)
        assertEquals("/api/v1/activities/4/images", server.takeRequest().path)

        server.enqueue(MockResponse().setBody("""{"image":{"id":9,"activity_id":4}}"""))
        val uploaded = client.uploadActivityImage(4, "photo.jpg", "image/jpeg", byteArrayOf(1, 2))
        assertEquals(9, uploaded.getOrThrow().id)
        val uploadRequest = server.takeRequest()
        assertEquals("/api/v1/activities/4/images", uploadRequest.path)
        assertEquals("POST", uploadRequest.method)
        assertTrue(uploadRequest.body.readUtf8().contains("photo.jpg"))

        server.enqueue(MockResponse().setBody("{}"))
        assertTrue(client.deleteActivityImage(4, 9).isSuccess)
        val deleteRequest = server.takeRequest()
        assertEquals("/api/v1/activities/4/images/9", deleteRequest.path)
        assertEquals("DELETE", deleteRequest.method)
    }

    @Test
    fun `note and contact image routes use the owner-nested paths`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"images":[{"id":9,"note_id":4}],"total":1}"""))
        assertEquals(1, client.listNoteImages(4).getOrThrow().images.size)
        assertEquals("/api/v1/notes/4/images", server.takeRequest().path)

        server.enqueue(MockResponse().setBody("""{"image":{"id":9,"note_id":4}}"""))
        assertEquals(
            9,
            client.uploadNoteImage(4, "p.jpg", "image/jpeg", byteArrayOf(1)).getOrThrow().id
        )
        assertEquals("/api/v1/notes/4/images", server.takeRequest().path)

        server.enqueue(MockResponse().setBody("{}"))
        assertTrue(client.deleteNoteImage(4, 9).isSuccess)
        assertEquals("/api/v1/notes/4/images/9", server.takeRequest().path)

        server.enqueue(MockResponse().setBody("""{"images":[{"id":9,"contact_id":5}],"total":1}"""))
        assertEquals(1, client.listContactImages(5).getOrThrow().images.size)
        assertEquals("/api/v1/contacts/5/images", server.takeRequest().path)

        server.enqueue(MockResponse().setBody("""{"image":{"id":9,"contact_id":5}}"""))
        assertEquals(
            9,
            client.uploadContactImage(5, "p.jpg", "image/jpeg", byteArrayOf(1)).getOrThrow().id
        )
        assertEquals("/api/v1/contacts/5/images", server.takeRequest().path)

        server.enqueue(MockResponse().setBody("{}"))
        assertTrue(client.deleteContactImage(5, 9).isSuccess)
        assertEquals("/api/v1/contacts/5/images/9", server.takeRequest().path)
    }

    @Test
    fun `contact photos aggregate route decodes source labels`() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"photos":[{"id":3,"source":{"kind":"note","id":8,"label":"Lunch"},"sensitivity":"private","file_url":"/api/v1/notes/8/images/3/file","thumbnail_url":"/api/v1/notes/8/images/3/thumbnail"}],"total":1}"""
            )
        )
        val photos = client.listContactPhotos(5).getOrThrow().photos
        assertEquals("/api/v1/contacts/5/photos", server.takeRequest().path)
        assertEquals("note", photos.single().source.kind)
        assertEquals(8, photos.single().source.id)
        assertEquals("Lunch", photos.single().source.label)
        assertEquals("private", photos.single().sensitivity)
    }

    @Test
    fun `main image set sends If-Match and image id then clear sends If-Match`() = runBlocking {
        server.enqueue(
            MockResponse().setBody("""{"message":"ok","main_image_id":9,"revision":4}""")
        )
        val set = client.setContactMainImage(5, 9, ifMatchRevision = 3).getOrThrow()
        val setRequest = server.takeRequest()
        assertEquals("PUT", setRequest.method)
        assertEquals("/api/v1/contacts/5/main-image", setRequest.path)
        assertEquals("\"3\"", setRequest.getHeader("If-Match"))
        assertTrue(setRequest.body.readUtf8().contains("\"image_id\":9"))
        assertEquals(9, set.mainImageId)
        assertEquals(4, set.revision)

        server.enqueue(MockResponse().setBody("""{"message":"ok","revision":5}"""))
        val cleared = client.clearContactMainImage(5, ifMatchRevision = 4).getOrThrow()
        val clearRequest = server.takeRequest()
        assertEquals("DELETE", clearRequest.method)
        assertEquals("/api/v1/contacts/5/main-image", clearRequest.path)
        assertEquals("\"4\"", clearRequest.getHeader("If-Match"))
        assertEquals(null, cleared.mainImageId)
        assertEquals(5, cleared.revision)
    }

    @Test
    fun `crop patch sends the rectangle and an explicit null clears it`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"image":{"id":9,"contact_id":5}}"""))
        client.patchContactImageCrop(5, 9, ImageCrop(0.1, 0.0, 0.8, 1.0)).getOrThrow()
        val setRequest = server.takeRequest()
        assertEquals("PATCH", setRequest.method)
        assertEquals("/api/v1/contacts/5/images/9", setRequest.path)
        assertEquals(
            """{"crop":{"x":0.1,"y":0.0,"w":0.8,"h":1.0}}""",
            setRequest.body.readUtf8()
        )

        server.enqueue(MockResponse().setBody("""{"image":{"id":9,"contact_id":5}}"""))
        client.patchContactImageCrop(5, 9, null).getOrThrow()
        assertEquals("""{"crop":null}""", server.takeRequest().body.readUtf8())
    }

    @Test
    fun `adopt posts the source triple to the contact gallery`() = runBlocking {
        server.enqueue(
            MockResponse().setBody("""{"image":{"id":12,"contact_id":5},"deduplicated":false}""")
        )
        val adopted = client.adoptContactImage(5, "note", 8, 3).getOrThrow()
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/contacts/5/images/adopt", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"source_kind\":\"note\""))
        assertTrue(body.contains("\"source_id\":8"))
        assertTrue(body.contains("\"image_id\":3"))
        assertEquals(12, adopted.id)
    }

    @Test
    fun `photos and images decode the stored crop and a null crop`() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"photos":[{"id":3,"source":{"kind":"contact","id":5,"label":"Contact"},"crop":{"x":0.1,"y":0.2,"w":0.5,"h":0.4}},{"id":4,"source":{"kind":"note","id":8,"label":"n"},"crop":null}],"total":2}"""
            )
        )
        val photos = client.listContactPhotos(5).getOrThrow().photos
        assertEquals(ImageCrop(0.1, 0.2, 0.5, 0.4), photos[0].crop)
        assertEquals(null, photos[1].crop)

        server.enqueue(
            MockResponse().setBody(
                """{"image":{"id":9,"contact_id":5,"crop":{"x":0.0,"y":0.0,"w":1.0,"h":1.0}}}"""
            )
        )
        val patched = client.patchContactImageCrop(5, 9, null).getOrThrow()
        assertEquals(ImageCrop(0.0, 0.0, 1.0, 1.0), patched.crop)
    }

    @Test
    fun `sensitivity patch sends only sensitivity so the stored crop is left alone`() =
        runBlocking {
            val body = """{"image":{"id":9,"contact_id":5,"sensitivity":"private"}}"""
            server.enqueue(MockResponse().setBody(body))
            val image = client.patchContactImageSensitivity(5, 9, "private").getOrThrow()
            val request = server.takeRequest()
            assertEquals("PATCH", request.method)
            assertEquals("/api/v1/contacts/5/images/9", request.path)
            assertEquals("""{"sensitivity":"private"}""", request.body.readUtf8())
            assertEquals("private", image.sensitivity)
        }

    // #2369 Android parity: note and activity images take the same
    // sensitivity-only PATCH as contact images.
    @Test
    fun `note image sensitivity patch sends only sensitivity`() = runBlocking {
        server.enqueue(
            MockResponse().setBody("""{"image":{"id":9,"note_id":4,"sensitivity":"secret"}}""")
        )
        val image = client.patchNoteImageSensitivity(4, 9, "secret").getOrThrow()
        val request = server.takeRequest()
        assertEquals("PATCH", request.method)
        assertEquals("/api/v1/notes/4/images/9", request.path)
        assertEquals("""{"sensitivity":"secret"}""", request.body.readUtf8())
        assertEquals(9, image.id)
        assertEquals("secret", image.sensitivity)
    }

    @Test
    fun `activity image sensitivity patch sends only sensitivity`() = runBlocking {
        server.enqueue(
            MockResponse().setBody("""{"image":{"id":5,"activity_id":2,"sensitivity":"private"}}""")
        )
        val image = client.patchActivityImageSensitivity(2, 5, "private").getOrThrow()
        val request = server.takeRequest()
        assertEquals("PATCH", request.method)
        assertEquals("/api/v1/activities/2/images/5", request.path)
        assertEquals("""{"sensitivity":"private"}""", request.body.readUtf8())
        assertEquals(5, image.id)
        assertEquals("private", image.sensitivity)
    }

    @Test
    fun `contact record carries main_image_id`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"id":5,"revision":7,"main_image_id":9}"""))
        val contact = client.getContact(5).getOrThrow()
        assertEquals(9, contact.mainImageId)
        assertEquals(7, contact.revision)
    }

    // --- Monica live-API import (issues #549, #2525) ---

    @Test
    fun `connectMonica posts the url and token and parses the counts`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"session_id":"mo1","totals":{"contacts":12,"activities":4,"notes":30,""" +
                    """"reminders":1,"calls":2,"tasks":3,"gifts":5,"debts":6},"estimated_fetch_seconds":95}"""
            )
        )

        val result = client.connectMonica(
            MonicaConnectRequest(baseUrl = "https://monica.example", apiToken = "tok")
        ).getOrThrow()

        assertEquals("mo1", result.sessionId)
        assertEquals(12, result.totals.contacts)
        assertEquals(30, result.totals.notes)
        assertEquals(6, result.totals.debts)
        assertEquals(95, result.estimatedFetchSeconds)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/contacts/import/monica/connect", request.path)
        assertEquals(
            """{"base_url":"https://monica.example","api_token":"tok"}""",
            request.body.readUtf8()
        )
    }

    @Test
    fun `connectMonica tolerates a sparse response and defaults the missing fields`() =
        runBlocking {
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"session_id":"mo2"}"""))

            val result = client.connectMonica(MonicaConnectRequest("https://m", "t")).getOrThrow()

            assertEquals("mo2", result.sessionId)
            assertEquals(0, result.totals.contacts)
            assertEquals(0, result.estimatedFetchSeconds)
        }

    @Test
    fun `connectMonica surfaces the token-rejected reason code from the error envelope`() =
        runBlocking {
            server.enqueue(
                MockResponse().setResponseCode(400).setBody(
                    """{"error":{"code":"INVALID_INPUT","message":"Monica rejected the API token",""" +
                        """"reason_code":"monica_token_rejected"}}"""
                )
            )

            val error = client.connectMonica(MonicaConnectRequest("https://m", "bad"))
                .exceptionOrNull() as ApiError.Client

            assertEquals(400, error.code)
            assertEquals("monica_token_rejected", error.reason?.code)
        }

    @Test
    fun `connectMonica outlasts the default read timeout because the server probes Monica serially`() =
        runBlocking {
            // The server's Connect makes nine rate-limited requests (up to 150 s). A client that
            // gave up at its default read timeout would strand a live session holding the token.
            val shortClient = ApiClient(
                OkHttpClient.Builder()
                    .readTimeout(200, java.util.concurrent.TimeUnit.MILLISECONDS)
                    .addInterceptor(
                        BaseUrlInterceptor(
                            BaseUrlProvider { server.url("/").toString().trimEnd('/') }
                        )
                    )
                    .build(),
                Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody("""{"session_id":"slow"}""")
                    .setBodyDelay(800, java.util.concurrent.TimeUnit.MILLISECONDS)
            )

            val result = shortClient.connectMonica(MonicaConnectRequest("https://m", "t"))

            assertEquals("slow", result.getOrThrow().sessionId)
        }

    @Test
    fun `startMonicaFetch posts the session id and both include flags`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(202).setBody("{}"))

        assertTrue(
            client.startMonicaFetch(
                "mo1",
                includeRelationships = false,
                includeExtras = true
            ).isSuccess
        )

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/contacts/import/monica/fetch", request.path)
        assertEquals(
            """{"session_id":"mo1","include_relationships":false,"include_extras":true}""",
            request.body.readUtf8()
        )
    }

    @Test
    fun `monica status and preview send session_id and parse the shared shapes`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody(
                    """{"session_id":"mo1","phase":"fetching_notes","phase_done":4,"phase_total":9}"""
                )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"session_id":"mo1","rows":[{"row_index":0,"suggested_action":"update"}],""" +
                    """"total_rows":1,"valid_rows":1,"loss_report":[{"record":"Ada","field":"photo",""" +
                    """"category":"dropped","message":"not imported"}]}"""
            )
        )

        val status = client.getMonicaImportStatus("mo1").getOrThrow()
        val preview = client.getMonicaImportPreview("mo1").getOrThrow()

        assertEquals("fetching_notes", status.phase)
        assertEquals(4, status.phaseDone)
        assertEquals("update", preview.rows.single().suggestedAction)
        assertEquals("Ada", preview.lossReport.single().record)
        assertEquals(
            "/api/v1/contacts/import/monica/status?session_id=mo1",
            server.takeRequest().path
        )
        assertEquals(
            "/api/v1/contacts/import/monica/preview?session_id=mo1",
            server.takeRequest().path
        )
    }

    @Test
    fun `monica confirm posts the per-row actions and cancel posts the session id`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(202).setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        assertTrue(
            client.confirmMonicaImport(
                ImportConfirmRequest(
                    "mo1",
                    listOf(RowImportAction(0, "add"), RowImportAction(1, "update"))
                )
            ).isSuccess
        )
        assertTrue(client.cancelMonicaImport("mo1").isSuccess)

        val confirm = server.takeRequest()
        assertEquals("/api/v1/contacts/import/monica/confirm", confirm.path)
        val body = confirm.body.readUtf8()
        assertTrue(body.contains("\"session_id\":\"mo1\""))
        assertTrue(body.contains("""{"row_index":1,"action":"update"}"""))
        val cancel = server.takeRequest()
        assertEquals("POST", cancel.method)
        assertEquals("/api/v1/contacts/import/monica/cancel?session_id=mo1", cancel.path)
    }

    @Test
    fun `an unreachable Monica surfaces as a typed server error`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(502).setBody(
                """{"error":{"code":"EXTERNAL_SERVICE_ERROR","message":"x","reason_code":"monica_unreachable"}}"""
            )
        )

        val error = client.connectMonica(MonicaConnectRequest("https://m", "t")).exceptionOrNull()

        assertEquals("monica_unreachable", (error as ApiError.Server).reason?.code)
    }

    @Test
    fun `linkDeviceGrant posts the grant with the captured bearer to the captured server`() =
        runBlocking<Unit> {
            val other = MockWebServer()
            other.start()
            other.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

            val origin = other.url("/").toString().trimEnd('/')
            val result = client.linkDeviceGrant("grant-token", origin, "jwt-1")

            assertTrue(result.isSuccess)
            val request = other.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/v1/auth/device/grants/link", request.path)
            assertEquals("Bearer jwt-1", request.getHeader("Authorization"))
            assertEquals("""{"device_token":"grant-token"}""", request.body.readUtf8())
            assertEquals(0, server.requestCount)
            other.shutdown()
        }

    @Test
    fun `linkDeviceGrant reports a 404 from an older server`() = runBlocking<Unit> {
        server.enqueue(MockResponse().setResponseCode(404).setBody("404 page not found"))

        val origin = server.url("/").toString().trimEnd('/')

        assertTrue(client.linkDeviceGrant("grant-token", origin, "jwt-1").isFailure)
    }

    @Test
    fun `sessions say whether a device grant is linked, false when the server does not say`() =
        runBlocking<Unit> {
            server.enqueue(
                MockResponse().setBody(
                    """{"sessions":[{"id":"a","device_grant_linked":true},""" +
                        """{"id":"b","device_grant_linked":false},{"id":"c"}]}"""
                )
            )

            val sessions = client.listSessions().getOrThrow()

            assertEquals(listOf(true, false, false), sessions.map { it.deviceGrantLinked })
        }

    // --- Issue #4339: what the export left out ---

    private fun leftBehindFor(vararg headers: Pair<String, String>): LeftBehind = runBlocking {
        val response = MockResponse().setResponseCode(200).setBody("{}")
        headers.forEach { (name, value) ->
            response.setHeader("X-Mycorrhizal-Bundle-$name-Omitted", value)
        }
        server.enqueue(response)
        client.exportAccountBundle().getOrThrow().leftBehind
    }

    @Test
    fun `exportAccountBundle reads what the server left out of the bundle`() {
        assertEquals(
            LeftBehind(attachments = 12, photos = 0, images = 3),
            leftBehindFor("Attachments" to "12", "Photos" to "0", "Images" to "3")
        )
    }

    @Test
    fun `a missing or unreadable count is unknown, never zero`() {
        assertEquals(LeftBehind(null, null, null), leftBehindFor())
        assertEquals(
            LeftBehind(null, null, 3),
            leftBehindFor("Attachments" to "many", "Photos" to "-1", "Images" to "3")
        )
    }
}
