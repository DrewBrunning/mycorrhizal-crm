package com.mycorrhizal.crm

import android.util.Log
import com.mycorrhizal.crm.data.compat.DefaultServerCapabilitiesStore
import com.mycorrhizal.crm.data.local.LocalServerHost
import com.mycorrhizal.crm.data.queue.NetworkStatus
import com.mycorrhizal.crm.data.session.AppLockController
import com.mycorrhizal.crm.data.session.AppLockState
import com.mycorrhizal.crm.data.session.DataLossGate
import com.mycorrhizal.crm.data.session.PendingWipeException
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.compat.ServerCapabilitiesStore
import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import com.mycorrhizal.crm.domain.repository.DataLossChoice
import com.mycorrhizal.crm.domain.repository.ServerCompatibilityRepository
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.model.AppVersion
import com.mycorrhizal.crm.model.network.ServerHealth
import com.mycorrhizal.crm.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun appLockController(state: AppLockState = AppLockState.Resolving): AppLockController =
        mockk<AppLockController> {
            every { this@mockk.state } returns MutableStateFlow(state)
        }

    private fun compatibilityRepository(
        result: Result<ServerHealth>
    ): ServerCompatibilityRepository = mockk<ServerCompatibilityRepository> {
        coEvery { getServerHealth() } returns result
    }

    private fun sessionManager(flow: MutableStateFlow<SessionState>): SessionManager =
        mockk<SessionManager> {
            every { observeSession() } returns flow
            // resolveCompatibility consults the active profile to refresh a
            // Local profile's token; Remote/no-profile is the test default.
            coEvery { activeProfile() } returns null
            // #4318: asked for only once there is a profile.
            coEvery { serverUrl() } returns null
            coEvery { recordIdempotencyRetention(any(), any(), any()) } returns Unit
            coEvery { dataAtRisk() } returns DataAtRisk(0, 0, 0)
            coEvery { token() } returns null
        }

    private fun loggedInState(): SessionState = SessionState(
        serverUrl = "https://crm.example.com",
        isLoggedIn = true,
        userId = 7,
        username = "alice"
    )

    private fun vm(
        sessionManager: SessionManager,
        repo: ServerCompatibilityRepository,
        authRepository: AuthRepository = mockk(),
        capabilitiesStore: ServerCapabilitiesStore = DefaultServerCapabilitiesStore(),
        localServerHost: LocalServerHost = mockk(relaxed = true)
    ): MainViewModel = MainViewModel(
        sessionManager,
        appLockController(),
        repo,
        authRepository,
        capabilitiesStore,
        localServerHost,
        DataLossGate(sessionManager, NetworkStatus { false }),
        DataLossGate(sessionManager, NetworkStatus { false })
    )

    @Test
    fun `logged-out session is the initial state`() = runTest(mainDispatcherRule.testDispatcher) {
        val sessionManager = sessionManager(MutableStateFlow(SessionState()))

        val viewModel = vm(sessionManager, compatibilityRepository(Result.success(ServerHealth())))
        advanceUntilIdle()

        val state = viewModel.session.value
        assertFalse(state.isLoggedIn)
        assertTrue(state.userId == null)
        assertEquals(CompatibilityGate.NotRequired, viewModel.compatibilityGate.value)
        assertNull(viewModel.serverOutdatedNoticeVersion.value)
        assertNull(viewModel.serverVersion.value)
    }

    @Test
    fun `a logged-in session is surfaced to the session flow`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val flow = MutableStateFlow(SessionState())
        val sessionManager = sessionManager(flow)

        val viewModel = vm(sessionManager, compatibilityRepository(Result.success(ServerHealth())))
        advanceUntilIdle()

        flow.value = loggedInState()
        advanceUntilIdle()

        val state = viewModel.session.value
        assertTrue(state.isLoggedIn)
        assertEquals(7, state.userId)
        assertEquals("alice", state.username)
    }

    // Issue #722: the app-lock gate state is surfaced for the root branch.
    @Test
    fun `the app-lock gate state is surfaced to the root`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val lock = MutableStateFlow(AppLockState.Resolving)
        val sessionManager = sessionManager(MutableStateFlow(SessionState(isLoggedIn = true)))
        val controller = mockk<AppLockController> {
            every { this@mockk.state } returns lock
        }

        val viewModel = MainViewModel(
            sessionManager,
            controller,
            compatibilityRepository(Result.success(ServerHealth())),
            mockk(),
            DefaultServerCapabilitiesStore(),
            mockk(relaxed = true),
            DataLossGate(sessionManager, NetworkStatus { false }),
            DataLossGate(sessionManager, NetworkStatus { false })
        )
        advanceUntilIdle()
        assertEquals(AppLockState.Resolving, viewModel.appLockState.value)

        lock.value = AppLockState.Locked
        advanceUntilIdle()
        assertEquals(AppLockState.Locked, viewModel.appLockState.value)
    }

    // --- Issues #528 + #692: client/server compatibility --------------------

    @Test
    fun `server floor above client version forces the update gate`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        // The debug/test client versionName is 0.1.0 (see the build-logic
        // defaults); a floor above it must force the update screen.
        val flow = MutableStateFlow(SessionState())
        val sessionManager = sessionManager(flow)
        val repo = compatibilityRepository(
            Result.success(ServerHealth(minClientVersion = "0.6.0", apiContractVersion = "v1"))
        )

        val viewModel = vm(sessionManager, repo)
        advanceUntilIdle()

        flow.value = loggedInState()
        advanceUntilIdle()

        assertEquals(
            CompatibilityGate.ForceUpdate(requiredVersion = "0.6.0"),
            viewModel.compatibilityGate.value
        )
        assertNull(viewModel.serverOutdatedNoticeVersion.value)
    }

    @Test
    fun `no declared floor keeps a below-server client compatible`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        // The policy's default posture: an old client keeps working against a
        // new server until the server explicitly declares a floor.
        val flow = MutableStateFlow(SessionState())
        val sessionManager = sessionManager(flow)
        val repo = compatibilityRepository(
            Result.success(ServerHealth(version = "1.0.0", apiContractVersion = "v1"))
        )

        val viewModel = vm(sessionManager, repo)
        advanceUntilIdle()

        flow.value = loggedInState()
        advanceUntilIdle()

        assertEquals(CompatibilityGate.NotRequired, viewModel.compatibilityGate.value)
        assertNull(viewModel.serverOutdatedNoticeVersion.value)
        assertEquals(AppVersion(1, 0, 0), viewModel.serverVersion.value)
    }

    @Test
    fun `a pre-baseline server blocks the whole tree as server too old`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        // Issue #692: a reachable server reporting 0.5.3 predates the app's
        // v0.6.0 baseline — refusing the whole surface beats failing on every
        // screen. (The debug client 0.1.0 is "older" than 0.5.3 numerically, so
        // the compatibility resolver calls it compatible; the baseline gate is
        // what refuses it.)
        val flow = MutableStateFlow(SessionState())
        val sessionManager = sessionManager(flow)
        val repo = compatibilityRepository(
            Result.success(ServerHealth(version = "0.5.3", apiContractVersion = "v1"))
        )

        val viewModel = vm(sessionManager, repo)
        advanceUntilIdle()

        flow.value = loggedInState()
        advanceUntilIdle()

        assertEquals(CompatibilityGate.ServerTooOld, viewModel.compatibilityGate.value)
        assertNull(viewModel.serverOutdatedNoticeVersion.value)
        assertEquals(AppVersion(0, 5, 3), viewModel.serverVersion.value)
    }

    @Test
    fun `a pre-baseline server blocks even before a session exists`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        // App start with a stored server URL but no session: the resolved
        // server is still too old, and the root refuses the auth screen too.
        val flow = MutableStateFlow(SessionState(serverUrl = "https://crm.example.com"))
        val sessionManager = sessionManager(flow)
        val repo = compatibilityRepository(
            Result.success(ServerHealth(version = "0.4.0", apiContractVersion = "v1"))
        )

        val viewModel = vm(sessionManager, repo)
        advanceUntilIdle()

        assertFalse(viewModel.session.value.isLoggedIn)
        assertEquals(CompatibilityGate.ServerTooOld, viewModel.compatibilityGate.value)
    }

    @Test
    fun `a server floor above the client blocks login before a session exists`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        // Issue #692: the force-update gate now raises pre-login, because the
        // server would refuse authentication anyway.
        val flow = MutableStateFlow(SessionState(serverUrl = "https://crm.example.com"))
        val sessionManager = sessionManager(flow)
        val repo = compatibilityRepository(
            Result.success(ServerHealth(minClientVersion = "0.6.0", apiContractVersion = "v1"))
        )

        val viewModel = vm(sessionManager, repo)
        advanceUntilIdle()

        assertFalse(viewModel.session.value.isLoggedIn)
        assertEquals(CompatibilityGate.ForceUpdate("0.6.0"), viewModel.compatibilityGate.value)
    }

    @Test
    fun `a pre-login blocking gate can be dismissed to reach the auth screen`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val flow = MutableStateFlow(SessionState(serverUrl = "https://crm.example.com"))
        val sessionManager = sessionManager(flow)
        val repo = compatibilityRepository(
            Result.success(ServerHealth(minClientVersion = "0.6.0", apiContractVersion = "v1"))
        )

        val viewModel = vm(sessionManager, repo)
        advanceUntilIdle()
        assertEquals(CompatibilityGate.ForceUpdate("0.6.0"), viewModel.compatibilityGate.value)

        viewModel.dismissPreLoginGate()
        advanceUntilIdle()
        assertEquals(CompatibilityGate.NotRequired, viewModel.compatibilityGate.value)
    }

    @Test
    fun `dismissing the pre-login gate is a no-op once a session exists`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val flow = MutableStateFlow(SessionState())
        val sessionManager = sessionManager(flow)
        val repo = compatibilityRepository(
            Result.success(ServerHealth(minClientVersion = "0.6.0", apiContractVersion = "v1"))
        )

        val viewModel = vm(sessionManager, repo)
        advanceUntilIdle()
        flow.value = loggedInState()
        advanceUntilIdle()
        assertEquals(CompatibilityGate.ForceUpdate("0.6.0"), viewModel.compatibilityGate.value)

        viewModel.dismissPreLoginGate()
        advanceUntilIdle()
        assertEquals(CompatibilityGate.ForceUpdate("0.6.0"), viewModel.compatibilityGate.value)
    }

    @Test
    fun `switching to a supported server clears a pre-login blocking gate`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val flow = MutableStateFlow(SessionState(serverUrl = "https://old.example.com"))
        val sessionManager = sessionManager(flow)
        // The mock answers per current URL: old.example.com declares a floor
        // above the client; the replacement server does not.
        var result: Result<ServerHealth> = Result.success(
            ServerHealth(minClientVersion = "0.9.0", apiContractVersion = "v1")
        )
        val repo = mockk<ServerCompatibilityRepository> {
            coEvery { getServerHealth() } answers { result }
        }

        val viewModel = vm(sessionManager, repo)
        advanceUntilIdle()
        assertEquals(CompatibilityGate.ForceUpdate("0.9.0"), viewModel.compatibilityGate.value)

        result = Result.success(ServerHealth(version = "1.0.0", apiContractVersion = "v1"))
        flow.value = SessionState(serverUrl = "https://new.example.com")
        advanceUntilIdle()

        assertEquals(CompatibilityGate.NotRequired, viewModel.compatibilityGate.value)
    }

    @Test
    fun `unreachable or malformed health fails open`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val flow = MutableStateFlow(SessionState())
        val sessionManager = sessionManager(flow)
        // A network error must never brick the app into a force-update screen.
        val repo = compatibilityRepository(Result.failure(RuntimeException("connection refused")))

        val viewModel = vm(sessionManager, repo)
        advanceUntilIdle()

        flow.value = loggedInState()
        advanceUntilIdle()

        assertEquals(CompatibilityGate.NotRequired, viewModel.compatibilityGate.value)
        assertNull(viewModel.serverOutdatedNoticeVersion.value)
        assertNull(viewModel.serverVersion.value)
    }

    @Test
    fun `an unparseable server version fails open`() = runTest(mainDispatcherRule.testDispatcher) {
        // An unstamped "dev" server build cannot be compared — fail open.
        val flow = MutableStateFlow(SessionState())
        val sessionManager = sessionManager(flow)
        val repo = compatibilityRepository(
            Result.success(ServerHealth(version = "dev", apiContractVersion = "v1"))
        )

        val viewModel = vm(sessionManager, repo)
        advanceUntilIdle()
        flow.value = loggedInState()
        advanceUntilIdle()

        assertEquals(CompatibilityGate.NotRequired, viewModel.compatibilityGate.value)
        assertNull(viewModel.serverOutdatedNoticeVersion.value)
        assertNull(viewModel.serverVersion.value)
    }

    @Test
    fun `logging out clears a set force-update gate`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val flow = MutableStateFlow(SessionState())
        val sessionManager = sessionManager(flow)
        val repo = compatibilityRepository(
            Result.success(ServerHealth(minClientVersion = "0.6.0", apiContractVersion = "v1"))
        )

        val viewModel = vm(sessionManager, repo)
        advanceUntilIdle()
        flow.value = loggedInState()
        advanceUntilIdle()
        assertEquals(CompatibilityGate.ForceUpdate("0.6.0"), viewModel.compatibilityGate.value)

        // Logging out resets the gate so the auth screen returns (the URL stays
        // stored per #723, but the same-URL gate is not re-raised until the
        // next login edge).
        flow.value = SessionState(serverUrl = "https://crm.example.com")
        advanceUntilIdle()
        assertEquals(CompatibilityGate.NotRequired, viewModel.compatibilityGate.value)
        assertNull(viewModel.serverOutdatedNoticeVersion.value)
    }

    @Test
    fun `the check runs when the server url changes and on each login edge`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val flow = MutableStateFlow(SessionState())
        val sessionManager = sessionManager(flow)
        val repo = compatibilityRepository(Result.success(ServerHealth(minClientVersion = "0.6.0")))
        val viewModel = vm(sessionManager, repo)
        advanceUntilIdle()

        flow.value = loggedInState()
        advanceUntilIdle()
        flow.value = flow.value.copy(serverUrl = "https://other.example.com")
        advanceUntilIdle()
        flow.value = SessionState(serverUrl = "https://other.example.com")
        advanceUntilIdle()
        flow.value = loggedInState().copy(serverUrl = "https://other.example.com")
        advanceUntilIdle()

        // URL change (2) + the second login edge (1) against the same URL.
        coVerify(exactly = 3) { repo.getServerHealth() }
    }

    @Test
    fun `the resolved capability set is exposed and recorded for out-of-tree consumers`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val flow = MutableStateFlow(loggedInState())
            val sessionManager = sessionManager(flow)
            val health = ServerHealth(
                version = "1.2.0",
                deployment = "embedded",
                capabilities = listOf("contacts", "calendar")
            )
            val store = DefaultServerCapabilitiesStore()
            val viewModel = vm(
                sessionManager,
                compatibilityRepository(Result.success(health)),
                capabilitiesStore = store
            )
            advanceUntilIdle()

            assertTrue(viewModel.serverCapabilities.value.isEmbedded)
            assertTrue(viewModel.serverCapabilities.value.supports("contacts"))
            assertFalse(viewModel.serverCapabilities.value.supports("push"))
            // The shared store is what DeviceRegistrationManager reads.
            assertFalse(store.current().supports("push"))
        }

    // Issue #1293: the passkey gate reads the shared store strictly, so a server
    // switch must not leave the previous server's tokens behind.
    @Test
    fun `a server switch resets the shared store so the previous servers capabilities cannot linger`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val flow = MutableStateFlow(loggedInState())
            val sessionManager = sessionManager(flow)
            val first = ServerHealth(
                version = "1.3.0",
                deployment = "server",
                capabilities = listOf("webauthn_android")
            )
            val second = ServerHealth(
                version = "1.3.0",
                deployment = "server",
                capabilities = listOf("contacts")
            )
            val repo = mockk<com.mycorrhizal.crm.domain.repository.ServerCompatibilityRepository>()
            coEvery { repo.getServerHealth() } returnsMany listOf(
                Result.success(first),
                Result.success(second)
            )
            val store = DefaultServerCapabilitiesStore()
            vm(sessionManager, repo, capabilitiesStore = store)
            advanceUntilIdle()
            assertTrue(store.current().declares("webauthn_android"))

            flow.value = loggedInState().copy(serverUrl = "https://other.example.com")
            advanceUntilIdle()

            assertFalse(store.current().declares("webauthn_android"))
            assertTrue(store.current().declares("contacts"))
        }

    @Test
    fun `a session that ends resets the shared store to unknown`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val flow = MutableStateFlow(loggedInState())
        val store = DefaultServerCapabilitiesStore()
        vm(
            sessionManager(flow),
            compatibilityRepository(
                Result.success(
                    ServerHealth(
                        version = "1.3.0",
                        deployment = "server",
                        capabilities = listOf("webauthn_android")
                    )
                )
            ),
            capabilitiesStore = store
        )
        advanceUntilIdle()
        assertTrue(store.current().declares("webauthn_android"))

        flow.value = SessionState()
        advanceUntilIdle()

        assertFalse(store.current().declares("webauthn_android"))
    }

    @Test
    fun `logout on the force-update screen ends the session`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val authRepository = mockk<AuthRepository>()
        coEvery { authRepository.logout() } returns Unit

        val sessionManager = sessionManager(MutableStateFlow(loggedInState()))
        val viewModel = vm(
            sessionManager,
            compatibilityRepository(Result.success(ServerHealth())),
            authRepository
        )
        advanceUntilIdle()

        viewModel.logout()
        advanceUntilIdle()
        coVerify(exactly = 0) { authRepository.logout() }
        viewModel.onSignOutDataLoss(DataLossChoice.Confirm)
        advanceUntilIdle()
        coVerify(exactly = 1) { authRepository.logout() }
    }

    // Issue #4177: a refused Local activation leaves the app signed out, without crashing.
    @Test
    fun `local mode is not activated while a cache wipe is owed`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        mockkStatic(Log::class)
        every { Log.w(any(), any<String>(), any()) } returns 0
        val sessionManager = sessionManager(MutableStateFlow(SessionState()))
        coEvery { sessionManager.activateLocalProfile(any()) } throws
            PendingWipeException(IllegalStateException("disk"))
        val host = mockk<LocalServerHost>(relaxed = true)
        coEvery { host.ensureStarted() } returns
            Result.success(mockk { every { sessionToken } returns "local" })
        val viewModel = vm(
            sessionManager,
            compatibilityRepository(Result.success(ServerHealth())),
            localServerHost = host
        )

        viewModel.useLocalOnly()
        advanceUntilIdle()

        coVerify { sessionManager.activateLocalProfile("local") }
        assertFalse(viewModel.session.value.isLoggedIn)
        unmockkStatic(Log::class)
    }

    @Test
    fun `a Local profile adopts the running server's token on the compatibility check`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val sessionManager = sessionManager(
            MutableStateFlow(SessionState(serverUrl = "http://local", isLoggedIn = true))
        )
        val local = ServerProfile("p1", ServerProfileKind.Local, "On this device")
        coEvery { sessionManager.activeProfile() } returns local
        coEvery { sessionManager.activateLocalProfile(any()) } returns local
        val host = mockk<LocalServerHost>(relaxed = true)
        coEvery { host.sessionTokenIfRunning() } returns "fresh"

        vm(
            sessionManager,
            compatibilityRepository(Result.success(ServerHealth())),
            localServerHost = host
        )
        advanceUntilIdle()

        coVerify { sessionManager.activateLocalProfile("fresh") }
    }

    // ADR 0052 / issue #4318: the advertised key retention is saved with the profile
    // the request was made for.

    private fun retentionSessionManager(profile: ServerProfile): SessionManager {
        val sessionManager = sessionManager(
            MutableStateFlow(SessionState(serverUrl = "https://a.example"))
        )
        coEvery { sessionManager.activeProfile() } returns profile
        coEvery { sessionManager.serverUrl() } returns "https://a.example"
        coEvery { sessionManager.recordIdempotencyRetention(any(), any(), any()) } returns Unit
        return sessionManager
    }

    private val remoteProfile =
        ServerProfile("p1", ServerProfileKind.Remote("https://a.example"), "a")

    @Test
    fun `an advertised retention is recorded`() = runTest(mainDispatcherRule.testDispatcher) {
        val sessionManager = retentionSessionManager(remoteProfile)

        vm(
            sessionManager,
            compatibilityRepository(Result.success(ServerHealth(idempotencyRetentionHours = 24)))
        )
        advanceUntilIdle()

        coVerify(exactly = 1) {
            sessionManager.recordIdempotencyRetention("p1", "https://a.example", 24)
        }
    }

    @Test
    fun `a successful check without the field records null`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val sessionManager = retentionSessionManager(remoteProfile)

        vm(sessionManager, compatibilityRepository(Result.success(ServerHealth())))
        advanceUntilIdle()

        coVerify(exactly = 1) {
            sessionManager.recordIdempotencyRetention("p1", "https://a.example", null)
        }
    }

    @Test
    fun `a failed check records nothing`() = runTest(mainDispatcherRule.testDispatcher) {
        val sessionManager = retentionSessionManager(remoteProfile)

        vm(sessionManager, compatibilityRepository(Result.failure(RuntimeException("offline"))))
        advanceUntilIdle()

        coVerify(exactly = 0) {
            sessionManager.recordIdempotencyRetention(any(), any(), any())
        }
    }

    @Test
    fun `the retention is recorded for the profile active when the request started`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val sessionManager = retentionSessionManager(remoteProfile)
        val answer = CompletableDeferred<Result<ServerHealth>>()
        val repo = mockk<ServerCompatibilityRepository> {
            coEvery { getServerHealth() } coAnswers { answer.await() }
        }

        vm(sessionManager, repo)
        advanceUntilIdle()
        coEvery { sessionManager.activeProfile() } returns
            ServerProfile("p2", ServerProfileKind.Remote("https://b.example"), "b")
        coEvery { sessionManager.serverUrl() } returns "https://b.example"
        answer.complete(Result.success(ServerHealth(idempotencyRetentionHours = 24)))
        advanceUntilIdle()

        coVerify(exactly = 1) {
            sessionManager.recordIdempotencyRetention("p1", "https://a.example", 24)
        }
    }

    @Test
    fun `use on this device only waits for the user when data is at risk`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val sessionManager = sessionManager(MutableStateFlow(SessionState()))
        coEvery { sessionManager.dataAtRisk() } returns DataAtRisk(0, 2, 0)
        val host = mockk<LocalServerHost>(relaxed = true)
        val viewModel = vm(
            sessionManager,
            compatibilityRepository(Result.success(ServerHealth())),
            localServerHost = host
        )

        viewModel.useLocalOnly()
        advanceUntilIdle()

        assertEquals(DataAtRisk(0, 2, 0), viewModel.localOnlyPrompt.value?.risk)
        viewModel.onLocalOnlyDataLoss(DataLossChoice.Cancel)
        advanceUntilIdle()
        coVerify(exactly = 0) { host.ensureStarted() }
        coVerify(exactly = 0) { sessionManager.activateLocalProfile(any()) }
    }

    @Test
    fun `logging out asks even with nothing at risk`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val authRepository = mockk<AuthRepository>()
        val viewModel = vm(
            sessionManager(MutableStateFlow(loggedInState())),
            compatibilityRepository(Result.success(ServerHealth())),
            authRepository
        )

        viewModel.logout()
        advanceUntilIdle()

        assertEquals(DataAtRisk(0, 0, 0), viewModel.signOutPrompt.value?.risk)
        coVerify(exactly = 0) { authRepository.logout() }
    }

    @Test
    fun `confirming the loss activates the Local profile`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val sessionManager = sessionManager(MutableStateFlow(SessionState()))
        coEvery { sessionManager.dataAtRisk() } returns DataAtRisk(1, 0, 0)
        val host = mockk<LocalServerHost>(relaxed = true)
        coEvery { host.ensureStarted() } returns
            Result.success(mockk { every { sessionToken } returns "local" })
        coEvery { sessionManager.activateLocalProfile("local") } returns mockk()
        val viewModel = vm(
            sessionManager,
            compatibilityRepository(Result.success(ServerHealth())),
            localServerHost = host
        )

        viewModel.useLocalOnly()
        advanceUntilIdle()
        viewModel.onLocalOnlyDataLoss(DataLossChoice.Confirm)
        advanceUntilIdle()

        coVerify(exactly = 1) { sessionManager.activateLocalProfile("local") }
    }
}
