package com.mycorrhizal.crm.network

import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.BufferedSink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class RetryInterceptorTest {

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

    @Test
    fun `retries a 500 response for GET requests`() {
        val interceptor = RetryInterceptor(maxRetries = 2, baseDelayMs = 1)
        val client = OkHttpClient.Builder().addInterceptor(interceptor).build()
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

        val response = client.newCall(Request.Builder().url(server.url("/x")).build()).execute()

        assertEquals(200, response.code)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `does not retry a POST request on 500`() {
        val interceptor = RetryInterceptor(maxRetries = 2, baseDelayMs = 1)
        val client = OkHttpClient.Builder().addInterceptor(interceptor).build()
        server.enqueue(MockResponse().setResponseCode(500))

        val response = client.newCall(
            Request.Builder().url(
                server.url("/x")
            ).post("{}".toRequestBody()).build()
        ).execute()

        assertEquals(500, response.code)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `gives up after maxRetries for a persistent 500`() {
        val interceptor = RetryInterceptor(maxRetries = 2, baseDelayMs = 1)
        val client = OkHttpClient.Builder().addInterceptor(interceptor).build()
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(500))

        val response = client.newCall(Request.Builder().url(server.url("/x")).build()).execute()

        assertEquals(500, response.code)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `does not retry a 4xx response`() {
        val interceptor = RetryInterceptor(maxRetries = 3, baseDelayMs = 1)
        val client = OkHttpClient.Builder().addInterceptor(interceptor).build()
        server.enqueue(MockResponse().setResponseCode(404))

        val response = client.newCall(Request.Builder().url(server.url("/x")).build()).execute()

        assertEquals(404, response.code)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `network error is retried for GET`() {
        val interceptor = RetryInterceptor(maxRetries = 2, baseDelayMs = 1)
        val attempts = AtomicInteger()
        // Sits behind RetryInterceptor, so it sees every attempt that reaches the network.
        val counter = Interceptor { chain ->
            attempts.incrementAndGet()
            chain.proceed(chain.request())
        }
        val client = OkHttpClient.Builder()
            .addInterceptor(interceptor)
            .addInterceptor(counter)
            .callTimeout(2, TimeUnit.SECONDS)
            .build()
        server.shutdown() // force a connection error on every attempt

        try {
            client.newCall(Request.Builder().url("http://127.0.0.1:1/x").build()).execute()
            fail("expected an IOException after exhausting retries")
        } catch (_: IOException) {
            // expected
        }

        assertEquals(1 + 2, attempts.get())
    }

    @Test
    fun `does not retry a PUT carrying If-Match on 502`() {
        val client = OkHttpClient.Builder()
            .addInterceptor(RetryInterceptor(maxRetries = 2, baseDelayMs = 1)).build()
        server.enqueue(MockResponse().setResponseCode(502))
        server.enqueue(MockResponse().setResponseCode(200))

        val response = client.newCall(
            Request.Builder().url(server.url("/x")).header("If-Match", "\"v1\"")
                .put("{}".toRequestBody()).build()
        ).execute()

        assertEquals(502, response.code)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `retries a DELETE without If-Match on 500`() {
        val client = OkHttpClient.Builder()
            .addInterceptor(RetryInterceptor(maxRetries = 2, baseDelayMs = 1)).build()
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(204))

        val response = client.newCall(
            Request.Builder().url(server.url("/x")).delete().build()
        ).execute()

        assertEquals(204, response.code)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `does not retry the tagged account deletion on 5xx`() {
        val client = OkHttpClient.Builder()
            .addInterceptor(RetryInterceptor(maxRetries = 2, baseDelayMs = 1)).build()
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(200))

        val response = client.newCall(
            Request.Builder().url(server.url("/api/v1/account"))
                .delete("{}".toRequestBody())
                .tag(AccountDeletionRequestTag::class.java, AccountDeletionRequestTag)
                .build()
        ).execute()

        assertEquals(500, response.code)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `does not retry the tagged account deletion on a network error`() {
        val attempts = AtomicInteger()
        val reset = Interceptor {
            attempts.incrementAndGet()
            throw IOException("reset")
        }
        val client = OkHttpClient.Builder()
            .addInterceptor(RetryInterceptor(maxRetries = 3, baseDelayMs = 1))
            .addInterceptor(reset)
            .build()

        try {
            client.newCall(
                Request.Builder().url(server.url("/api/v1/account"))
                    .delete("{}".toRequestBody())
                    .tag(AccountDeletionRequestTag::class.java, AccountDeletionRequestTag)
                    .build()
            ).execute()
            fail("expected an IOException")
        } catch (_: IOException) {
            // expected
        }

        assertEquals(1, attempts.get())
    }

    @Test
    fun `does not retry a 429`() {
        val client = OkHttpClient.Builder()
            .addInterceptor(RetryInterceptor(maxRetries = 2, baseDelayMs = 1)).build()
        server.enqueue(MockResponse().setResponseCode(429))
        server.enqueue(MockResponse().setResponseCode(200))

        val response = client.newCall(Request.Builder().url(server.url("/x")).build()).execute()

        assertEquals(429, response.code)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `does not retry a cancelled call after a failure`() {
        val attempts = AtomicInteger()
        lateinit var call: okhttp3.Call
        // Behind RetryInterceptor: counts attempts, cancels the call and fails like a dropped socket.
        val thrower = Interceptor { chain ->
            attempts.incrementAndGet()
            call.cancel()
            throw IOException("Canceled")
        }
        val client = OkHttpClient.Builder()
            .addInterceptor(RetryInterceptor(maxRetries = 3, baseDelayMs = 1))
            .addInterceptor(thrower)
            .build()
        call = client.newCall(Request.Builder().url(server.url("/x")).build())

        try {
            call.execute()
            fail("expected an IOException")
        } catch (_: IOException) {
            // expected
        }

        assertEquals(1, attempts.get())
    }

    @Test
    fun `stops retrying when the thread is interrupted during backoff`() {
        val attempts = AtomicInteger()
        val thrower = Interceptor {
            attempts.incrementAndGet()
            throw IOException("boom")
        }
        val client = OkHttpClient.Builder()
            .addInterceptor(RetryInterceptor(maxRetries = 3, baseDelayMs = 10_000))
            .addInterceptor(thrower)
            .build()

        Thread.currentThread().interrupt()
        try {
            client.newCall(Request.Builder().url(server.url("/x")).build()).execute()
            fail("expected an IOException")
        } catch (_: IOException) {
            // expected
        } finally {
            Thread.interrupted() // clear the flag for later tests
        }

        assertEquals(1, attempts.get())
    }

    @Test
    fun `does not retry a 5xx response once the call was cancelled`() {
        val attempts = AtomicInteger()
        lateinit var call: okhttp3.Call
        // Behind RetryInterceptor: cancels the call, then hands back a real 503 response.
        val canceller = Interceptor { chain ->
            attempts.incrementAndGet()
            call.cancel()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(503).message("unavailable").body("".toResponseBody()).build()
        }
        val client = OkHttpClient.Builder()
            .addInterceptor(RetryInterceptor(maxRetries = 3, baseDelayMs = 1))
            .addInterceptor(canceller)
            .build()
        call = client.newCall(Request.Builder().url(server.url("/x")).build())

        // OkHttp itself reports a cancelled call as an IOException once the chain unwinds; what
        // matters here is that RetryInterceptor did not send a second request first.
        try {
            call.execute()
        } catch (_: IOException) {
            // expected for a cancelled call
        }

        assertEquals(1, attempts.get())
    }

    @Test
    fun `a failed non-cancelled call is still retried after the cancel checks`() {
        val attempts = AtomicInteger()
        val flaky = Interceptor { chain ->
            if (attempts.incrementAndGet() == 1) throw IOException("reset")
            chain.proceed(chain.request())
        }
        val client = OkHttpClient.Builder()
            .addInterceptor(RetryInterceptor(maxRetries = 2, baseDelayMs = 1))
            .addInterceptor(flaky)
            .build()
        server.enqueue(MockResponse().setResponseCode(200))

        val response = client.newCall(Request.Builder().url(server.url("/x")).build()).execute()

        assertEquals(200, response.code)
        assertEquals(2, attempts.get())
    }

    @Test
    fun `a network error is not retried for a POST or a conditional PUT`() {
        for (build in listOf<(Request.Builder) -> Request.Builder>(
            { it.post("{}".toRequestBody()) },
            { it.header("If-Match", "\"v1\"").put("{}".toRequestBody()) }
        )) {
            val attempts = AtomicInteger()
            val reset = Interceptor {
                attempts.incrementAndGet()
                throw IOException("reset")
            }
            val client = OkHttpClient.Builder()
                .addInterceptor(RetryInterceptor(maxRetries = 3, baseDelayMs = 1))
                .addInterceptor(reset)
                .build()

            try {
                client.newCall(build(Request.Builder().url(server.url("/x"))).build()).execute()
                fail("expected an IOException")
            } catch (_: IOException) {
                // expected
            }

            assertEquals(1, attempts.get())
        }
    }

    @Test
    fun `a status above the 5xx range is not retried`() {
        val attempts = AtomicInteger()
        val odd = Interceptor { chain ->
            attempts.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(600).message("odd").body("".toResponseBody()).build()
        }
        val client = OkHttpClient.Builder()
            .addInterceptor(RetryInterceptor(maxRetries = 3, baseDelayMs = 1))
            .addInterceptor(odd)
            .build()

        val response = client.newCall(Request.Builder().url(server.url("/x")).build()).execute()

        assertEquals(600, response.code)
        assertEquals(1, attempts.get())
    }

    @Test
    fun `does not retry a one-shot DELETE request on a network error`() {
        val attempts = AtomicInteger()
        val client = OkHttpClient.Builder()
            .addInterceptor(RetryInterceptor(maxRetries = 3, baseDelayMs = 1))
            .addInterceptor(
                Interceptor {
                    attempts.incrementAndGet()
                    throw IOException("dropped")
                }
            )
            .build()

        assertThrows(IOException::class.java) { client.newCall(oneShotDelete()).execute() }

        assertEquals(1, attempts.get())
    }

    @Test
    fun `does not retry a one-shot DELETE request answered with 502`() {
        val client = OkHttpClient.Builder()
            .addInterceptor(RetryInterceptor(maxRetries = 3, baseDelayMs = 1))
            .build()
        server.enqueue(MockResponse().setResponseCode(502))
        server.enqueue(MockResponse().setResponseCode(200))

        val response = client.newCall(oneShotDelete()).execute()

        assertEquals(502, response.code)
        assertEquals(1, server.requestCount)
    }

    private fun oneShotDelete(): Request = Request.Builder()
        .url(server.url("/x"))
        .delete(
            object : RequestBody() {
                override fun contentType() = null
                override fun writeTo(sink: BufferedSink) {
                    sink.writeUtf8("{}")
                }
                override fun isOneShot() = true
            }
        )
        .build()
}
