package com.mycorrhizal.crm.feature.tracking

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.data.compat.DefaultServerCapabilitiesStore
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.compat.ServerCapabilitiesInfo
import com.mycorrhizal.crm.domain.compat.ServerCapabilitiesStore
import com.mycorrhizal.crm.domain.compat.ServerCapability
import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import com.mycorrhizal.crm.model.network.DeviceRegistration
import com.mycorrhizal.crm.model.network.DeviceRegistrationInput
import com.mycorrhizal.crm.network.ApiClient
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * M5 §5a (issue #152): the registration manager's degradation contract. The
 * fallback-to-polling guarantee is the important one — when Firebase is
 * unavailable (no google-services.json, or Play Services absent), registration
 * must short-circuit BEFORE the token source is ever touched and never reach
 * the API, so the WorkManager polling workers stay the sole push path.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DeviceRegistrationManagerTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val fakeToken = FcmTokenSource { "fetched-token" }

    /** A signed-in profile; [activeId] may be changed mid-test to simulate a switch. */
    private var activeId = "p1"
    private var activeKind: ServerProfileKind = ServerProfileKind.Remote(ORIGIN)
    private val sessionManager = mockk<SessionManager> {
        coEvery { awaitHydrated() } returns Unit
        coEvery { activeProfileId() } answers { activeId }
        coEvery { activeProfile() } answers { ServerProfile(activeId, activeKind, "P") }
        every { baseUrl() } returns ORIGIN
    }

    private fun manager(
        apiClient: ApiClient,
        availability: FcmAvailability,
        store: DeviceRegistrationStore,
        tokenSource: FcmTokenSource = fakeToken,
        capabilities: ServerCapabilitiesStore = DefaultServerCapabilitiesStore()
    ) = DeviceRegistrationManager(
        apiClient,
        availability,
        store,
        context,
        tokenSource,
        capabilities,
        sessionManager
    )

    @Test
    fun `registration is a no-op when the deployment does not offer push`() = runTest {
        // Issue #1263 / ADR 0028 Decision 2: an embedded local server omits the
        // push capability, so registering would 404. Skip before any Firebase
        // work, exactly like the unavailable-Firebase path.
        val apiClient = mockk<ApiClient>(relaxed = true)
        val availability = mockk<FcmAvailability>()
        every { availability.isAvailable(context) } returns true
        val tokenSource = mockk<FcmTokenSource>(relaxed = true)
        val capabilities = DefaultServerCapabilitiesStore().apply {
            record(ServerCapabilitiesInfo(capabilities = setOf(ServerCapability.CONTACTS)))
        }

        val result = manager(
            apiClient,
            availability,
            mockk<DeviceRegistrationStore>(relaxed = true),
            tokenSource,
            capabilities
        ).register()

        assertTrue(result.isSuccess)
        coVerify(exactly = 0) { tokenSource.token() }
        coVerify(exactly = 0) { apiClient.registerDevice(any()) }
    }

    @Test
    fun `registration proceeds when capabilities are unknown`() = runTest {
        // Fail-open: an unreachable /health must not suppress push.
        val apiClient = mockk<ApiClient>()
        coEvery { apiClient.registerDevice(any()) } returns
            Result.success(DeviceRegistration(id = 1, token = "fetched-token", client = "fcm"))
        val availability = mockk<FcmAvailability>()
        every { availability.isAvailable(context) } returns true
        val store = mockk<DeviceRegistrationStore>(relaxed = true)
        every { store.loadDeviceId(OWNER) } returns null

        val result = manager(
            apiClient,
            availability,
            store,
            capabilities = DefaultServerCapabilitiesStore()
        ).register()

        assertTrue(result.isSuccess)
        coVerify { apiClient.registerDevice(any()) }
    }

    @Test
    fun `registration is a no-op when Firebase is unavailable`() = runTest {
        val apiClient = mockk<ApiClient>(relaxed = true)
        val availability = mockk<FcmAvailability>()
        every { availability.isAvailable(context) } returns false
        val tokenSource = mockk<FcmTokenSource>(relaxed = true)

        val result = manager(
            apiClient,
            availability,
            mockk<DeviceRegistrationStore>(relaxed = true),
            tokenSource
        )
            .register()

        assertTrue(result.isSuccess)
        // The guard must short-circuit before any Firebase work happens.
        coVerify(exactly = 0) { tokenSource.token() }
        coVerify(exactly = 0) { apiClient.registerDevice(any()) }
    }

    @Test
    fun `registration fetches the token and stores the returned device id`() = runTest {
        val apiClient = mockk<ApiClient>()
        coEvery { apiClient.registerDevice(any()) } returns
            Result.success(DeviceRegistration(id = 9, token = "fetched-token", client = "fcm"))
        val availability = mockk<FcmAvailability>()
        every { availability.isAvailable(context) } returns true
        val store = mockk<DeviceRegistrationStore>(relaxed = true)
        // A relaxed mock's Int? getter defaults to 0, not null — pin the
        // "nothing stored yet" case explicitly so no cleanup delete fires.
        every { store.loadDeviceId(OWNER) } returns null

        val result = manager(apiClient, availability, store).register()

        assertTrue(result.isSuccess)
        val captured = slot<DeviceRegistrationInput>()
        coVerify { apiClient.registerDevice(capture(captured)) }
        assertEquals("fetched-token", captured.captured.token)
        assertEquals("fcm", captured.captured.client)
        coVerify { store.saveDeviceId(OWNER, 9) }
    }

    @Test
    fun `a token fetch failure degrades to a no-op`() = runTest {
        val apiClient = mockk<ApiClient>(relaxed = true)
        val availability = mockk<FcmAvailability>()
        every { availability.isAvailable(context) } returns true
        val tokenSource = FcmTokenSource { error("no Play Services") }

        val result = manager(
            apiClient,
            availability,
            mockk<DeviceRegistrationStore>(relaxed = true),
            tokenSource
        )
            .register()

        assertTrue(result.isSuccess)
        coVerify(exactly = 0) { apiClient.registerDevice(any()) }
    }

    @Test
    fun `onNewToken registration posts the override token`() = runTest {
        val apiClient = mockk<ApiClient>()
        coEvery { apiClient.registerDevice(any()) } returns
            Result.success(DeviceRegistration(id = 5, token = "rotated-token", client = "fcm"))
        val availability = mockk<FcmAvailability>()
        every { availability.isAvailable(context) } returns true
        val tokenSource = mockk<FcmTokenSource>(relaxed = true)
        val store = mockk<DeviceRegistrationStore>(relaxed = true)
        // See the note above: pin the "nothing stored yet" case explicitly.
        every { store.loadDeviceId(OWNER) } returns null

        val result = manager(apiClient, availability, store, tokenSource)
            .register(tokenOverride = "rotated-token")

        assertTrue(result.isSuccess)
        val captured = slot<DeviceRegistrationInput>()
        coVerify { apiClient.registerDevice(capture(captured)) }
        assertEquals("rotated-token", captured.captured.token)
        // onNewToken passes its own token — the source is never consulted.
        coVerify(exactly = 0) { tokenSource.token() }
    }

    @Test
    fun `rotation deletes the previous registration when the returned id differs`() = runTest {
        // ANDROID-04 (issue #481): a rotated token registers as a brand-new
        // server-side row (dedupe key is client+token, not device identity),
        // so the manager must clean up the row it's replacing or the account
        // accumulates one dead registration per rotation.
        val apiClient = mockk<ApiClient>()
        coEvery { apiClient.registerDevice(any()) } returns
            Result.success(DeviceRegistration(id = 7, token = "rotated-token", client = "fcm"))
        coEvery { apiClient.deleteDevice(any(), any()) } returns Result.success(Unit)
        val availability = mockk<FcmAvailability>()
        every { availability.isAvailable(context) } returns true
        val store = mockk<DeviceRegistrationStore>(relaxed = true)
        every { store.loadDeviceId(OWNER) } returns 3

        val result = manager(
            apiClient,
            availability,
            store
        ).register(tokenOverride = "rotated-token")

        assertTrue(result.isSuccess)
        coVerify { apiClient.deleteDevice(3, any()) }
        coVerify { store.saveDeviceId(OWNER, 7) }
    }

    @Test
    fun `first-ever registration never attempts a cleanup delete`() = runTest {
        val apiClient = mockk<ApiClient>()
        coEvery { apiClient.registerDevice(any()) } returns
            Result.success(DeviceRegistration(id = 1, token = "fetched-token", client = "fcm"))
        val availability = mockk<FcmAvailability>()
        every { availability.isAvailable(context) } returns true
        val store = mockk<DeviceRegistrationStore>(relaxed = true)
        every { store.loadDeviceId(OWNER) } returns null

        val result = manager(apiClient, availability, store).register()

        assertTrue(result.isSuccess)
        coVerify(exactly = 0) { apiClient.deleteDevice(any(), any()) }
    }

    @Test
    fun `re-registering to the same id does not attempt a cleanup delete`() = runTest {
        val apiClient = mockk<ApiClient>()
        coEvery { apiClient.registerDevice(any()) } returns
            Result.success(DeviceRegistration(id = 5, token = "fetched-token", client = "fcm"))
        val availability = mockk<FcmAvailability>()
        every { availability.isAvailable(context) } returns true
        val store = mockk<DeviceRegistrationStore>(relaxed = true)
        every { store.loadDeviceId(OWNER) } returns 5

        val result = manager(apiClient, availability, store).register()

        assertTrue(result.isSuccess)
        coVerify(exactly = 0) { apiClient.deleteDevice(any(), any()) }
    }

    @Test
    fun `a cleanup delete failure does not fail the overall registration`() = runTest {
        val apiClient = mockk<ApiClient>()
        coEvery { apiClient.registerDevice(any()) } returns
            Result.success(DeviceRegistration(id = 9, token = "rotated-token", client = "fcm"))
        coEvery {
            apiClient.deleteDevice(
                any()
            )
        } returns Result.failure(RuntimeException("gone already"))
        val availability = mockk<FcmAvailability>()
        every { availability.isAvailable(context) } returns true
        val store = mockk<DeviceRegistrationStore>(relaxed = true)
        every { store.loadDeviceId(OWNER) } returns 4

        val result = manager(
            apiClient,
            availability,
            store
        ).register(tokenOverride = "rotated-token")

        assertTrue(result.isSuccess)
        coVerify { store.saveDeviceId(OWNER, 9) }
    }

    @Test
    fun `delete removes the stored registration`() = runTest {
        val apiClient = mockk<ApiClient>()
        coEvery { apiClient.deleteDevice(9, any()) } returns Result.success(Unit)
        val availability = mockk<FcmAvailability>()
        val store = mockk<DeviceRegistrationStore>(relaxed = true)
        every { store.loadDeviceId(OWNER) } returns 9

        val result = manager(apiClient, availability, store).delete()

        assertTrue(result.isSuccess)
        coVerify { apiClient.deleteDevice(9, any()) }
        coVerify { store.clearDeviceId(OWNER) }
    }

    @Test
    fun `delete with no stored device is a no-op`() = runTest {
        val apiClient = mockk<ApiClient>(relaxed = true)
        val availability = mockk<FcmAvailability>()
        val store = mockk<DeviceRegistrationStore>()
        every { store.loadDeviceId(OWNER) } returns null

        val result = manager(apiClient, availability, store).delete()

        assertTrue(result.isSuccess)
        coVerify(exactly = 0) { apiClient.deleteDevice(any(), any()) }
    }

    @Test
    fun `a Local profile never registers`() = runTest {
        activeKind = ServerProfileKind.Local
        val apiClient = mockk<ApiClient>(relaxed = true)

        val result = manager(apiClient, { true }, mockk(relaxed = true)).register()

        assertTrue(result.isSuccess)
        coVerify(exactly = 0) { apiClient.registerDevice(any()) }
    }

    @Test
    fun `embedded capabilities left over from a Local profile do not block a remote one`() =
        runTest {
            val apiClient = mockk<ApiClient>()
            coEvery { apiClient.registerDevice(any()) } returns
                Result.success(DeviceRegistration(id = 1, token = "fetched-token", client = "fcm"))
            val capabilities = DefaultServerCapabilitiesStore().apply {
                record(
                    ServerCapabilitiesInfo(
                        deployment = ServerCapabilitiesInfo.DEPLOYMENT_EMBEDDED,
                        capabilities = setOf(ServerCapability.CONTACTS)
                    )
                )
            }
            val store = mockk<DeviceRegistrationStore>(relaxed = true)
            every { store.loadDeviceId(OWNER) } returns null

            manager(apiClient, { true }, store, capabilities = capabilities).register()

            coVerify { apiClient.registerDevice(any()) }
        }

    @Test
    fun `an id answered during a profile switch is neither stored nor used`() = runTest {
        val apiClient = mockk<ApiClient>()
        coEvery { apiClient.registerDevice(any()) } answers {
            activeId = "p2"
            Result.success(DeviceRegistration(id = 9, token = "fetched-token", client = "fcm"))
        }
        val store = mockk<DeviceRegistrationStore>(relaxed = true)
        every { store.loadDeviceId(OWNER) } returns 3

        val result = manager(apiClient, { true }, store).register()

        assertTrue(result.isSuccess)
        coVerify(exactly = 0) { store.saveDeviceId(any(), any()) }
        coVerify(exactly = 0) { apiClient.deleteDevice(any(), any()) }
    }

    @Test
    fun `delete waits for a registration in flight and removes what it registered`() = runTest {
        val answer = CompletableDeferred<DeviceRegistration>()
        val apiClient = mockk<ApiClient>()
        coEvery { apiClient.registerDevice(any()) } coAnswers { Result.success(answer.await()) }
        coEvery { apiClient.deleteDevice(9, any()) } returns Result.success(Unit)
        val manager = manager(apiClient, { true }, MapStore())

        launch { manager.register() }
        runCurrent()
        launch { manager.delete() }
        runCurrent()
        coVerify(exactly = 0) { apiClient.deleteDevice(any(), any()) }

        answer.complete(DeviceRegistration(id = 9, token = "fetched-token", client = "fcm"))
        advanceUntilIdle()

        coVerify(exactly = 1) { apiClient.deleteDevice(9, any()) }
    }

    @Test
    fun `delete does not wait out a registration that never answers`() = runTest {
        val apiClient = mockk<ApiClient>()
        coEvery { apiClient.registerDevice(any()) } coAnswers { awaitCancellation() }
        coEvery { apiClient.deleteDevice(3, any()) } returns Result.success(Unit)
        val store = MapStore().apply { saveDeviceId(OWNER, 3) }
        val manager = manager(apiClient, { true }, store)

        val registering = launch { manager.register() }
        runCurrent()

        assertTrue(manager.delete().isSuccess)
        coVerify(exactly = 1) { apiClient.deleteDevice(3, any()) }
        registering.cancel()
    }

    private class MapStore : DeviceRegistrationStore {
        private val ids = mutableMapOf<String, Int>()
        override fun loadDeviceId(owner: String): Int? = ids[owner]
        override fun saveDeviceId(owner: String, id: Int) {
            ids[owner] = id
        }
        override fun clearDeviceId(owner: String) {
            ids.remove(owner)
        }
    }

    private companion object {
        const val ORIGIN = "https://a.example"
        const val OWNER = "p1|$ORIGIN"
    }
}
