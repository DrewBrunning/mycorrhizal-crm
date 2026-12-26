package com.mycorrhizal.crm.di

import android.content.Context
import com.mycorrhizal.crm.data.auth.CurrentSessionRevoker
import com.mycorrhizal.crm.data.compat.DefaultServerCapabilitiesStore
import com.mycorrhizal.crm.data.session.DefaultSessionManager
import com.mycorrhizal.crm.data.session.ProfilesSnapshot
import com.mycorrhizal.crm.data.session.SessionPrefsStorage
import com.mycorrhizal.crm.data.session.TokenStorage
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.feature.tracking.DeviceRegistrationManager
import com.mycorrhizal.crm.feature.tracking.DeviceRegistrationStore
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.BaseUrlProvider
import com.mycorrhizal.crm.network.NetworkFactory
import com.mycorrhizal.crm.network.TokenProvider
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Issue #4029: signing out runs three best-effort requests before the local session is cleared.
 * Against a server that accepts connections but never answers, the default 30 s timeouts and
 * retries kept the user signed in for minutes. Real HTTP stack, so the bound is measured, not
 * assumed; the JUnit timeout is what fails on the old behaviour.
 */
class SignOutTeardownTimeoutTest {

    private lateinit var server: MockWebServer
    private lateinit var sessionManager: DefaultSessionManager
    private val store = InMemoryDeviceStore()
    private lateinit var deviceOwner: String

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test(timeout = HANG_LIMIT_MS)
    fun `sign out clears the local session when the server never answers`() = runBlocking {
        server.dispatcher = neverAnswers()
        signIn()

        sessionManager.clearSession()

        assertNull(sessionManager.bearerToken())
    }

    @Test(timeout = HANG_LIMIT_MS)
    fun `removing the active profile finishes when the server never answers`() = runBlocking {
        server.dispatcher = neverAnswers()
        signIn()

        sessionManager.removeProfile(checkNotNull(sessionManager.activeProfileId()))

        assertNull(sessionManager.bearerToken())
        assertNull(sessionManager.activeProfileId())
    }

    @Test(timeout = HANG_LIMIT_MS)
    fun `sign out deletes the push registration and revokes the session with the bearer`() =
        runBlocking {
            server.dispatcher = answers()
            signIn()

            sessionManager.clearSession()

            val requests = List(server.requestCount) { server.takeRequest() }
            assertEquals(
                listOf(
                    "DELETE /api/v1/notifications/devices/$DEVICE_ID",
                    "GET /api/v1/sessions",
                    "DELETE /api/v1/sessions/$SESSION_ID"
                ),
                requests.map { "${it.method} ${it.path}" }
            )
            assertTrue(requests.all { it.getHeader("Authorization") == "Bearer jwt-1" })
            assertNull(store.loadDeviceId(deviceOwner))
            assertNull(sessionManager.bearerToken())
        }

    private suspend fun signIn() {
        lateinit var teardown: AppSessionTeardown
        sessionManager = DefaultSessionManager(
            InMemoryTokenStorage(),
            InMemoryPrefsStorage(),
            sessionTeardown = { teardown.beforeClear() }
        )
        val api = ApiClient(
            NetworkFactory.okHttpClient(
                tokenProvider = TokenProvider { sessionManager.bearerToken() },
                baseUrlProvider = BaseUrlProvider { sessionManager.baseUrl() }
            ),
            NetworkFactory.moshi()
        )
        teardown = AppSessionTeardown(
            DeviceRegistrationManager(
                api,
                { true },
                store,
                mockk<Context>(),
                { "fcm-token" },
                DefaultServerCapabilitiesStore(),
                sessionManager
            ),
            CurrentSessionRevoker(api)
        )
        sessionManager.setSession(
            serverUrl = server.url("/").toString().trimEnd('/'),
            token = "jwt-1",
            state = SessionState(userId = 7)
        )
        deviceOwner = "${sessionManager.activeProfileId()}|${sessionManager.baseUrl()}"
        store.saveDeviceId(deviceOwner, DEVICE_ID)
    }

    private fun neverAnswers() = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest) =
            MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
    }

    private fun answers() = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val body = if (request.method == "GET") {
                """{"sessions":[{"id":"$SESSION_ID","current":true}]}"""
            } else {
                """{"message":"ok"}"""
            }
            return MockResponse().setResponseCode(200).setBody(body)
        }
    }

    private class InMemoryDeviceStore : DeviceRegistrationStore {
        private val ids = mutableMapOf<String, Int>()
        override fun loadDeviceId(owner: String): Int? = ids[owner]
        override fun saveDeviceId(owner: String, id: Int) {
            ids[owner] = id
        }
        override fun clearDeviceId(owner: String) {
            ids.remove(owner)
        }
    }

    private class InMemoryTokenStorage : TokenStorage {
        private val tokens = mutableMapOf<String, String>()
        override suspend fun save(profileId: String, token: String) {
            tokens[profileId] = token
        }
        override suspend fun load(profileId: String): String? = tokens[profileId]
        override suspend fun clear(profileId: String) {
            tokens.remove(profileId)
        }
        override suspend fun loadLegacy(): String? = null
        override suspend fun clearLegacy() = Unit
    }

    private class InMemoryPrefsStorage : SessionPrefsStorage {
        private var snapshot = ProfilesSnapshot()
        override suspend fun save(serverUrl: String?) = Unit
        override suspend fun loadServerUrl(): String? = null
        override suspend fun saveProfiles(snapshot: ProfilesSnapshot) {
            this.snapshot = snapshot
        }
        override suspend fun loadProfiles(): ProfilesSnapshot = snapshot
        override suspend fun clear() {
            snapshot = ProfilesSnapshot()
        }
    }

    private companion object {
        const val HANG_LIMIT_MS = 20_000L
        const val DEVICE_ID = 42
        const val SESSION_ID = "sid-1"
    }
}
