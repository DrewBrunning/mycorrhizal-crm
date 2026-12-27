package com.mycorrhizal.crm.testing

import com.mycorrhizal.crm.model.MoshiProvider
import com.mycorrhizal.crm.model.network.ContactRecordResponse
import com.squareup.moshi.JsonReader
import java.io.Closeable
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer

/**
 * Issue #4189: a read-only stand-in for the Go backend, for tests that need only the app and
 * predictable answers. It listens on 127.0.0.1 from construction until [close].
 *
 * Reads are answered from the spec-generated contract fixtures
 * (`/testdata/contract-fixtures`, packaged as resources by this module), and only
 * `POST /login`, `POST /logout` and `GET /users/me` are written here. Writes are not
 * simulated: every other method and path answers 501 with the error envelope.
 *
 * The only contact with a detail, notes and reminders is the one in `contact-detail.json`.
 */
class MockApiServer : Closeable {

    /** What [override] answers with instead of the fixture. */
    sealed interface Reply {
        data class Status(val code: Int, val body: String = errorEnvelope(code)) : Reply

        /** The request is read, then the socket closes with no response. */
        data object DroppedConnection : Reply
    }

    /** [path] carries no query string. */
    data class ReceivedRequest(val method: String, val path: String, val body: String)

    private val overrides = ConcurrentHashMap<String, Reply>()
    private val received = CopyOnWriteArrayList<ReceivedRequest>()
    private val server = MockWebServer()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = respond(request)
        }
        server.start(InetAddress.getByName(HOST), 0)
    }

    /** The server URL to configure in the app, without a trailing slash. */
    val url: String = "http://$HOST:${server.port}"

    /** Every request received so far, oldest first. */
    val requests: List<ReceivedRequest> get() = received.toList()

    /** Replaces the answer for [method] on [path] (no query string) until [removeOverride]. */
    fun override(method: String, path: String, reply: Reply) {
        overrides["$method $path"] = reply
    }

    fun removeOverride(method: String, path: String) {
        overrides.remove("$method $path")
    }

    override fun close() = server.shutdown()

    private fun respond(request: RecordedRequest): MockResponse {
        val method = request.method.orEmpty()
        val path = request.path.orEmpty().substringBefore('?')
        received += ReceivedRequest(method, path, request.body.readUtf8())
        val key = "$method $path"
        return when (val reply = overrides[key]) {
            is Reply.Status -> json(reply.code, reply.body)

            Reply.DroppedConnection ->
                MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)

            null -> routes[key]?.invoke() ?: json(NOT_IMPLEMENTED, errorEnvelope(NOT_IMPLEMENTED))
        }
    }

    private val routes: Map<String, () -> MockResponse> by lazy { buildRoutes() }

    private fun buildRoutes(): Map<String, () -> MockResponse> {
        val contact = contactRecord()
        val id = checkNotNull(
            MoshiProvider.get().adapter(ContactRecordResponse::class.java).fromJson(contact)
        ).id
        val contactPath = "$API/contacts/$id"
        val fixtures = mapOf(
            "/health" to "health.json",
            "$API/health" to "health.json",
            "$API/dashboard" to "dashboard.json",
            "$API/contacts" to "contacts-list.json",
            "$API/contacts/counts" to "contact-counts.json",
            "$contactPath/detail" to "contact-detail.json",
            "$contactPath/notes" to "contact-notes.json",
            "$contactPath/reminders" to "contact-reminders.json",
            "$API/notes" to "notes-list.json",
            "$API/reminders" to "reminders-list.json",
            "$API/activities" to "activities-list.json",
            "$API/circles" to "circles-list.json",
            "$API/tags" to "tags-list.json",
            "$API/households" to "households-list.json",
            "$API/entities" to "entities-list.json",
            "$API/graph" to "graph.json",
            "$API/graph/connections" to "graph-connections.json",
            "$API/search" to "search.json",
            "$API/life-events" to "life-events-list.json"
        )
        val reads = fixtures.entries.associate { (path, name) ->
            "GET $path" to { json(OK, fixture(name)) }
        }
        return reads + mapOf(
            "GET $contactPath" to { json(OK, contact) },
            "GET $API/users/me" to { json(OK, USER) },
            "POST $API/login" to {
                json(OK, "{}").addHeader("Set-Cookie", "auth_token=mock-token; Path=/; HttpOnly")
            },
            "POST $API/logout" to { json(OK, """{"message":"Logged out"}""") }
        )
    }

    /** The `contact` object of the composite detail fixture: what `GET /contacts/{id}` returns. */
    private fun contactRecord(): String {
        val reader = JsonReader.of(Buffer().writeUtf8(fixture("contact-detail.json")))
        reader.beginObject()
        while (reader.hasNext()) {
            if (reader.nextName() == "contact") return reader.nextSource().use { it.readUtf8() }
            reader.skipValue()
        }
        error("contact-detail.json has no contact")
    }

    private fun fixture(name: String): String =
        checkNotNull(javaClass.classLoader?.getResourceAsStream(name)) {
            "missing contract fixture $name"
        }.bufferedReader().use { it.readText() }

    private fun json(code: Int, body: String): MockResponse = MockResponse()
        .setResponseCode(code)
        .setHeader("Content-Type", "application/json")
        .setBody(body)

    private companion object {
        const val HOST = "127.0.0.1"
        const val API = "/api/v1"
        const val OK = 200
        const val NOT_IMPLEMENTED = 501
        const val USER = """{"id":1,"username":"mock","email":"mock@example.com","has_password":true}"""
    }
}

private fun errorEnvelope(code: Int): String {
    val name = if (code == 501) "NOT_IMPLEMENTED" else "MOCK_ERROR"
    return """{"error":{"code":"$name","message":"Mock server answered $code"}}"""
}
