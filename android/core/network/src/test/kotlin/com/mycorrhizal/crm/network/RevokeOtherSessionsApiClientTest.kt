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
 * Issue #3896: `DELETE /sessions`, "sign out everywhere else". Bodies are what `RevokeOtherSessions`
 * in backend/controllers/session_controller.go answers. TC numbers are the ticket's.
 */
class RevokeOtherSessionsApiClientTest {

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

    private fun answer(revoked: Int) = server.enqueue(
        MockResponse().setBody("""{"message":"Other sessions revoked","revoked":$revoked}""")
    )

    @Test
    fun `TC1 revoking the others sends DELETE sessions without a body and returns the count`() =
        runBlocking {
            answer(revoked = 2)

            val result = client.revokeOtherSessions()

            assertEquals(2, result.getOrThrow())
            val request = server.takeRequest()
            assertEquals("DELETE", request.method)
            assertEquals("/api/v1/sessions", request.path)
            assertEquals("", request.body.readUtf8())
        }

    @Test
    fun `a count of 0 is a success`() = runBlocking {
        answer(revoked = 0)

        assertEquals(0, client.revokeOtherSessions().getOrThrow())
    }

    @Test
    fun `a server error is a failure, not a count`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(500)
                .setBody("""{"error":{"code":"DATABASE_ERROR","message":"boom"}}""")
        )

        val error = client.revokeOtherSessions().exceptionOrNull()

        assertTrue("was $error", error is ApiError.Server)
        assertEquals(500, (error as ApiError.Server).code)
    }
}
