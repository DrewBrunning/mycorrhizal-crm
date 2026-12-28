package com.mycorrhizal.crm.network

import com.mycorrhizal.crm.model.MoshiProvider
import com.mycorrhizal.crm.model.network.NoteInput
import java.net.InetAddress
import java.net.Socket
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Issue #4320: a queued create reports exactly what is known about its result (ADR 0052). */
class QueuedCreateApiClientTest {

    private lateinit var server: MockWebServer
    private var baseUrl = ""

    @Before
    fun setup() {
        server = MockWebServer()
        server.start(InetAddress.getByName(LOOPBACK), 0)
        baseUrl = "http://$LOOPBACK:${server.port}"
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    private fun client(
        configure: OkHttpClient.Builder.() -> Unit = {},
        timeoutMillis: Long = 10_000
    ): ApiClient {
        val okHttp = NetworkFactory.okHttpClient(
            tokenProvider = { "session-token" },
            baseUrlProvider = { baseUrl }
        ).newBuilder().apply(configure).build()
        return ApiClient(okHttp, MoshiProvider.get(), queuedCreateTimeoutMillis = timeoutMillis)
    }

    private fun send(
        kind: QueuedCreateKind = QueuedCreateKind.NOTE,
        api: ApiClient = client(),
        body: String = BODY,
        key: String = KEY
    ): QueuedCreateOutcome = runBlocking {
        val path = if (kind == QueuedCreateKind.NOTE) "/api/v1/notes" else "/api/v1/activities"
        api.sendQueuedCreate(kind, path, body, key)
    }

    private fun outcomeOf(
        code: Int,
        body: String = "",
        kind: QueuedCreateKind = QueuedCreateKind.NOTE
    ): QueuedCreateOutcome {
        server.enqueue(MockResponse().setResponseCode(code).setBody(body))
        return send(kind)
    }

    private fun envelope(code: String) = """{"error":{"code":"$code","message":"no"}}"""

    private fun nextRequest(): RecordedRequest =
        requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)) { "no request arrived" }

    @Test
    fun `stored bytes are sent unchanged, with the key and the session`() {
        val body = "{ \"date\":\"2026-01-02\",\n\t\"content\" :  \"Zoë — 日本 🍄\"  }"
        repeat(2) {
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"note":{"ID":1}}"""))
            send(body = body)
        }

        val first = nextRequest()
        val second = nextRequest()

        assertArrayEquals(body.toByteArray(Charsets.UTF_8), first.body.readByteArray())
        assertArrayEquals(body.toByteArray(Charsets.UTF_8), second.body.readByteArray())
        for (request in listOf(first, second)) {
            assertEquals("POST", request.method)
            assertEquals("/api/v1/notes", request.path)
            assertEquals(KEY, request.getHeader("Idempotency-Key"))
            assertEquals("Bearer session-token", request.getHeader("Authorization"))
        }
    }

    @Test
    fun `a saved note carries the server's record`() {
        val outcome = outcomeOf(201, """{"note":{"ID":7,"content":"hi"}}""")

        assertEquals(7, (outcome as QueuedCreateOutcome.SavedNote).note.id)
    }

    @Test
    fun `a saved activity carries the server's record`() {
        val outcome =
            outcomeOf(201, """{"activity":{"ID":8}}""", QueuedCreateKind.ACTIVITY)

        assertEquals(8, (outcome as QueuedCreateOutcome.SavedActivity).activity.id)
    }

    @Test
    fun `a 2xx without the saved record is not a success`() {
        val bodies = listOf(
            "<html><body>Sign in to the Wi-Fi</body></html>",
            "",
            "{}",
            "null",
            """{"note":null,"activity":null}""",
            """{"note":{"ID":0},"activity":{"ID":0}}""",
            """{"note":{"content":"x"},"activity":{"title":"x"}}"""
        )
        for (kind in QueuedCreateKind.entries) {
            for (body in bodies) {
                assertEquals("$kind $body", UNCERTAIN, outcomeOf(200, body, kind))
            }
        }
    }

    @Test
    fun `the record of the other kind is not a success`() {
        assertEquals(UNCERTAIN, outcomeOf(201, """{"activity":{"ID":8}}"""))
        assertEquals(
            UNCERTAIN,
            outcomeOf(201, """{"note":{"ID":7}}""", QueuedCreateKind.ACTIVITY)
        )
    }

    @Test
    fun `a redirect is not followed`() {
        for (code in listOf(301, 302, 303, 307, 308)) {
            server.enqueue(
                MockResponse().setResponseCode(code).setHeader("Location", server.url("/other"))
            )
            val before = server.requestCount

            assertEquals("$code", UNCERTAIN, send())
            assertEquals("$code", before + 1, server.requestCount)
        }
    }

    @Test
    fun `a 5xx is a server error with or without the envelope, sent once`() {
        val uncertain = QueuedCreateOutcome.Uncertain(serverError = true)

        assertEquals(uncertain, outcomeOf(500, envelope("INTERNAL_ERROR")))
        assertEquals(uncertain, outcomeOf(502, "bad gateway"))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `a 4xx without the envelope is not a refusal`() {
        val bodies = listOf(
            "page not found",
            "",
            "{}",
            """{"error":"locked","message":"later"}""",
            """{"error":{"message":"no code"}}""",
            envelope(" ")
        )
        for (code in listOf(401, 404, 409, 422, 429)) {
            for (body in bodies) {
                assertEquals("$code $body", UNCERTAIN, outcomeOf(code, body))
            }
        }
    }

    @Test
    fun `the server's answers about the key and the session are told apart`() {
        assertEquals(
            QueuedCreateOutcome.InProgress,
            outcomeOf(409, envelope("IDEMPOTENCY_IN_PROGRESS"))
        )
        assertEquals(
            QueuedCreateOutcome.ResultUnavailable,
            outcomeOf(409, envelope("IDEMPOTENCY_RESULT_UNAVAILABLE"))
        )
        assertEquals(QueuedCreateOutcome.Unauthorized, outcomeOf(401, envelope("UNAUTHORIZED")))
        assertEquals(QueuedCreateOutcome.RetryLater, outcomeOf(429, envelope("RATE_LIMITED")))
    }

    @Test
    fun `a reused key is a refusal that says so`() {
        val outcome = outcomeOf(422, envelope("IDEMPOTENCY_KEY_REUSED"))

        assertTrue((outcome as QueuedCreateOutcome.Refused).keyReused)
        assertEquals("IDEMPOTENCY_KEY_REUSED", (outcome.error as ApiError.Client).errorCode)
    }

    @Test
    fun `any other 4xx with the envelope is a refusal`() {
        val answers = listOf(
            400 to "VALIDATION_ERROR",
            403 to "FORBIDDEN",
            404 to "NOT_FOUND",
            409 to "CONFLICT",
            422 to "VALIDATION_ERROR"
        )
        for ((code, errorCode) in answers) {
            val outcome = outcomeOf(code, envelope(errorCode)) as QueuedCreateOutcome.Refused

            assertEquals("$code", false, outcome.keyReused)
            val error = outcome.error as ApiError.Client
            assertEquals(code, error.code)
            assertEquals(errorCode, error.errorCode)
            assertEquals("no", error.body)
        }
    }

    @Test
    fun `no server listening is not transmitted`() {
        server.shutdown()

        assertEquals(QueuedCreateOutcome.NotTransmitted, send())
    }

    @Test
    fun `an unknown host is not transmitted`() {
        val api = client({ dns(Dns { throw UnknownHostException(it) }) })
        baseUrl = "http://unknown.test:${server.port}"

        assertEquals(QueuedCreateOutcome.NotTransmitted, send(api = api))
    }

    @Test
    fun `a TLS failure is not transmitted`() {
        server.enqueue(MockResponse().setBody("plain HTTP"))
        baseUrl = "https://$LOOPBACK:${server.port}"

        assertEquals(QueuedCreateOutcome.NotTransmitted, send())
    }

    @Test
    fun `a write refused for an archived profile is not transmitted`() {
        val okHttp = NetworkFactory.okHttpClient(
            tokenProvider = { "session-token" },
            baseUrlProvider = { baseUrl },
            archivedProfileProvider = { true }
        )

        val outcome = send(api = ApiClient(okHttp, MoshiProvider.get()))

        assertEquals(QueuedCreateOutcome.NotTransmitted, outcome)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a key that cannot be a header is not transmitted`() {
        assertEquals(QueuedCreateOutcome.NotTransmitted, send(key = "bad\nkey"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a connection dropped after the request is uncertain`() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))

        assertEquals(UNCERTAIN, send())
        nextRequest()
    }

    @Test
    fun `no answer before the call timeout is uncertain`() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))

        assertEquals(UNCERTAIN, send(api = client(timeoutMillis = 500)))
        nextRequest()
    }

    @Test
    fun `an answer cut off mid-body keeps what its status says`() {
        fun cutOff(code: Int) = MockResponse()
            .setResponseCode(code)
            .setBody("""{"note":{"ID":1,"content":"long enough to be cut in half"}}""")
            .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
        server.enqueue(cutOff(201))
        server.enqueue(cutOff(500))

        assertEquals(UNCERTAIN, send())
        assertEquals(QueuedCreateOutcome.Uncertain(serverError = true), send())
    }

    @Test
    fun `a sent request stays uncertain when the retry on another route cannot connect`() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        val connections = AtomicInteger()
        baseUrl = "http://two-routes.test:${server.port}"
        val api = client({
            // Nothing listens on the second address, so the final error is a refused connection.
            dns(Dns { listOf(InetAddress.getByName(LOOPBACK), InetAddress.getByName("127.0.0.2")) })
            socketFactory(CountingSocketFactory(connections))
        })

        assertEquals(UNCERTAIN, send(api = api))
        assertEquals("the second route was not tried", 2, connections.get())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `the note creates send a key only when given one`() {
        val api = client()
        val input = NoteInput(content = "hi", date = "2026-01-02T00:00:00Z")
        repeat(4) {
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"note":{"ID":1}}"""))
        }

        runBlocking {
            api.createNote(3, input).getOrThrow()
            api.createNote(3, input, idempotencyKey = "k1").getOrThrow()
            api.createUnassignedNote(input).getOrThrow()
            api.createUnassignedNote(input, idempotencyKey = "k2").getOrThrow()
        }

        assertNull(nextRequest().getHeader("Idempotency-Key"))
        assertEquals("k1", nextRequest().getHeader("Idempotency-Key"))
        assertNull(nextRequest().getHeader("Idempotency-Key"))
        assertEquals("k2", nextRequest().getHeader("Idempotency-Key"))
    }

    private class CountingSocketFactory(private val count: AtomicInteger) : SocketFactory() {
        private val delegate = getDefault()

        override fun createSocket(): Socket = delegate.createSocket().also {
            count.incrementAndGet()
        }

        override fun createSocket(host: String, port: Int): Socket =
            delegate.createSocket(host, port)

        override fun createSocket(
            host: String,
            port: Int,
            localHost: InetAddress,
            localPort: Int
        ): Socket = delegate.createSocket(host, port, localHost, localPort)

        override fun createSocket(host: InetAddress, port: Int): Socket =
            delegate.createSocket(host, port)

        override fun createSocket(
            address: InetAddress,
            port: Int,
            localAddress: InetAddress,
            localPort: Int
        ): Socket = delegate.createSocket(address, port, localAddress, localPort)
    }

    private companion object {
        const val LOOPBACK = "127.0.0.1"
        const val KEY = "3f2b6c1e-key"
        const val BODY = """{"content":"hi"}"""
        val UNCERTAIN = QueuedCreateOutcome.Uncertain(serverError = false)
    }
}
