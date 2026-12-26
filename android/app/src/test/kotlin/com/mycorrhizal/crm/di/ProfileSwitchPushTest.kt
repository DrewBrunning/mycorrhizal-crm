package com.mycorrhizal.crm.di

import android.content.Context
import com.mycorrhizal.crm.data.auth.CurrentSessionRevoker
import com.mycorrhizal.crm.data.compat.DefaultServerCapabilitiesStore
import com.mycorrhizal.crm.data.session.DefaultSessionManager
import com.mycorrhizal.crm.data.session.LazySessionTeardown
import com.mycorrhizal.crm.data.session.ProfilesSnapshot
import com.mycorrhizal.crm.data.session.SessionPrefsStorage
import com.mycorrhizal.crm.data.session.TokenStorage
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.feature.tracking.DeviceRegistrationManager
import com.mycorrhizal.crm.feature.tracking.DeviceRegistrationStore
import com.mycorrhizal.crm.feature.tracking.DeviceRegistrationViewModel
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.BaseUrlProvider
import com.mycorrhizal.crm.network.NetworkFactory
import com.mycorrhizal.crm.network.TokenProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * Issue #4032: push registration follows the active server profile. Real session manager,
 * teardown, registration manager and HTTP stack against two servers, so what each server
 * receives (and with whose bearer) is measured.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProfileSwitchPushTest {

    private val serverA = MockWebServer()
    private val serverB = MockWebServer()
    private lateinit var sessionManager: DefaultSessionManager
    private lateinit var profileA: String
    private lateinit var profileB: String

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        serverA.dispatcher = answers(DEVICE_A)
        serverB.dispatcher = answers(DEVICE_B)
        serverA.start()
        serverB.start()
    }

    @After
    fun tearDown() {
        serverA.shutdown()
        serverB.shutdown()
        Dispatchers.resetMain()
    }

    @Test
    fun `switching profiles moves the push registration to the new server`() = runBlocking {
        start()
        assertEquals(REGISTER to "Bearer jwt-a", serverA.next())

        sessionManager.switchProfile(profileB, discardPending = true)

        assertEquals(deleteOf(DEVICE_A) to "Bearer jwt-a", serverA.next())
        assertEquals(REGISTER to "Bearer jwt-b", serverB.next())

        sessionManager.switchProfile(profileA, discardPending = true)

        assertEquals(deleteOf(DEVICE_B) to "Bearer jwt-b", serverB.next())
        assertEquals(REGISTER to "Bearer jwt-a", serverA.next())
        assertNull(serverA.nextOrNull())
        assertNull(serverB.nextOrNull())
    }

    @Test
    fun `an id the previous server could not delete is never sent to the new one`() = runBlocking {
        serverA.dispatcher = answers(DEVICE_A, deleteStatus = 500)
        start()
        assertEquals(REGISTER to "Bearer jwt-a", serverA.next())

        sessionManager.switchProfile(profileB, discardPending = true)

        assertEquals(REGISTER to "Bearer jwt-b", serverB.next())
        assertNull(serverB.nextOrNull())
    }

    @Test
    fun `a failing unregistration does not escape the teardown`() = runBlocking {
        val registration = mockk<DeviceRegistrationManager> {
            coEvery { delete() } throws IllegalStateException("prefs unreadable")
        }

        AppSessionTeardown(registration, mockk()).beforeProfileSwitch()

        coVerify { registration.delete() }
    }

    /** Two signed-in profiles, A active, with the registration ViewModel collecting. */
    private suspend fun start() {
        lateinit var teardown: AppSessionTeardown
        sessionManager = DefaultSessionManager(
            InMemoryTokenStorage(),
            InMemoryPrefsStorage(),
            sessionTeardown = LazySessionTeardown { teardown }
        )
        val api = ApiClient(
            NetworkFactory.okHttpClient(
                tokenProvider = TokenProvider { sessionManager.bearerToken() },
                baseUrlProvider = BaseUrlProvider { sessionManager.baseUrl() }
            ),
            NetworkFactory.moshi()
        )
        val registration = DeviceRegistrationManager(
            api,
            { true },
            InMemoryDeviceStore(),
            mockk<Context>(),
            { "fcm-token" },
            DefaultServerCapabilitiesStore(),
            sessionManager
        )
        teardown = AppSessionTeardown(registration, CurrentSessionRevoker(api))
        sessionManager.init()
        profileA = sessionManager.addRemoteProfile("A", serverA.url("/").toString()).id
        profileB = sessionManager.addRemoteProfile("B", serverB.url("/").toString()).id
        sessionManager.saveProfileToken(profileA, "jwt-a")
        sessionManager.saveProfileToken(profileB, "jwt-b")
        sessionManager.switchProfile(profileA)
        DeviceRegistrationViewModel(sessionManager, registration)
    }

    private fun MockWebServer.next(): Pair<String, String?>? =
        takeRequest(WAIT_SECONDS, TimeUnit.SECONDS)?.summary()

    private fun MockWebServer.nextOrNull(): Pair<String, String?>? =
        takeRequest(QUIET_MILLIS, TimeUnit.MILLISECONDS)?.summary()

    private fun RecordedRequest.summary() = "$method $path" to getHeader("Authorization")

    private fun deleteOf(id: Int) = "DELETE /api/v1/notifications/devices/$id"

    private fun answers(deviceId: Int, deleteStatus: Int = 200) = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse = when (request.method) {
            "POST" -> MockResponse().setResponseCode(201)
                .setBody("""{"id":$deviceId,"token":"fcm-token","client":"fcm"}""")

            else -> MockResponse().setResponseCode(deleteStatus).setBody("""{"message":"ok"}""")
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
        const val DEVICE_A = 11
        const val DEVICE_B = 22
        const val REGISTER = "POST /api/v1/notifications/devices"
        const val WAIT_SECONDS = 10L
        const val QUIET_MILLIS = 500L
    }
}
