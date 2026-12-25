package com.mycorrhizal.crm.network

import com.mycorrhizal.crm.model.MoshiProvider
import com.mycorrhizal.crm.model.network.ErrorReasonCode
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
 * Issue #3895: the wire contract of the CardDAV/CalDAV account-password policy (#2010) against the
 * real Moshi adapters. Bodies are what `UpdateDAVPasswordPolicy` and `GetCurrentUser` in
 * backend/controllers/user_controller.go answer. TC numbers are the ticket's.
 */
class DavPasswordPolicyApiClientTest {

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

    private fun answerPolicy(allowed: Boolean) = server.enqueue(
        MockResponse().setBody(
            """{"message":"DAV password policy updated successfully","allow_dav_password":$allowed}"""
        )
    )

    private fun assertPatched(body: String) {
        val request = server.takeRequest()
        assertEquals("PATCH", request.method)
        assertEquals("/api/v1/users/dav-password-policy", request.path)
        assertEquals(body, request.body.readUtf8())
    }

    @Test
    fun `TC1 allowing the password PATCHes allow true and returns the stored value`() =
        runBlocking {
            answerPolicy(allowed = true)

            val result = client.updateDavPasswordPolicy(true)

            assertEquals(true, result.getOrThrow())
            assertPatched("""{"allow":true}""")
        }

    @Test
    fun `TC4 disallowing the password sends an explicit allow false`() = runBlocking {
        // The server answers 400 when `allow` is missing, so false must not be left out.
        answerPolicy(allowed = false)

        val result = client.updateDavPasswordPolicy(false)

        assertEquals(false, result.getOrThrow())
        assertPatched("""{"allow":false}""")
    }

    @Test
    fun `the result is the server's value, not the requested one`() = runBlocking {
        answerPolicy(allowed = false)

        assertEquals(false, client.updateDavPasswordPolicy(true).getOrThrow())
    }

    @Test
    fun `TC2 currentUser reads allow_dav_password`() = runBlocking {
        server.enqueue(
            MockResponse().setBody("""{"id":7,"username":"alice","allow_dav_password":true}""")
        )

        val profile = client.currentUser().getOrThrow()

        assertTrue(profile.allowDavPassword)
        assertEquals("/api/v1/users/me", server.takeRequest().path)
    }

    @Test
    fun `TC2 currentUser without allow_dav_password reads false`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"id":7,"username":"alice"}"""))

        val profile = client.currentUser().getOrThrow()

        assertEquals("alice", profile.username)
        assertFalse(profile.allowDavPassword)
    }

    @Test
    fun `the server's refusal while a second factor is enrolled keeps its reason`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(409).setBody(
                """
                {"error":{"code":"CONFLICT",
                  "message":"Account-password authentication cannot be enabled while two-factor authentication is enrolled; use an app password instead",
                  "reason_code":"account_dav_password_requires_no_two_factor"},
                 "request_id":"req-1","timestamp":"2026-12-22T00:00:00Z"}
                """.trimIndent()
            )
        )

        val error = client.updateDavPasswordPolicy(true).exceptionOrNull() as ApiError.Client

        assertEquals(409, error.code)
        assertEquals(
            ErrorReasonCode.ACCOUNT_DAV_PASSWORD_REQUIRES_NO_TWO_FACTOR,
            error.reason?.code
        )
    }
}
