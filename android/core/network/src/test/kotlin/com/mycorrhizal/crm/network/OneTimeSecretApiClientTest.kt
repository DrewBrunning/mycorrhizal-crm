package com.mycorrhizal.crm.network

import com.mycorrhizal.crm.model.MoshiProvider
import com.mycorrhizal.crm.model.network.ApiTokenInput
import com.mycorrhizal.crm.model.network.WebhookInput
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
 * Issue #4039: calls whose answer is the only copy of a secret are sent once. OkHttp's own recovery
 * resends a request when a reused connection drops without an answer, which would leave an extra
 * live credential (or replace the codes just issued) that nobody was shown.
 */
class OneTimeSecretApiClientTest {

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

    private fun assertSentOnce(write: suspend () -> Result<Any>) {
        answer("""{"tokens":[]}""")
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        // What a resend would get.
        answer("""{}""", 201)
        runBlocking { client.listApiTokens() }.getOrThrow()

        val result = runBlocking { write() }

        assertTrue("was $result", result.exceptionOrNull() is ApiError.Network)
        assertEquals("sent more than once", 2, server.requestCount)
    }

    @Test
    fun `creating an API token is sent once`() =
        assertSentOnce { client.createApiToken(ApiTokenInput(name = "A", scope = "full")) }

    @Test
    fun `rotating an API token is sent once`() = assertSentOnce { client.rotateApiToken(1) }

    @Test
    fun `creating a webhook is sent once`() = assertSentOnce {
        client.createWebhook(
            WebhookInput(
                name = "A",
                url = "https://example.com/hook",
                events = listOf("contact.created"),
                isActive = true
            )
        )
    }

    @Test
    fun `enrolling a device grant is sent once`() =
        assertSentOnce { client.createDeviceGrant("Pixel", "password", "123456") }

    @Test
    fun `confirming two-factor is sent once`() =
        assertSentOnce { client.confirmTwoFactor("123456") }

    @Test
    fun `regenerating recovery codes is sent once`() =
        assertSentOnce { client.regenerateRecoveryCodes(code = "123456") }

    @Test
    fun `finishing a passkey registration is sent once`() =
        assertSentOnce { client.webauthnRegisterFinish("""{"id":"x"}""") }

    @Test
    fun `disabling two-factor is sent once`() = assertSentOnce { client.disableTwoFactor("123456") }

    @Test
    fun `removing a passkey with a code is sent once`() =
        assertSentOnce { client.deleteWebAuthnCredential("1", "123456") }

    @Test
    fun `removing a passkey with an assertion is sent once`() =
        assertSentOnce { client.deleteWebAuthnCredentialWithAssertion("1", """{"id":"x"}""") }

    @Test
    fun `exchanging an OIDC native code is sent once`() =
        assertSentOnce { client.exchangeOidcNativeCode("code", "verifier") }

    @Test
    fun `completing a two-factor login is sent once`() =
        assertSentOnce { client.complete2faLogin("123456", "pending") }

    @Test
    fun `setting up two-factor with a proof is sent once`() =
        assertSentOnce { client.setupTwoFactor(code = "123456") }

    @Test
    fun `beginning a passkey registration with a proof is sent once`() =
        assertSentOnce { client.webauthnRegisterBegin(code = "123456") }

    @Test
    fun `finishing a passkey login is sent once`() =
        assertSentOnce { client.webauthnLoginFinish("""{"id":"x"}""", "pending") }

    @Test
    fun `finishing a passwordless passkey login is sent once`() =
        assertSentOnce { client.webauthnPasswordlessLoginFinish("ceremony", """{"id":"x"}""") }
}
