package com.mycorrhizal.crm.network

import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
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
}
