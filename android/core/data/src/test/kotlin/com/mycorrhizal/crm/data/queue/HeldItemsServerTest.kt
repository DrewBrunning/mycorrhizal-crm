package com.mycorrhizal.crm.data.queue

import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.AuthInterceptor
import com.mycorrhizal.crm.network.BaseUrlInterceptor
import com.mycorrhizal.crm.network.NetworkFactory
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Issue #4327: a profile's address is edited from server A to server B. B receives no create
 * until the user releases the item.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HeldItemsServerTest {

    private val h = QueueEngineHarness()
    private val serverA = MockWebServer()
    private val serverB = MockWebServer()
    private val creates = mutableListOf<RecordedRequest>()

    private val api = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse =
            if (request.method == "POST") {
                creates += request
                MockResponse().setResponseCode(201)
                    .setBody("""{"message":"ok","note":{"ID":7,"content":"hello"}}""")
            } else {
                MockResponse().setBody("""{"status":"ok","idempotency_retention_hours":24}""")
            }
    }

    private val client = ApiClient(
        OkHttpClient.Builder()
            .addInterceptor(BaseUrlInterceptor(h.manager))
            .addInterceptor(AuthInterceptor(tokenProvider = h.manager, baseUrlProvider = h.manager))
            .build(),
        NetworkFactory.moshi()
    )

    private val sender = PendingWriteSender(
        client, h.manager, h.holder, h.notes, h.activities, h.guard, h.gate, h.holds, h.codec, h.clock
    )

    @Before
    fun start() {
        listOf(serverA, serverB).forEach {
            it.dispatcher = api
            it.start()
        }
    }

    @After
    fun tearDown() {
        serverA.shutdown()
        serverB.shutdown()
        h.close()
    }

    private fun url(server: MockWebServer) = server.url("/").toString().trimEnd('/')

    @Test
    fun `the new server receives no create until the item is released`() = h.run {
        h.signIn(url = url(serverA))
        h.insert(pendingWrite("w1").copy(serverUrl = url(serverA)))
        h.manager.clearSession(retainOutbox = true)
        h.manager.setServerUrl(url(serverB))
        h.signIn(url = url(serverB))

        sender.drainQueue()
        sender.sendNow("w1")

        assertEquals(emptyList<RecordedRequest>(), creates)
        assertEquals(url(serverA), h.row()?.serverUrl)

        h.repository.releaseHeld(url(serverA), url(serverB))
        sender.drainQueue()

        val create = creates.single()
        assertEquals("key-w1", create.getHeader("Idempotency-Key"))
        assertEquals(serverB.port, create.requestUrl?.port)
        assertEquals(null, h.row())
    }
}
