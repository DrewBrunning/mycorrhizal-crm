package com.mycorrhizal.crm.network

import com.mycorrhizal.crm.model.MoshiProvider
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Issues #4028/#4051: POST /api/v1/account/reauth/oidc starts the fresh
 * re-authentication a password-less account needs before deleting itself.
 * Bodies mirror backend/controllers/oidc_reauth_controller.go and its
 * OpenAPI OIDCReauthStartInput/Response.
 */
class OidcReauthApiClientTest {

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

    private fun answer(status: Int, body: String) {
        server.enqueue(MockResponse().setResponseCode(status).setBody(body))
    }

    private fun parse(json: String): Any? =
        MoshiProvider.get().adapter(Any::class.java).fromJson(json)

    @Test
    fun `start posts the android client, state and S256 challenge and returns the URL`() =
        runBlocking {
            answer(
                200,
                """{"authorization_url":"https://idp.example.com/auth?state=s1&prompt=login"}"""
            )

            val result = client.startOidcReauth("state-1", "challenge-1")

            assertTrue(result.isSuccess)
            assertEquals(
                "https://idp.example.com/auth?state=s1&prompt=login",
                result.getOrThrow().authorizationUrl
            )
            val request = server.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/v1/account/reauth/oidc", request.path)
            assertEquals(
                mapOf(
                    "client" to "android",
                    "state" to "state-1",
                    "code_challenge" to "challenge-1",
                    "code_challenge_method" to "S256"
                ),
                parse(request.body.readUtf8())
            )
        }

    @Test
    fun `a blank or missing authorization_url is a parse failure`() = runBlocking {
        listOf("""{}""", """{"authorization_url":""}""", """{"authorization_url":"  "}""")
            .forEach { body ->
                answer(200, body)
                val result = client.startOidcReauth("state-1", "challenge-1")
                assertTrue("$body was $result", result.exceptionOrNull() is ApiError.Parse)
            }
    }

    @Test
    fun `an OIDC-disabled 404 and a demo-mode 403 stay client errors`() = runBlocking {
        listOf(
            404 to """{"error":{"code":"NOT_FOUND","message":"Not found"}}""",
            403 to
                """{"error":{"code":"FORBIDDEN","message":"Account deletion is disabled in demo mode","reason_code":"account_deletion_disabled_demo"}}"""
        ).forEach { (status, body) ->
            answer(status, body)
            val error = client.startOidcReauth("state-1", "challenge-1").exceptionOrNull()
            assertTrue("$status was $error", error is ApiError.Client)
            assertEquals(status, (error as ApiError.Client).code)
        }
    }
}
