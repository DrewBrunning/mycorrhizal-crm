package com.mycorrhizal.crm.network

import okhttp3.OkHttp
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ClientVersionInterceptorTest {

    private lateinit var server: MockWebServer

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    private fun interceptor(version: String?): ClientVersionInterceptor = ClientVersionInterceptor(
        versionProvider = ClientVersionProvider { version },
        baseUrlProvider = BaseUrlProvider { server.url("/").toString().trimEnd('/') }
    )

    @Test
    fun `adds the X-Client-Version header when a version is available`() {
        val client = OkHttpClient.Builder().addInterceptor(interceptor("0.6.10")).build()
        server.enqueue(MockResponse().setResponseCode(200))

        client.newCall(Request.Builder().url(server.url("/test")).build()).execute()

        val recorded = server.takeRequest()
        assertEquals("0.6.10", recorded.getHeader(ClientVersionInterceptor.CLIENT_VERSION_HEADER))
    }

    @Test
    fun `omits the header when no version is available`() {
        val client = OkHttpClient.Builder().addInterceptor(interceptor(null)).build()
        server.enqueue(MockResponse().setResponseCode(200))

        client.newCall(Request.Builder().url(server.url("/test")).build()).execute()

        val recorded = server.takeRequest()
        assertNull(recorded.getHeader(ClientVersionInterceptor.CLIENT_VERSION_HEADER))
    }

    @Test
    fun `omits the header when the version is blank rather than sending an invalid value`() {
        val client = OkHttpClient.Builder().addInterceptor(interceptor("  ")).build()
        server.enqueue(MockResponse().setResponseCode(200))

        client.newCall(Request.Builder().url(server.url("/test")).build()).execute()

        val recorded = server.takeRequest()
        assertNull(recorded.getHeader(ClientVersionInterceptor.CLIENT_VERSION_HEADER))
    }

    @Test
    fun `does not overwrite an existing header`() {
        val client = OkHttpClient.Builder().addInterceptor(interceptor("0.6.10")).build()
        server.enqueue(MockResponse().setResponseCode(200))

        val request = Request.Builder()
            .url(server.url("/test"))
            .header(ClientVersionInterceptor.CLIENT_VERSION_HEADER, "0.1.0")
            .build()
        client.newCall(request).execute()

        val recorded = server.takeRequest()
        assertEquals("0.1.0", recorded.getHeader(ClientVersionInterceptor.CLIENT_VERSION_HEADER))
    }

    @Test
    fun `omits the header when the request targets a different host`() {
        // Coil reuses this client for external image hosts; the app version
        // must not leak to a host other than the configured server.
        val interceptor = ClientVersionInterceptor(
            versionProvider = ClientVersionProvider { "0.6.10" },
            baseUrlProvider = BaseUrlProvider { "https://configured.example.com" }
        )
        val client = OkHttpClient.Builder().addInterceptor(interceptor).build()
        server.enqueue(MockResponse().setResponseCode(200))

        client.newCall(Request.Builder().url(server.url("/x")).build()).execute()

        val recorded = server.takeRequest()
        assertNull(recorded.getHeader(ClientVersionInterceptor.CLIENT_VERSION_HEADER))
    }

    @Test
    fun `omits the header when the base url is not configured`() {
        val interceptor = ClientVersionInterceptor(
            versionProvider = ClientVersionProvider { "0.6.10" },
            baseUrlProvider = BaseUrlProvider { "" }
        )
        val client = OkHttpClient.Builder().addInterceptor(interceptor).build()
        server.enqueue(MockResponse().setResponseCode(200))

        client.newCall(Request.Builder().url(server.url("/x")).build()).execute()

        val recorded = server.takeRequest()
        assertNull(recorded.getHeader(ClientVersionInterceptor.CLIENT_VERSION_HEADER))
    }

    @Test
    fun `NetworkFactory wires the header provider into the built client`() {
        val client = NetworkFactory.okHttpClient(
            tokenProvider = TokenProvider { null },
            baseUrlProvider = BaseUrlProvider { server.url("/").toString().trimEnd('/') },
            clientVersionProvider = ClientVersionProvider { "0.6.10" }
        )
        server.enqueue(MockResponse().setResponseCode(200))

        client.newCall(Request.Builder().url(server.url("/health")).build()).execute()

        val recorded = server.takeRequest()
        assertEquals("0.6.10", recorded.getHeader(ClientVersionInterceptor.CLIENT_VERSION_HEADER))
    }

    // Issue #4025: without its own User-Agent every session is "okhttp/x" and
    // the Active sessions lists show "Unknown device".

    private fun userAgentSent(
        version: String?,
        release: String? = "16",
        configure: Request.Builder.() -> Unit = {}
    ): String? {
        val client = OkHttpClient.Builder()
            .addInterceptor(
                ClientVersionInterceptor(
                    versionProvider = ClientVersionProvider { version },
                    baseUrlProvider = BaseUrlProvider { server.url("/").toString().trimEnd('/') },
                    androidRelease = { release }
                )
            )
            .build()
        server.enqueue(MockResponse().setResponseCode(200))

        client.newCall(Request.Builder().url(server.url("/test")).apply(configure).build())
            .execute()

        return server.takeRequest().getHeader("User-Agent")
    }

    @Test
    fun `sends the app name, app version and Android version as the User-Agent`() {
        assertEquals("Mycorrhizal/1.10.0 (Android 16)", userAgentSent("1.10.0"))
    }

    @Test
    fun `names the platform when the Android version is unavailable`() {
        assertEquals("Mycorrhizal/1.10.0 (Android)", userAgentSent("1.10.0", release = null))
        assertEquals("Mycorrhizal/1.10.0 (Android)", userAgentSent("1.10.0", release = " "))
    }

    @Test
    fun `drops characters a header cannot carry rather than failing the request`() {
        assertEquals(
            "Mycorrhizal/1.10.0 (Android 16)",
            userAgentSent("1.10.0", release = "16\u00e9\n")
        )
    }

    @Test
    fun `leaves a caller's own User-Agent alone`() {
        assertEquals("custom/1", userAgentSent("1.10.0") { header("User-Agent", "custom/1") })
    }

    @Test
    fun `does not identify the app when no version is available`() {
        assertEquals("okhttp/${OkHttp.VERSION}", userAgentSent(null))
    }

    @Test
    fun `does not identify the app to a different host`() {
        val client = OkHttpClient.Builder()
            .addInterceptor(
                ClientVersionInterceptor(
                    versionProvider = ClientVersionProvider { "1.10.0" },
                    baseUrlProvider = BaseUrlProvider { "https://configured.example.com" },
                    androidRelease = { "16" }
                )
            )
            .build()
        server.enqueue(MockResponse().setResponseCode(200))

        client.newCall(Request.Builder().url(server.url("/x")).build()).execute()

        assertEquals("okhttp/${OkHttp.VERSION}", server.takeRequest().getHeader("User-Agent"))
    }

    @Test
    fun `NetworkFactory sends the User-Agent on a device-grant exchange`() {
        val client = NetworkFactory.okHttpClient(
            tokenProvider = TokenProvider { null },
            baseUrlProvider = BaseUrlProvider { server.url("/").toString().trimEnd('/') },
            clientVersionProvider = ClientVersionProvider { "1.10.0" }
        )
        server.enqueue(MockResponse().setResponseCode(200))

        client.newCall(
            Request.Builder().url(server.url("/api/v1/auth/device-grant/exchange"))
                .post("{}".toRequestBody()).build()
        ).execute()

        val userAgent = server.takeRequest().getHeader("User-Agent").orEmpty()
        assertTrue(userAgent, userAgent.startsWith("Mycorrhizal/1.10.0 (Android"))
    }

    @Test
    fun `adds no headers to the same host on another port`() {
        val otherPort = server.url("/").newBuilder().port(server.port + 1).build()
        assertNoHeadersWhenConfiguredAs(otherPort.toString())
    }

    @Test
    fun `adds no headers to the same host on another scheme`() {
        val otherScheme = server.url("/").newBuilder().scheme("https").port(server.port).build()
        assertNoHeadersWhenConfiguredAs(otherScheme.toString())
    }

    private fun assertNoHeadersWhenConfiguredAs(baseUrl: String) {
        val client = OkHttpClient.Builder()
            .addInterceptor(
                ClientVersionInterceptor(
                    versionProvider = ClientVersionProvider { "0.6.10" },
                    baseUrlProvider = BaseUrlProvider { baseUrl }
                )
            )
            .build()
        server.enqueue(MockResponse().setResponseCode(200))

        client.newCall(Request.Builder().url(server.url("/test")).build()).execute()

        val recorded = server.takeRequest()
        assertNull(recorded.getHeader(ClientVersionInterceptor.CLIENT_VERSION_HEADER))
        assertEquals("okhttp/${OkHttp.VERSION}", recorded.getHeader("User-Agent"))
    }
}
