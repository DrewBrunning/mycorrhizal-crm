package com.mycorrhizal.crm.feature.auth

import android.app.Activity
import app.cash.turbine.test
import com.mycorrhizal.crm.data.auth.LocalAuthOutcome
import com.mycorrhizal.crm.data.auth.LocalAuthPrompt
import com.mycorrhizal.crm.data.passkey.PasskeyAvailability
import com.mycorrhizal.crm.data.passkey.PasskeyIssue
import com.mycorrhizal.crm.data.passkey.PasskeyResult
import com.mycorrhizal.crm.data.passkey.SecondFactorPrompt
import com.mycorrhizal.crm.data.queue.NetworkStatus
import com.mycorrhizal.crm.data.session.DataAtRiskSource
import com.mycorrhizal.crm.data.session.DataLossGate
import com.mycorrhizal.crm.data.session.DefaultSessionManager
import com.mycorrhizal.crm.data.session.PendingWipeException
import com.mycorrhizal.crm.data.session.ProfilesSnapshot
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.data.session.SessionPrefsStorage
import com.mycorrhizal.crm.data.session.SwitchProfileResult
import com.mycorrhizal.crm.data.session.TokenStorage
import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.BiometricEnrollmentStatus
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import com.mycorrhizal.crm.domain.repository.DataLossChoice
import com.mycorrhizal.crm.domain.repository.DeviceGrantRepository
import com.mycorrhizal.crm.domain.repository.LocalAuthCapabilities
import com.mycorrhizal.crm.domain.repository.LocalAuthSettingsRepository
import com.mycorrhizal.crm.domain.repository.LoginOutcome
import com.mycorrhizal.crm.domain.repository.PasswordlessPasskeyChallenge
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.domain.usecase.LoginUseCase
import com.mycorrhizal.crm.domain.usecase.LoginWithApiTokenUseCase
import com.mycorrhizal.crm.model.network.AuthConfig
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.FakePasskeyClient
import com.mycorrhizal.crm.testing.MainDispatcherRule
import com.mycorrhizal.crm.ui.R
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class LoginViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private class Harness(
        val viewModel: LoginViewModel,
        val authRepository: AuthRepository,
        val sessionManager: SessionManager,
        val passkeyClient: FakePasskeyClient,
        val deviceGrantRepository: DeviceGrantRepository,
        val localAuthPrompt: RecordingLocalAuthPrompt,
        val localAuthCapabilities: LocalAuthCapabilities,
        val enrollmentStatus: MutableStateFlow<BiometricEnrollmentStatus>
    )

    private class RecordingLocalAuthPrompt(var outcome: LocalAuthOutcome) : LocalAuthPrompt {
        var calls = 0

        override suspend fun requestUnlock(
            activity: Activity,
            title: String,
            subtitle: String,
            negativeButtonText: String?
        ): LocalAuthOutcome {
            calls++
            return outcome
        }
    }

    private fun harness(
        storedServerUrl: String? = null,
        passkeyAvailable: Boolean = false,
        passkeyAvailableProvider: (() -> Boolean)? = null,
        passkeyClient: FakePasskeyClient = FakePasskeyClient(),
        biometricAvailable: Boolean = false,
        deviceGrantToken: String? = "grant-token",
        localAuthOutcome: LocalAuthOutcome = LocalAuthOutcome.SUCCESS,
        profiles: MutableStateFlow<List<ServerProfile>> = MutableStateFlow(emptyList()),
        activeProfile: MutableStateFlow<ServerProfile?> = MutableStateFlow(null),
        enrollmentStatus: MutableStateFlow<BiometricEnrollmentStatus> =
            MutableStateFlow(BiometricEnrollmentStatus.UNASKED),
        oidcEnabled: Boolean = false
    ): Harness {
        val authRepository = mockk<AuthRepository>()
        coEvery { authRepository.observeSession() } returns MutableStateFlow(SessionState())
        coEvery { authRepository.complete2faLogin(any()) } returns Result.success(Unit)
        // Issue #3747: the login screen checks the server's OIDC config before
        // offering SSO. Default off so existing tests stay unaffected.
        coEvery { authRepository.getAuthConfig() } returns Result.success(
            AuthConfig(enabled = oidcEnabled)
        )
        val sessionManager = mockk<SessionManager>()
        every { sessionManager.observeSession() } returns MutableStateFlow(SessionState())
        coEvery { sessionManager.setServerUrl(any()) } returns Unit
        // Issue #723: init awaits startup hydration and reads the persisted
        // server URL so the login screen can pre-fill it after a logout.
        coEvery { sessionManager.awaitHydrated() } returns Unit
        coEvery { sessionManager.serverUrl() } returns storedServerUrl
        // Issue #3148: the remembered-servers list observes the profile list.
        every { sessionManager.observeProfiles() } returns profiles
        every { sessionManager.observeActiveProfile() } returns activeProfile
        coEvery { sessionManager.switchProfile(any(), any(), any()) } returns
            SwitchProfileResult.Switched
        coEvery { sessionManager.dataAtRisk() } returns DataAtRisk(0, 0, 0)
        coEvery { sessionManager.token() } returns null
        coEvery { sessionManager.activeProfileId() } answers { activeProfile.value?.id }
        coEvery { sessionManager.addRemoteProfile(any(), any()) } answers {
            ServerProfile(
                "new",
                ServerProfileKind.Remote(secondArg()),
                firstArg<String>().ifBlank { "new" }
            )
        }
        coEvery { sessionManager.removeProfile(any()) } returns Unit
        val deviceGrantRepository = mockk<DeviceGrantRepository>()
        coEvery { deviceGrantRepository.hasStoredGrantFor(any()) } returns biometricAvailable
        coEvery { deviceGrantRepository.storedGrantToken() } returns deviceGrantToken
        val localAuthCapabilities = mockk<LocalAuthCapabilities>()
        every { localAuthCapabilities.canEnableLocalAuth() } returns biometricAvailable
        val localAuthSettings = mockk<LocalAuthSettingsRepository>()
        every { localAuthSettings.biometricEnrollmentStatus() } returns enrollmentStatus
        val localAuthPrompt = RecordingLocalAuthPrompt(localAuthOutcome)
        val viewModel = LoginViewModel(
            loginUseCase = LoginUseCase(authRepository),
            loginWithApiTokenUseCase = LoginWithApiTokenUseCase(authRepository),
            sessionManager = sessionManager,
            dataLossGate = DataLossGate(sessionManager, NetworkStatus { false }),
            authRepository = authRepository,
            passkeyAvailability = PasskeyAvailability {
                passkeyAvailableProvider?.invoke()
                    ?: passkeyAvailable
            },
            passkeyClient = passkeyClient,
            deviceGrantRepository = deviceGrantRepository,
            localAuthCapabilities = localAuthCapabilities,
            localAuthPrompt = localAuthPrompt,
            localAuthSettings = localAuthSettings
        )
        return Harness(
            viewModel,
            authRepository,
            sessionManager,
            passkeyClient,
            deviceGrantRepository,
            localAuthPrompt,
            localAuthCapabilities,
            enrollmentStatus
        )
    }

    private fun submit(
        h: Harness,
        serverUrl: String = "https://crm.example.com",
        identifier: String = "alice",
        password: String = "secret",
        apiToken: String = ""
    ) {
        h.viewModel.onSubmit(serverUrl, identifier, password, apiToken)
    }

    @Test
    fun `initial state is empty`() {
        val h = harness()
        val state = h.viewModel.uiState.value
        assertFalse(state.isLoading)
        assertEquals("", state.serverUrl)
        assertFalse(state.twoFactorStep)
    }

    // Issue #723: the URL the session manager still holds after a logout is
    // hydrated into the login form on init.
    @Test
    fun `init hydrates the persisted server url into the form`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(storedServerUrl = "https://crm.example.com")
        advanceUntilIdle()

        assertEquals("https://crm.example.com", h.viewModel.uiState.value.serverUrl)
    }

    @Test
    fun `init with no stored server url leaves the form blank`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(storedServerUrl = null)
        advanceUntilIdle()

        assertEquals("", h.viewModel.uiState.value.serverUrl)
    }

    // --- Issue #3747: SSO availability comes from the server's OIDC config ---

    @Test
    fun `init checks oidc config for the persisted server url`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(
            storedServerUrl = "https://crm.example.com",
            oidcEnabled = true
        )
        advanceUntilIdle()

        assertTrue(h.viewModel.uiState.value.ssoEnabled)
        coVerify(exactly = 1) { h.authRepository.getAuthConfig() }
    }

    @Test
    fun `a server without oidc keeps sso disabled`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(
            storedServerUrl = "https://crm.example.com",
            oidcEnabled = false
        )
        advanceUntilIdle()

        assertFalse(h.viewModel.uiState.value.ssoEnabled)
        coVerify(exactly = 1) { h.authRepository.getAuthConfig() }
    }

    @Test
    fun `entering a server url checks oidc config and enables sso when supported`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(oidcEnabled = true)
        advanceUntilIdle()

        h.viewModel.onServerUrlChange("https://crm.example.com")
        advanceUntilIdle()

        assertTrue(h.viewModel.uiState.value.ssoEnabled)
        coVerify(exactly = 1) { h.authRepository.getAuthConfig() }
    }

    @Test
    fun `a failed oidc config check leaves sso disabled`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness()
        coEvery { h.authRepository.getAuthConfig() } returns Result.failure(
            ApiError.Client(500, "boom")
        )

        h.viewModel.onServerUrlChange("https://crm.example.com")
        advanceUntilIdle()

        assertFalse(h.viewModel.uiState.value.ssoEnabled)
    }

    @Test
    fun `clearing the server url disables sso without another config request`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(
            storedServerUrl = "https://crm.example.com",
            oidcEnabled = true
        )
        advanceUntilIdle()
        assertTrue(h.viewModel.uiState.value.ssoEnabled)

        h.viewModel.onServerUrlChange("")
        advanceUntilIdle()

        assertFalse(h.viewModel.uiState.value.ssoEnabled)
        coVerify(exactly = 1) { h.authRepository.getAuthConfig() }
    }

    @Test
    fun `typing a server url debounces the oidc config check`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(oidcEnabled = true)
        advanceUntilIdle()

        h.viewModel.onServerUrlChange("https://first.example.com")
        advanceTimeBy(100)
        h.viewModel.onServerUrlChange("https://second.example.com")
        advanceUntilIdle()

        coVerify(exactly = 1) { h.authRepository.getAuthConfig() }
        assertTrue(h.viewModel.uiState.value.ssoEnabled)
    }

    // Issue #723: hydration must not clobber a URL the user has already typed
    // in the (tiny) window before the stored value finishes loading.
    @Test
    fun `hydration does not clobber a server url the user is already typing`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val h = harness(storedServerUrl = "https://old.example.com")
            // Type before init's coroutine runs (init launches on the test
            // dispatcher, so nothing has advanced yet).
            h.viewModel.onServerUrlChange("https://new.example.com")
            advanceUntilIdle()

            assertEquals("https://new.example.com", h.viewModel.uiState.value.serverUrl)
        }

    // Issue #723: the pre-filled URL stays fully editable, and an edit is
    // persisted immediately (the register/forgot flows read it from the
    // session manager, M26).
    @Test
    fun `editing the pre-filled server url persists the change`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(storedServerUrl = "https://crm.example.com")
        advanceUntilIdle()

        h.viewModel.onServerUrlChange("https://beta.example.com/")
        advanceUntilIdle()

        coVerify { h.sessionManager.setServerUrl("https://beta.example.com") }
        assertEquals("https://beta.example.com/", h.viewModel.uiState.value.serverUrl)
    }

    // Issue #723, integration: the real DefaultSessionManager.clearSession()
    // (run on explicit logout AND on the session-expiry/401 path) keeps the
    // server URL, and a LoginViewModel created afterwards hydrates it into the
    // form — the actual "log out → URL is pre-filled" story, minus the UI.
    @Test
    fun `the login form pre-fills the url a real logout retained`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val manager = DefaultSessionManager(
                tokenStorage = InMemoryTokenStorage(),
                prefsStorage = InMemorySessionPrefsStorage()
            )
            // Startup hydration (DataModule launches manager.init() at boot) —
            // without it LoginViewModel's awaitHydrated() never returns.
            manager.init()
            manager.setSession("https://crm.example.com", "jwt-1", SessionState(userId = 7))

            manager.clearSession()

            assertNull(manager.bearerToken())
            val authRepository = mockk<AuthRepository>()
            coEvery { authRepository.observeSession() } returns MutableStateFlow(SessionState())
            coEvery { authRepository.getAuthConfig() } returns
                Result.success(AuthConfig(enabled = false))
            val viewModel = LoginViewModel(
                loginUseCase = LoginUseCase(authRepository),
                loginWithApiTokenUseCase = LoginWithApiTokenUseCase(authRepository),
                sessionManager = manager,
                dataLossGate = DataLossGate(manager, NetworkStatus { false }),
                authRepository = authRepository,
                passkeyAvailability = PasskeyAvailability { false },
                passkeyClient = FakePasskeyClient(),
                deviceGrantRepository = mockk<DeviceGrantRepository>(relaxed = true),
                localAuthCapabilities = mockk<LocalAuthCapabilities>(relaxed = true),
                localAuthPrompt = LocalAuthPrompt { _, _, _, _ -> LocalAuthOutcome.NOT_AVAILABLE },
                localAuthSettings = mockk {
                    every { biometricEnrollmentStatus() } returns
                        MutableStateFlow(BiometricEnrollmentStatus.UNASKED)
                }
            )
            advanceUntilIdle()

            assertEquals("https://crm.example.com", viewModel.uiState.value.serverUrl)
            assertFalse(viewModel.uiState.value.twoFactorStep)
        }

    // Issue #1769, integration: the form calls setServerUrl per keystroke; the
    // one profile that results must be labelled for the whole URL, not "h".
    @Test
    fun `typing a url then signing in creates one profile labelled for the host`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val manager = DefaultSessionManager(
                tokenStorage = InMemoryTokenStorage(),
                prefsStorage = InMemorySessionPrefsStorage()
            )
            manager.init()
            val authRepository = mockk<AuthRepository>()
            coEvery { authRepository.observeSession() } returns MutableStateFlow(SessionState())
            coEvery { authRepository.getAuthConfig() } returns
                Result.success(AuthConfig(enabled = false))
            coEvery { authRepository.login("alice", "secret") } returns
                Result.success(LoginOutcome.SessionEstablished)
            val viewModel = LoginViewModel(
                loginUseCase = LoginUseCase(authRepository),
                loginWithApiTokenUseCase = LoginWithApiTokenUseCase(authRepository),
                sessionManager = manager,
                dataLossGate = DataLossGate(manager, NetworkStatus { false }),
                authRepository = authRepository,
                passkeyAvailability = PasskeyAvailability { false },
                passkeyClient = FakePasskeyClient(),
                deviceGrantRepository = mockk<DeviceGrantRepository>(relaxed = true),
                localAuthCapabilities = mockk<LocalAuthCapabilities>(relaxed = true),
                localAuthPrompt = LocalAuthPrompt { _, _, _, _ -> LocalAuthOutcome.NOT_AVAILABLE },
                localAuthSettings = mockk {
                    every { biometricEnrollmentStatus() } returns
                        MutableStateFlow(BiometricEnrollmentStatus.UNASKED)
                }
            )
            advanceUntilIdle()

            val typed = "https://crm.example.com"
            for (i in 1..typed.length) {
                viewModel.onServerUrlChange(typed.take(i))
                advanceUntilIdle()
            }
            viewModel.onSubmit(typed, "alice", "secret", "")
            advanceUntilIdle()

            val profile = manager.profiles().single()
            assertEquals(typed, profile.remoteUrl)
            assertEquals("crm.example.com", profile.label)
        }

    private class InMemoryTokenStorage : TokenStorage {
        private val tokens = mutableMapOf<String, String>()
        private var legacy: String? = null
        override suspend fun save(profileId: String, token: String) {
            tokens[profileId] = token
        }
        override suspend fun load(profileId: String): String? = tokens[profileId]
        override suspend fun clear(profileId: String) {
            tokens.remove(profileId)
        }
        override suspend fun loadLegacy(): String? = legacy
        override suspend fun clearLegacy() {
            legacy = null
        }
    }

    private class InMemorySessionPrefsStorage : SessionPrefsStorage {
        private var stored: String? = null
        private var snapshot = ProfilesSnapshot()
        override suspend fun save(serverUrl: String?) {
            stored = serverUrl
        }
        override suspend fun loadServerUrl(): String? = stored
        override suspend fun saveProfiles(snapshot: ProfilesSnapshot) {
            this.snapshot = snapshot
        }
        override suspend fun loadProfiles(): ProfilesSnapshot = snapshot
        override suspend fun clear() {
            stored = null
            snapshot = ProfilesSnapshot()
        }
    }

    @Test
    fun `submit with blank server url shows error`() = runTest(mainDispatcherRule.testDispatcher) {
        val h = harness()
        submit(h, serverUrl = "")

        assertEquals(R.string.login_error_valid_server_url, h.viewModel.uiState.value.errorRes)
    }

    @Test
    fun `server url with userinfo is rejected before any request`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness()
        submit(h, serverUrl = "https://attacker@crm.example.com")
        advanceUntilIdle()

        assertEquals(R.string.login_error_valid_server_url, h.viewModel.uiState.value.errorRes)
        coVerify(exactly = 0) { h.authRepository.login(any(), any()) }
    }

    @Test
    fun `credentials are not part of the UI state`() {
        val h = harness()
        val state = h.viewModel.uiState.value
        // LoginUiState carries no credential fields; passwords/tokens are
        // passed straight to submit and never retained.
        assertEquals(LoginUiState().copy(mode = state.mode), state)
    }

    @Test
    fun `blank identifier shows validation error without calling repository`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness()
        submit(h, identifier = "")
        advanceUntilIdle()

        assertEquals(R.string.login_error_identifier_required, h.viewModel.uiState.value.errorRes)
        coVerify(exactly = 0) { h.authRepository.login(any(), any()) }
    }

    @Test
    fun `successful password login emits LoggedIn`() = runTest(mainDispatcherRule.testDispatcher) {
        val h = harness()
        coEvery { h.authRepository.login("alice", "secret") } returns
            Result.success(LoginOutcome.SessionEstablished)

        h.viewModel.events.test {
            submit(h, serverUrl = "https://crm.example.com/")
            assertTrue(awaitItem() is LoginEvent.ServerUrlUpdated)
            assertTrue(awaitItem() is LoginEvent.LoggedIn)
        }
        // Trailing slash is trimmed before persisting.
        coVerify { h.sessionManager.setServerUrl("https://crm.example.com") }
    }

    @Test
    fun `failed password login surfaces the error message`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness()
        coEvery { h.authRepository.login(any(), any()) } returns Result.failure(
            ApiError.Client(401, "Invalid credentials")
        )

        submit(h, password = "wrong")
        advanceUntilIdle()

        // A rejected credential has its own localized copy, not the server text.
        assertEquals(R.string.login_error_invalid_credentials, h.viewModel.uiState.value.errorRes)
        assertNull(h.viewModel.uiState.value.error)
        assertFalse(h.viewModel.uiState.value.isLoading)
    }

    // N8 (#814): a 2FA account's password step must NOT complete the login —
    // the UI moves to the code step and LoggedIn is deferred until step 2.
    @Test
    fun `2fa account moves to the code step instead of logging in`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness()
        coEvery { h.authRepository.login("alice", "secret") } returns
            Result.success(LoginOutcome.TwoFactorRequired())

        submit(h)
        advanceUntilIdle()

        val state = h.viewModel.uiState.value
        assertTrue(state.twoFactorStep)
        assertFalse(state.isLoading)
        coVerify(exactly = 0) { h.authRepository.complete2faLogin(any()) }
    }

    // --- Issue #1293: passkey graceful degradation (ADR 0034 Decision 4) ---

    private fun TestScope.loginWithMethods(h: Harness, methods: List<String>?): LoginUiState {
        coEvery { h.authRepository.login("alice", "secret") } returns
            Result.success(LoginOutcome.TwoFactorRequired(methods))
        submit(h)
        advanceUntilIdle()
        return h.viewModel.uiState.value
    }

    @Test
    fun `absent methods from an older server keeps the standard code prompt`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val state = loginWithMethods(harness(), null)
            assertTrue(state.twoFactorStep)
            assertEquals(SecondFactorPrompt.STANDARD, state.twoFactorPrompt)
        }

    @Test
    fun `totp-only and unknown methods keep the standard code prompt`() =
        runTest(mainDispatcherRule.testDispatcher) {
            assertEquals(
                SecondFactorPrompt.STANDARD,
                loginWithMethods(harness(), listOf("totp")).twoFactorPrompt
            )
            assertEquals(
                SecondFactorPrompt.STANDARD,
                loginWithMethods(harness(), listOf("hwkey")).twoFactorPrompt
            )
            assertEquals(
                SecondFactorPrompt.STANDARD,
                loginWithMethods(harness(), emptyList()).twoFactorPrompt
            )
        }

    @Test
    fun `passkey-only account degrades to the recovery-code prompt`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val state = loginWithMethods(harness(), listOf("webauthn"))
        assertTrue(state.twoFactorStep)
        assertEquals(SecondFactorPrompt.RECOVERY_CODE_ONLY, state.twoFactorPrompt)
    }

    @Test
    fun `mixed account keeps the code field and adds the passkey note`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val state = loginWithMethods(harness(), listOf("totp", "webauthn"))
        assertEquals(SecondFactorPrompt.CODE_WITH_PASSKEY_NOTE, state.twoFactorPrompt)
    }

    @Test
    fun `an open passkey gate offers the passkey action`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        assertEquals(
            SecondFactorPrompt.PASSKEY_OR_RECOVERY_CODE,
            loginWithMethods(harness(passkeyAvailable = true), listOf("webauthn")).twoFactorPrompt
        )
        assertEquals(
            SecondFactorPrompt.CODE_OR_PASSKEY,
            loginWithMethods(
                harness(passkeyAvailable = true),
                listOf("totp", "webauthn")
            ).twoFactorPrompt
        )
    }

    @Test
    fun `the gate is not consulted for an account without a passkey`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        var asked = 0
        val h = harness(passkeyAvailableProvider = {
            asked++
            true
        })
        // The credentials step now consults the gate for its own optional
        // passwordless action; reset the counter before the 2FA login so this
        // test still pins "a TOTP-only account's 2FA prompt does not ask".
        advanceUntilIdle()
        asked = 0
        assertEquals(
            SecondFactorPrompt.STANDARD,
            loginWithMethods(h, listOf("totp")).twoFactorPrompt
        )
        assertEquals(0, asked)
    }

    // --- Issue #1293: the passkey ceremony ---

    private val context = mockk<android.content.Context>(relaxed = true)

    private fun TestScope.passkeyStep(h: Harness, methods: List<String> = listOf("webauthn")) {
        loginWithMethods(h, methods)
        coEvery { h.authRepository.beginPasskeyLogin() } returns Result.success(
            """{"publicKey":{"challenge":"c"}}"""
        )
    }

    @Test
    fun `a passkey completes the login through the repository and emits LoggedIn`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val h = harness(passkeyAvailable = true)
            passkeyStep(h)
            h.passkeyClient.getResult = PasskeyResult.Success("""{"id":"asserted"}""")
            coEvery {
                h.authRepository.completePasskeyLogin(
                    """{"id":"asserted"}"""
                )
            } returns Result.success(Unit)

            h.viewModel.events.test {
                h.viewModel.onUsePasskey(context)
                advanceUntilIdle()
                assertEquals(LoginEvent.ServerUrlUpdated, awaitItem())
                assertEquals(LoginEvent.LoggedIn, awaitItem())
            }

            // The server's begin body reached Credential Manager verbatim.
            assertEquals(listOf("""{"publicKey":{"challenge":"c"}}"""), h.passkeyClient.requested)
            assertFalse(h.viewModel.uiState.value.isLoading)
        }

    @Test
    fun `the passkey action is ignored when the prompt does not offer it`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val h = harness(passkeyAvailable = false)
            passkeyStep(h)

            h.viewModel.onUsePasskey(context)
            advanceUntilIdle()

            coVerify(exactly = 0) { h.authRepository.beginPasskeyLogin() }
            assertTrue(h.passkeyClient.requested.isEmpty())
        }

    @Test
    fun `a user cancel is silent and leaves the step and the code field intact`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val h = harness(passkeyAvailable = true)
            passkeyStep(h)
            h.passkeyClient.getResult = PasskeyResult.Cancelled

            h.viewModel.onUsePasskey(context)
            advanceUntilIdle()

            val state = h.viewModel.uiState.value
            assertTrue(state.twoFactorStep)
            assertFalse(state.isLoading)
            assertNull(state.errorRes)
            assertNull(state.error)
            assertEquals(SecondFactorPrompt.PASSKEY_OR_RECOVERY_CODE, state.twoFactorPrompt)
            coVerify(exactly = 0) { h.authRepository.completePasskeyLogin(any()) }
        }

    @Test
    fun `an association failure degrades to the code-only prompt with its own reason`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val h = harness(passkeyAvailable = true)
            passkeyStep(h)
            h.passkeyClient.getResult = PasskeyResult.NotAssociated

            h.viewModel.onUsePasskey(context)
            advanceUntilIdle()

            val state = h.viewModel.uiState.value
            assertEquals(SecondFactorPrompt.RECOVERY_CODE_ONLY, state.twoFactorPrompt)
            assertEquals(PasskeyIssue.NOT_ASSOCIATED, state.passkeyIssue)
            assertTrue(state.twoFactorStep)
            assertNull(state.errorRes)
        }

    @Test
    fun `a mixed account with no provider keeps the field and notes the missing provider`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val h = harness(passkeyAvailable = true)
            passkeyStep(h, listOf("totp", "webauthn"))
            h.passkeyClient.getResult = PasskeyResult.NoProvider

            h.viewModel.onUsePasskey(context)
            advanceUntilIdle()

            val state = h.viewModel.uiState.value
            assertEquals(SecondFactorPrompt.CODE_WITH_PASSKEY_NOTE, state.twoFactorPrompt)
            assertEquals(PasskeyIssue.NO_PROVIDER, state.passkeyIssue)
        }

    @Test
    fun `the degraded state survives a wrong code and is cleared by going back`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val h = harness(passkeyAvailable = true)
            passkeyStep(h)
            h.passkeyClient.getResult = PasskeyResult.NotAssociated
            h.viewModel.onUsePasskey(context)
            advanceUntilIdle()
            coEvery {
                h.authRepository.complete2faLogin(
                    "bad"
                )
            } returns Result.failure(ApiError.Client(400, "Invalid"))

            h.viewModel.onSubmitTwoFactorCode("bad")
            advanceUntilIdle()
            assertEquals(PasskeyIssue.NOT_ASSOCIATED, h.viewModel.uiState.value.passkeyIssue)

            h.viewModel.onBackToCredentials()
            assertNull(h.viewModel.uiState.value.passkeyIssue)
        }

    @Test
    fun `no matching passkey on this device shows a hint and keeps the passkey action`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val h = harness(passkeyAvailable = true)
            passkeyStep(h)
            h.passkeyClient.getResult = PasskeyResult.NoMatchingPasskey

            h.viewModel.onUsePasskey(context)
            advanceUntilIdle()

            val state = h.viewModel.uiState.value
            assertEquals(R.string.login_error_passkey_no_match, state.errorRes)
            assertEquals(SecondFactorPrompt.PASSKEY_OR_RECOVERY_CODE, state.twoFactorPrompt)
        }

    @Test
    fun `a generic ceremony failure shows the passkey-failed message`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val h = harness(passkeyAvailable = true)
            passkeyStep(h)
            for (result in listOf(PasskeyResult.Failed("boom"), PasskeyResult.AlreadyRegistered)) {
                h.passkeyClient.getResult = result
                h.viewModel.onErrorShown()
                h.viewModel.onUsePasskey(context)
                advanceUntilIdle()
                assertEquals(
                    R.string.login_error_passkey_failed,
                    h.viewModel.uiState.value.errorRes
                )
            }
        }

    @Test
    fun `an expired challenge at begin returns to the credentials step`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val h = harness(passkeyAvailable = true)
            passkeyStep(h)
            coEvery { h.authRepository.beginPasskeyLogin() } returns Result.failure(
                ApiError.Client(401, "expired")
            )

            h.viewModel.onUsePasskey(context)
            advanceUntilIdle()

            val state = h.viewModel.uiState.value
            assertFalse(state.twoFactorStep)
            assertEquals(R.string.login_error_two_factor_expired, state.errorRes)
            assertTrue(h.passkeyClient.requested.isEmpty())
        }

    @Test
    fun `other begin failures show passkey-failed and stay on the step`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val h = harness(passkeyAvailable = true)
            passkeyStep(h)
            coEvery { h.authRepository.beginPasskeyLogin() } returns Result.failure(
                ApiError.Client(409, "No passkey")
            )

            h.viewModel.onUsePasskey(context)
            advanceUntilIdle()

            val state = h.viewModel.uiState.value
            assertTrue(state.twoFactorStep)
            assertEquals(R.string.login_error_passkey_failed, state.errorRes)
        }

    @Test
    fun `a rejected assertion stays on the step so a retry or a code is possible`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val h = harness(passkeyAvailable = true)
            passkeyStep(h)
            coEvery { h.authRepository.completePasskeyLogin(any()) } returns
                Result.failure(ApiError.Client(401, "Passkey could not be verified"))

            h.viewModel.onUsePasskey(context)
            advanceUntilIdle()

            val state = h.viewModel.uiState.value
            assertTrue(state.twoFactorStep)
            assertEquals(R.string.login_error_passkey_failed, state.errorRes)
            assertFalse(state.isLoading)
        }

    @Test
    fun `a passkey lockout surfaces the server text`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(passkeyAvailable = true)
        passkeyStep(h)
        coEvery { h.authRepository.completePasskeyLogin(any()) } returns
            Result.failure(ApiError.Client(429, "Too many failed login attempts"))

        h.viewModel.onUsePasskey(context)
        advanceUntilIdle()

        assertTrue(h.viewModel.uiState.value.twoFactorStep)
        assertEquals("Too many failed login attempts", h.viewModel.uiState.value.error?.message)
    }

    @Test
    fun `a second tap while the ceremony runs is ignored`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(passkeyAvailable = true)
        passkeyStep(h)
        coEvery { h.authRepository.completePasskeyLogin(any()) } returns Result.success(Unit)

        h.viewModel.onUsePasskey(context)
        h.viewModel.onUsePasskey(context)
        advanceUntilIdle()

        coVerify(exactly = 1) { h.authRepository.beginPasskeyLogin() }
    }

    @Test
    fun `the recovery code path stays reachable and a wrong code keeps the degraded prompt`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val h = harness()
            loginWithMethods(h, listOf("webauthn"))
            coEvery { h.authRepository.complete2faLogin("AAAAA-BBBBB-CCCCC") } returns
                Result.failure(ApiError.Client(400, "Invalid"))

            h.viewModel.onSubmitTwoFactorCode("AAAAA-BBBBB-CCCCC")
            advanceUntilIdle()

            coVerify(exactly = 1) { h.authRepository.complete2faLogin("AAAAA-BBBBB-CCCCC") }
            val state = h.viewModel.uiState.value
            assertTrue(state.twoFactorStep)
            assertEquals(SecondFactorPrompt.RECOVERY_CODE_ONLY, state.twoFactorPrompt)
            assertEquals(R.string.login_error_two_factor_invalid, state.errorRes)
        }

    @Test
    fun `a recovery code completes a passkey-only login`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness()
        loginWithMethods(h, listOf("webauthn"))
        h.viewModel.events.test {
            assertEquals(LoginEvent.ServerUrlUpdated, awaitItem()) // buffered from the password step
            h.viewModel.onSubmitTwoFactorCode("AAAAA-BBBBB-CCCCC")
            advanceUntilIdle()
            assertEquals(LoginEvent.LoggedIn, awaitItem())
        }
    }

    @Test
    fun `going back to credentials clears the passkey prompt`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness()
        loginWithMethods(h, listOf("webauthn"))
        h.viewModel.onBackToCredentials()
        val state = h.viewModel.uiState.value
        assertFalse(state.twoFactorStep)
        assertEquals(SecondFactorPrompt.STANDARD, state.twoFactorPrompt)
        assertNull(state.twoFactorMethods)
    }

    @Test
    fun `an expired challenge from a passkey-only login returns to credentials with the expiry error`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val h = harness()
            loginWithMethods(h, listOf("webauthn"))
            coEvery {
                h.authRepository.complete2faLogin(
                    any()
                )
            } returns Result.failure(ApiError.Client(401, "expired"))
            h.viewModel.onSubmitTwoFactorCode("x")
            advanceUntilIdle()
            val state = h.viewModel.uiState.value
            assertFalse(state.twoFactorStep)
            assertEquals(R.string.login_error_two_factor_expired, state.errorRes)
        }

    // Regression (issue #814): non-2FA password login is untouched.
    @Test
    fun `non 2fa login never enters the code step`() = runTest(mainDispatcherRule.testDispatcher) {
        val h = harness()
        coEvery { h.authRepository.login(any(), any()) } returns
            Result.success(LoginOutcome.SessionEstablished)

        submit(h)
        advanceUntilIdle()

        assertFalse(h.viewModel.uiState.value.twoFactorStep)
    }

    @Test
    fun `2fa password failure stays on the credentials step`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness()
        coEvery { h.authRepository.login(any(), any()) } returns Result.failure(
            ApiError.Client(401, "Invalid username or password")
        )

        submit(h, password = "wrong")
        advanceUntilIdle()

        assertFalse(h.viewModel.uiState.value.twoFactorStep)
        assertEquals(R.string.login_error_invalid_credentials, h.viewModel.uiState.value.errorRes)
    }

    // N8 (#814): the whole flow must finish before LoggedIn is emitted (the
    // screen fires the autofill "save password" commit only on LoggedIn).
    @Test
    fun `2fa code success emits LoggedIn`() = runTest(mainDispatcherRule.testDispatcher) {
        val h = harness()
        coEvery { h.authRepository.login("alice", "secret") } returns
            Result.success(LoginOutcome.TwoFactorRequired())
        coEvery { h.authRepository.complete2faLogin("123456") } returns Result.success(Unit)

        h.viewModel.events.test {
            submit(h)
            assertTrue(awaitItem() is LoginEvent.ServerUrlUpdated)
            h.viewModel.onSubmitTwoFactorCode("123456")
            assertTrue(awaitItem() is LoginEvent.LoggedIn)
        }
        assertFalse(h.viewModel.uiState.value.isLoading)
        coVerify { h.authRepository.complete2faLogin("123456") }
    }

    @Test
    fun `wrong 2fa code keeps the code step and shows an invalid code error`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness()
        coEvery { h.authRepository.login("alice", "secret") } returns
            Result.success(LoginOutcome.TwoFactorRequired())
        coEvery { h.authRepository.complete2faLogin("000000") } returns
            Result.failure(ApiError.Client(400, "Invalid value for field 'code'"))

        submit(h)
        advanceUntilIdle()
        h.viewModel.onSubmitTwoFactorCode("000000")
        advanceUntilIdle()

        val state = h.viewModel.uiState.value
        assertTrue(state.twoFactorStep)
        assertEquals(R.string.login_error_two_factor_invalid, state.errorRes)
        assertFalse(state.isLoading)
    }

    // Issue #4190: a failed second factor must not rebuild the screen state.
    private fun TestScope.failTwoFactor(failure: Throwable): Pair<LoginUiState, LoginUiState> {
        val h = harness(
            storedServerUrl = "https://a.example.com",
            passkeyAvailable = true,
            biometricAvailable = true,
            profiles = MutableStateFlow(listOf(alpha, beta)),
            activeProfile = MutableStateFlow(alpha)
        )
        coEvery { h.authRepository.login("alice", "secret") } returns
            Result.success(LoginOutcome.TwoFactorRequired())
        coEvery { h.authRepository.complete2faLogin("000000") } returns Result.failure(failure)
        advanceUntilIdle()
        submit(h, serverUrl = "https://a.example.com")
        advanceUntilIdle()
        val before = h.viewModel.uiState.value
        assertEquals(listOf("a", "b"), before.servers.map { it.id })
        assertTrue(before.passkeyAvailable)
        assertTrue(before.biometricAvailable)

        h.viewModel.onSubmitTwoFactorCode("000000")
        advanceUntilIdle()
        return before to h.viewModel.uiState.value
    }

    private fun assertScreenStateKept(before: LoginUiState, after: LoginUiState) {
        assertEquals(before.servers, after.servers)
        assertEquals(before.passkeyAvailable, after.passkeyAvailable)
        assertEquals(before.biometricAvailable, after.biometricAvailable)
        assertEquals(before.localProfileActive, after.localProfileActive)
        assertEquals(before.serverUrlRevision, after.serverUrlRevision)
        assertEquals(before.addingServer, after.addingServer)
        assertEquals(before.serverUrl, after.serverUrl)
    }

    @Test
    fun `a wrong 2fa code preserves remembered servers and capability flags`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (before, after) = failTwoFactor(ApiError.Client(400, "Invalid value for field 'code'"))

        assertScreenStateKept(before, after)
        assertTrue(after.twoFactorStep)
        assertEquals(R.string.login_error_two_factor_invalid, after.errorRes)
        assertFalse(after.isLoading)
    }

    @Test
    fun `an expired 2fa challenge preserves remembered servers and capability flags`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (before, after) = failTwoFactor(ApiError.Client(401, "expired"))

        assertScreenStateKept(before, after)
        assertFalse(after.twoFactorStep)
        assertEquals(R.string.login_error_two_factor_expired, after.errorRes)
    }

    @Test
    fun `a 2fa lockout preserves remembered servers and capability flags`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val lockout = ApiError.Client(429, "Too many attempts")

        val (before, after) = failTwoFactor(lockout)

        assertScreenStateKept(before, after)
        assertTrue(after.twoFactorStep)
        assertEquals(lockout, after.error)
        assertNull(after.errorRes)
    }

    @Test
    fun `a transient 2fa failure keeps the code step and screen state`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val (before, after) = failTwoFactor(java.io.IOException("offline"))

        assertScreenStateKept(before, after)
        assertTrue(after.twoFactorStep)
        assertEquals(R.string.login_error_two_factor_invalid, after.errorRes)
        assertNull(after.error)
    }

    // N8 (#814): an expired/consumed challenge must restart at step 1, not
    // wedge the UI on the code step (a retry there can never succeed).
    @Test
    fun `expired 2fa challenge returns to the credentials step`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness()
        coEvery { h.authRepository.login("alice", "secret") } returns
            Result.success(LoginOutcome.TwoFactorRequired())
        coEvery { h.authRepository.complete2faLogin(any()) } returns Result.failure(
            ApiError.Client(401, "Invalid or expired two-factor session. Please sign in again.")
        )

        submit(h)
        advanceUntilIdle()
        assertTrue(h.viewModel.uiState.value.twoFactorStep)

        h.viewModel.onSubmitTwoFactorCode("123456")
        advanceUntilIdle()

        val state = h.viewModel.uiState.value
        assertFalse("must return to the credentials step", state.twoFactorStep)
        assertEquals(R.string.login_error_two_factor_expired, state.errorRes)
        assertFalse(state.isLoading)
    }

    // N8 (#814): the 429 lockout must surface the server's message and stop —
    // mirror the web's auth.ts 429 branch rather than a generic invalid-code.
    @Test
    fun `2fa lockout surfaces the server lockout text`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness()
        coEvery { h.authRepository.login("alice", "secret") } returns
            Result.success(LoginOutcome.TwoFactorRequired())
        coEvery { h.authRepository.complete2faLogin(any()) } returns Result.failure(
            ApiError.Client(429, "Too many failed login attempts. Please try again later.")
        )

        submit(h)
        advanceUntilIdle()
        h.viewModel.onSubmitTwoFactorCode("123456")
        advanceUntilIdle()

        val state = h.viewModel.uiState.value
        assertTrue(state.twoFactorStep)
        assertEquals(
            "Too many failed login attempts. Please try again later.",
            state.error?.message
        )
        assertFalse(state.isLoading)
    }

    @Test
    fun `back to credentials leaves the code step`() = runTest(mainDispatcherRule.testDispatcher) {
        val h = harness()
        coEvery { h.authRepository.login(any(), any()) } returns
            Result.success(LoginOutcome.TwoFactorRequired())

        submit(h)
        advanceUntilIdle()
        assertTrue(h.viewModel.uiState.value.twoFactorStep)

        h.viewModel.onBackToCredentials()

        assertFalse(h.viewModel.uiState.value.twoFactorStep)
        assertNull(h.viewModel.uiState.value.errorRes)
    }

    @Test
    fun `api token mode validates the token prefix`() = runTest(mainDispatcherRule.testDispatcher) {
        val h = harness()
        h.viewModel.onModeChange(LoginMode.API_TOKEN)
        submit(h, apiToken = "not-a-token")
        advanceUntilIdle()

        assertEquals(R.string.login_error_token_prefix, h.viewModel.uiState.value.errorRes)
        coVerify(exactly = 0) { h.authRepository.loginWithApiToken(any()) }
    }

    // Regression (issue #814): API-token login bypasses 2FA and is untouched.
    @Test
    fun `successful api token login emits LoggedIn`() = runTest(mainDispatcherRule.testDispatcher) {
        val h = harness()
        coEvery {
            h.authRepository.loginWithApiToken(
                "mycorrhizal_abc"
            )
        } returns Result.success(Unit)

        h.viewModel.onModeChange(LoginMode.API_TOKEN)
        h.viewModel.events.test {
            submit(h, apiToken = "mycorrhizal_abc")
            assertTrue(awaitItem() is LoginEvent.ServerUrlUpdated)
            assertTrue(awaitItem() is LoginEvent.LoggedIn)
        }
        assertFalse(h.viewModel.uiState.value.twoFactorStep)
    }

    // --- Discussion #2355: passwordless passkey from the credentials step ---

    @Test
    fun `the credentials step offers passkey sign-in when the gate is open`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(passkeyAvailable = true)
        advanceUntilIdle()

        assertTrue(h.viewModel.uiState.value.passkeyAvailable)
    }

    @Test
    fun `the credentials step hides passkey sign-in when the gate is closed`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(passkeyAvailable = false)
        advanceUntilIdle()

        assertFalse(h.viewModel.uiState.value.passkeyAvailable)
    }

    @Test
    fun `passwordless passkey completes the login and emits LoggedIn`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(
            storedServerUrl = "https://crm.example.com",
            passkeyAvailable = true
        )
        advanceUntilIdle()
        val challenge = PasswordlessPasskeyChallenge(
            "tok-1",
            """{"publicKey":{"challenge":"c"}}"""
        )
        coEvery { h.authRepository.beginPasswordlessPasskeyLogin() } returns
            Result.success(challenge)
        h.passkeyClient.getResult = PasskeyResult.Success("""{"id":"asserted"}""")
        coEvery {
            h.authRepository.completePasswordlessPasskeyLogin(
                challenge,
                """{"id":"asserted"}"""
            )
        } returns Result.success(Unit)

        h.viewModel.events.test {
            h.viewModel.onUsePasswordlessPasskey(context)
            advanceUntilIdle()
            assertEquals(LoginEvent.ServerUrlUpdated, awaitItem())
            assertEquals(LoginEvent.LoggedIn, awaitItem())
        }

        assertEquals(
            listOf("""{"publicKey":{"challenge":"c"}}"""),
            h.passkeyClient.requested
        )
        assertFalse(h.viewModel.uiState.value.isLoading)
    }

    @Test
    fun `a dismissed passwordless prompt is silent and keeps the form`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(
            storedServerUrl = "https://crm.example.com",
            passkeyAvailable = true
        )
        advanceUntilIdle()
        coEvery { h.authRepository.beginPasswordlessPasskeyLogin() } returns
            Result.success(PasswordlessPasskeyChallenge("tok", "{}"))
        h.passkeyClient.getResult = PasskeyResult.Cancelled

        h.viewModel.onUsePasswordlessPasskey(context)
        advanceUntilIdle()

        val state = h.viewModel.uiState.value
        assertFalse(state.isLoading)
        assertNull(state.errorRes)
        assertNull(state.error)
        assertTrue(state.passkeyAvailable)
    }

    @Test
    fun `no matching passwordless passkey points at the password form`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(
            storedServerUrl = "https://crm.example.com",
            passkeyAvailable = true
        )
        advanceUntilIdle()
        coEvery { h.authRepository.beginPasswordlessPasskeyLogin() } returns
            Result.success(PasswordlessPasskeyChallenge("tok", "{}"))
        h.passkeyClient.getResult = PasskeyResult.NoMatchingPasskey

        h.viewModel.onUsePasswordlessPasskey(context)
        advanceUntilIdle()

        assertEquals(
            R.string.login_error_passkey_no_match_password,
            h.viewModel.uiState.value.errorRes
        )
        assertFalse(h.viewModel.uiState.value.isLoading)
    }

    @Test
    fun `a closed server gate explains and never prompts the provider`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(
            storedServerUrl = "https://crm.example.com",
            passkeyAvailable = false
        )
        advanceUntilIdle()

        h.viewModel.onUsePasswordlessPasskey(context)
        advanceUntilIdle()

        assertEquals(
            R.string.login_error_passkey_unavailable_password,
            h.viewModel.uiState.value.errorRes
        )
        assertFalse(h.viewModel.uiState.value.passkeyAvailable)
        coVerify(exactly = 0) { h.authRepository.beginPasswordlessPasskeyLogin() }
        assertTrue(h.passkeyClient.requested.isEmpty())
    }

    @Test
    fun `association and provider failures hide the passwordless action`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        for (failure in listOf(PasskeyResult.NotAssociated, PasskeyResult.NoProvider)) {
            val h = harness(
                storedServerUrl = "https://crm.example.com",
                passkeyAvailable = true
            )
            advanceUntilIdle()
            coEvery { h.authRepository.beginPasswordlessPasskeyLogin() } returns
                Result.success(PasswordlessPasskeyChallenge("tok", "{}"))
            h.passkeyClient.getResult = failure

            h.viewModel.onUsePasswordlessPasskey(context)
            advanceUntilIdle()

            assertEquals(
                R.string.login_error_passkey_unavailable_password,
                h.viewModel.uiState.value.errorRes
            )
            assertFalse(h.viewModel.uiState.value.passkeyAvailable)
        }
    }

    @Test
    fun `a passwordless begin failure explains why and does not prompt`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(
            storedServerUrl = "https://crm.example.com",
            passkeyAvailable = true
        )
        advanceUntilIdle()
        coEvery { h.authRepository.beginPasswordlessPasskeyLogin() } returns
            Result.failure(ApiError.Client(409, "FRONTEND_URL is not configured"))

        h.viewModel.onUsePasswordlessPasskey(context)
        advanceUntilIdle()

        assertEquals(
            R.string.login_error_passkey_unavailable_password,
            h.viewModel.uiState.value.errorRes
        )
        assertTrue(h.passkeyClient.requested.isEmpty())
    }

    @Test
    fun `a rejected passwordless assertion points at the password form`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(
            storedServerUrl = "https://crm.example.com",
            passkeyAvailable = true
        )
        advanceUntilIdle()
        val challenge = PasswordlessPasskeyChallenge("tok", "{}")
        coEvery { h.authRepository.beginPasswordlessPasskeyLogin() } returns
            Result.success(challenge)
        coEvery {
            h.authRepository.completePasswordlessPasskeyLogin(any(), any())
        } returns Result.failure(ApiError.Client(401, "Passkey could not be verified"))

        h.viewModel.onUsePasswordlessPasskey(context)
        advanceUntilIdle()

        assertEquals(
            R.string.login_error_passkey_failed_password,
            h.viewModel.uiState.value.errorRes
        )
        assertFalse(h.viewModel.uiState.value.isLoading)
    }

    @Test
    fun `a passwordless lockout surfaces the server text`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(
            storedServerUrl = "https://crm.example.com",
            passkeyAvailable = true
        )
        advanceUntilIdle()
        val challenge = PasswordlessPasskeyChallenge("tok", "{}")
        coEvery { h.authRepository.beginPasswordlessPasskeyLogin() } returns
            Result.success(challenge)
        coEvery {
            h.authRepository.completePasswordlessPasskeyLogin(any(), any())
        } returns Result.failure(ApiError.Client(429, "Too many failed login attempts"))

        h.viewModel.onUsePasswordlessPasskey(context)
        advanceUntilIdle()

        assertEquals(
            "Too many failed login attempts",
            h.viewModel.uiState.value.error?.message
        )
        assertFalse(h.viewModel.uiState.value.isLoading)
    }

    @Test
    fun `passwordless passkey validates the server url before prompting`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(passkeyAvailable = true)
        advanceUntilIdle()

        h.viewModel.onUsePasswordlessPasskey(context)
        advanceUntilIdle()

        assertEquals(R.string.login_error_valid_server_url, h.viewModel.uiState.value.errorRes)
        coVerify(exactly = 0) { h.authRepository.beginPasswordlessPasskeyLogin() }
    }

    @Test
    fun `a provider failure on passwordless passkey points at the password form`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(
            storedServerUrl = "https://crm.example.com",
            passkeyAvailable = true
        )
        advanceUntilIdle()
        coEvery { h.authRepository.beginPasswordlessPasskeyLogin() } returns
            Result.success(PasswordlessPasskeyChallenge("tok", "{}"))
        h.passkeyClient.getResult = PasskeyResult.Failed("provider blew up")

        h.viewModel.onUsePasswordlessPasskey(context)
        advanceUntilIdle()

        assertEquals(
            R.string.login_error_passkey_failed_password,
            h.viewModel.uiState.value.errorRes
        )
        assertFalse(h.viewModel.uiState.value.isLoading)
    }

    @Test
    fun `biometric re-auth validates the server url before prompting`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(passkeyAvailable = false, biometricAvailable = true)
        advanceUntilIdle()

        h.viewModel.onUseBiometric(biometricActivity)
        advanceUntilIdle()

        assertEquals(R.string.login_error_valid_server_url, h.viewModel.uiState.value.errorRes)
        assertEquals(0, h.localAuthPrompt.calls)
    }

    @Test
    fun `a biometric prompt error shows the retry message`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(
            storedServerUrl = "https://crm.example.com",
            biometricAvailable = true,
            localAuthOutcome = LocalAuthOutcome.ERROR
        )
        advanceUntilIdle()

        h.viewModel.onUseBiometric(biometricActivity)
        advanceUntilIdle()

        assertEquals(
            R.string.login_error_biometric_failed,
            h.viewModel.uiState.value.errorRes
        )
        assertFalse(h.viewModel.uiState.value.isLoading)
    }

    @Test
    fun `a grant removed between the gate check and the prompt stays unavailable`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(
            storedServerUrl = "https://crm.example.com",
            biometricAvailable = true,
            deviceGrantToken = null
        )
        advanceUntilIdle()

        h.viewModel.onUseBiometric(biometricActivity)
        advanceUntilIdle()

        assertEquals(
            R.string.login_error_biometric_unavailable,
            h.viewModel.uiState.value.errorRes
        )
        assertFalse(h.viewModel.uiState.value.biometricAvailable)
        coVerify(exactly = 0) { h.authRepository.loginWithDeviceGrant(any()) }
    }

    @Test
    fun `a generic biometric exchange failure points at the password`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(
            storedServerUrl = "https://crm.example.com",
            biometricAvailable = true
        )
        advanceUntilIdle()
        coEvery { h.authRepository.loginWithDeviceGrant(any()) } returns
            Result.failure(ApiError.Server(500, "boom"))

        h.viewModel.onUseBiometric(biometricActivity)
        advanceUntilIdle()

        assertEquals(
            R.string.login_error_biometric_failed,
            h.viewModel.uiState.value.errorRes
        )
        assertFalse(h.viewModel.uiState.value.isLoading)
    }

    @Test
    fun `a second passwordless tap while the ceremony runs is ignored`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(
            storedServerUrl = "https://crm.example.com",
            passkeyAvailable = true
        )
        advanceUntilIdle()
        val challenge = PasswordlessPasskeyChallenge("tok", "{}")
        coEvery { h.authRepository.beginPasswordlessPasskeyLogin() } returns
            Result.success(challenge)
        coEvery {
            h.authRepository.completePasswordlessPasskeyLogin(any(), any())
        } returns Result.success(Unit)

        h.viewModel.onUsePasswordlessPasskey(context)
        h.viewModel.onUsePasswordlessPasskey(context)
        advanceUntilIdle()

        coVerify(exactly = 1) { h.authRepository.beginPasswordlessPasskeyLogin() }
    }

    // --- Issue #722 follow-up: login-screen biometric re-auth ---

    private val biometricActivity = mockk<Activity>(relaxed = true)

    @Test
    fun `the credentials step offers biometrics when a grant exists and the device supports it`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val h = harness(
                storedServerUrl = "https://crm.example.com",
                biometricAvailable = true
            )
            advanceUntilIdle()

            assertTrue(h.viewModel.uiState.value.biometricAvailable)
        }

    @Test
    fun `an enrollment completed while the login view model is alive enables biometric sign-in`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val h = harness(
                storedServerUrl = "https://crm.example.com",
                biometricAvailable = false
            )
            advanceUntilIdle()
            assertFalse(h.viewModel.uiState.value.biometricAvailable)

            // The post-login offer (or Settings -> App lock) enrolls this device
            // while this ViewModel survives in the background. The grant and the
            // device capability become true, then the preference flips to ENROLLED.
            coEvery { h.deviceGrantRepository.hasStoredGrantFor(any()) } returns true
            every { h.localAuthCapabilities.canEnableLocalAuth() } returns true
            h.enrollmentStatus.value = BiometricEnrollmentStatus.ENROLLED
            advanceUntilIdle()

            assertTrue(
                "the login surface must offer biometrics after an in-session enrollment",
                h.viewModel.uiState.value.biometricAvailable
            )
        }

    @Test
    fun `removing the enrollment while the login view model is alive hides biometric sign-in`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val h = harness(
                storedServerUrl = "https://crm.example.com",
                biometricAvailable = true
            )
            advanceUntilIdle()
            assertTrue(h.viewModel.uiState.value.biometricAvailable)

            coEvery { h.deviceGrantRepository.hasStoredGrantFor(any()) } returns false
            h.enrollmentStatus.value = BiometricEnrollmentStatus.OPTED_OUT
            advanceUntilIdle()

            assertFalse(h.viewModel.uiState.value.biometricAvailable)
        }

    @Test
    fun `biometric re-auth prompts then exchanges the stored grant for a session`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(
            storedServerUrl = "https://crm.example.com",
            biometricAvailable = true
        )
        advanceUntilIdle()
        coEvery { h.authRepository.loginWithDeviceGrant("grant-token") } returns
            Result.success(Unit)

        h.viewModel.events.test {
            h.viewModel.onUseBiometric(biometricActivity)
            advanceUntilIdle()
            assertEquals(LoginEvent.ServerUrlUpdated, awaitItem())
            assertEquals(LoginEvent.LoggedIn, awaitItem())
        }

        assertEquals(1, h.localAuthPrompt.calls)
        assertFalse(h.viewModel.uiState.value.isLoading)
    }

    @Test
    fun `a dismissed biometric prompt is silent`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(
            storedServerUrl = "https://crm.example.com",
            biometricAvailable = true,
            localAuthOutcome = LocalAuthOutcome.CANCELLED
        )
        advanceUntilIdle()

        h.viewModel.onUseBiometric(biometricActivity)
        advanceUntilIdle()

        val state = h.viewModel.uiState.value
        assertFalse(state.isLoading)
        assertNull(state.errorRes)
        assertNull(state.error)
        assertTrue(state.biometricAvailable)
        coVerify(exactly = 0) { h.authRepository.loginWithDeviceGrant(any()) }
    }

    @Test
    fun `an unavailable local check hides the action and points at the password`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(
            storedServerUrl = "https://crm.example.com",
            biometricAvailable = true,
            localAuthOutcome = LocalAuthOutcome.NOT_AVAILABLE
        )
        advanceUntilIdle()

        h.viewModel.onUseBiometric(biometricActivity)
        advanceUntilIdle()

        assertEquals(
            R.string.login_error_biometric_unavailable,
            h.viewModel.uiState.value.errorRes
        )
        assertFalse(h.viewModel.uiState.value.biometricAvailable)
    }

    @Test
    fun `a revoked grant hides biometric sign-in and points at the password`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(
            storedServerUrl = "https://crm.example.com",
            biometricAvailable = true
        )
        advanceUntilIdle()
        coEvery { h.authRepository.loginWithDeviceGrant(any()) } returns
            Result.failure(ApiError.Client(401, "Unknown grant"))

        h.viewModel.onUseBiometric(biometricActivity)
        advanceUntilIdle()

        assertEquals(
            R.string.login_error_biometric_unavailable,
            h.viewModel.uiState.value.errorRes
        )
        assertFalse(h.viewModel.uiState.value.biometricAvailable)
    }

    @Test
    fun `a biometric lockout surfaces the server text`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(
            storedServerUrl = "https://crm.example.com",
            biometricAvailable = true
        )
        advanceUntilIdle()
        coEvery { h.authRepository.loginWithDeviceGrant(any()) } returns
            Result.failure(ApiError.Client(429, "Too many failed login attempts"))

        h.viewModel.onUseBiometric(biometricActivity)
        advanceUntilIdle()

        assertEquals(
            "Too many failed login attempts",
            h.viewModel.uiState.value.error?.message
        )
        assertFalse(h.viewModel.uiState.value.isLoading)
    }

    @Test
    fun `no grant means no biometric prompt`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(
            storedServerUrl = "https://crm.example.com",
            biometricAvailable = false
        )
        advanceUntilIdle()

        h.viewModel.onUseBiometric(biometricActivity)
        advanceUntilIdle()

        assertEquals(
            R.string.login_error_biometric_unavailable,
            h.viewModel.uiState.value.errorRes
        )
        assertEquals(0, h.localAuthPrompt.calls)
        coVerify(exactly = 0) { h.authRepository.loginWithDeviceGrant(any()) }
    }

    @Test
    fun `editing the server url hides a grant belonging to another profile`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness(
            storedServerUrl = "https://crm.example.com",
            biometricAvailable = true
        )
        advanceUntilIdle()
        assertTrue(h.viewModel.uiState.value.biometricAvailable)

        // The harness only has a grant for the stored URL; the gate must close
        // once the form points elsewhere.
        coEvery {
            h.deviceGrantRepository.hasStoredGrantFor("https://other.example.com")
        } returns false
        h.viewModel.onServerUrlChange("https://other.example.com")
        advanceUntilIdle()

        assertFalse(h.viewModel.uiState.value.biometricAvailable)
    }

    // Issue #678: the authenticating leg of the session state machine. While a
    // login attempt is in flight the UI must show the loading state; it must
    // not be possible to wedge it by submitting again mid-flight.
    @Test
    fun `an in-flight login shows loading until it resolves`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness()
        val gate = kotlinx.coroutines.CompletableDeferred<Result<LoginOutcome>>()
        coEvery { h.authRepository.login("alice", "secret") } coAnswers { gate.await() }

        submit(h)
        advanceUntilIdle()
        assertTrue(
            "authenticating state must be visible mid-flight",
            h.viewModel.uiState.value.isLoading
        )

        gate.complete(Result.success(LoginOutcome.SessionEstablished))
        advanceUntilIdle()
        assertFalse(h.viewModel.uiState.value.isLoading)
    }

    @Test
    fun `submitting again while a login is in flight is ignored`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness()
        val gate = kotlinx.coroutines.CompletableDeferred<Result<LoginOutcome>>()
        coEvery { h.authRepository.login("alice", "secret") } coAnswers { gate.await() }

        submit(h)
        advanceUntilIdle()
        submit(h)
        advanceUntilIdle()

        coVerify(exactly = 1) { h.authRepository.login("alice", "secret") }

        gate.complete(Result.success(LoginOutcome.SessionEstablished))
        advanceUntilIdle()
    }

    // Issue #678: the re-authenticating leg. A failed attempt leaves the
    // session logged out (the 401 wiring clears it); a subsequent attempt must
    // be able to reach authenticated again — the machine must not wedge on the
    // failure.
    @Test
    fun `a failed login can be retried after the session is cleared`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val h = harness()
        coEvery { h.authRepository.login("alice", any()) } returnsMany listOf(
            Result.failure(ApiError.Client(401, "Invalid credentials")),
            Result.success(LoginOutcome.SessionEstablished)
        )

        submit(h, password = "first-try")
        advanceUntilIdle()
        assertEquals(R.string.login_error_invalid_credentials, h.viewModel.uiState.value.errorRes)
        assertFalse(h.viewModel.uiState.value.isLoading)

        // Re-authentication: the machine must not wedge on the failure — a
        // second attempt resolves to the authenticated (non-loading, no-error)
        // state again.
        submit(h, password = "second-try")
        advanceUntilIdle()
        assertFalse(h.viewModel.uiState.value.isLoading)
        assertNull(h.viewModel.uiState.value.error)
        coVerify(exactly = 2) { h.authRepository.login("alice", any()) }
    }

    // --- Issue #3148: remembered servers on the signed-out surface -----------

    private val alpha = ServerProfile(
        "a",
        ServerProfileKind.Remote("https://a.example.com"),
        "Alpha"
    )
    private val beta = ServerProfile(
        "b",
        ServerProfileKind.Remote("https://b.example.com/api"),
        "Beta"
    )
    private val local = ServerProfile("l", ServerProfileKind.Local, "On this device")

    @Test
    fun `remembered servers list shows remote profiles with host and active flag`() = runTest {
        val h = harness(
            storedServerUrl = "https://a.example.com",
            profiles = MutableStateFlow(listOf(alpha, local, beta)),
            activeProfile = MutableStateFlow(alpha)
        )
        advanceUntilIdle()

        val servers = h.viewModel.uiState.value.servers
        assertEquals(listOf("a", "b"), servers.map { it.id })
        assertEquals(listOf("a.example.com", "b.example.com"), servers.map { it.host })
        assertEquals(listOf(true, false), servers.map { it.active })
    }

    @Test
    fun `selecting a remembered server activates it and fills the field`() = runTest {
        val active = MutableStateFlow<ServerProfile?>(alpha)
        val h = harness(
            storedServerUrl = "https://a.example.com",
            profiles = MutableStateFlow(listOf(alpha, beta)),
            activeProfile = active
        )
        advanceUntilIdle()

        h.viewModel.onSelectServer("b")
        advanceUntilIdle()

        coVerify { h.sessionManager.switchProfile("b", false, false) }
        assertEquals("https://b.example.com/api", h.viewModel.uiState.value.serverUrl)
    }

    @Test
    fun `add server clears the field and the first URL creates a new profile instead of rewriting the old one`() =
        runTest {
            val h = harness(
                storedServerUrl = "https://a.example.com",
                profiles = MutableStateFlow(listOf(alpha)),
                activeProfile = MutableStateFlow(alpha)
            )
            advanceUntilIdle()

            h.viewModel.onAddServer()
            assertEquals("", h.viewModel.uiState.value.serverUrl)
            h.viewModel.onServerUrlChange("https://c.example.com")
            advanceUntilIdle()

            coVerify { h.sessionManager.addRemoteProfile("", "https://c.example.com") }
            coVerify { h.sessionManager.switchProfile("new", false, false) }
            coVerify(exactly = 0) { h.sessionManager.setServerUrl("https://c.example.com") }
        }

    @Test
    fun `forgetting a server removes that profile only after the explicit call`() = runTest {
        val h = harness(
            storedServerUrl = "https://a.example.com",
            profiles = MutableStateFlow(listOf(alpha, beta)),
            activeProfile = MutableStateFlow(alpha)
        )
        advanceUntilIdle()

        h.viewModel.onForgetServer("b")
        advanceUntilIdle()

        coVerify { h.sessionManager.removeProfile("b") }
    }

    @Test
    fun `keystrokes after the first one of a new server wait for the profile switch`() = runTest {
        val h = harness(
            storedServerUrl = "https://a.example.com",
            profiles = MutableStateFlow(listOf(alpha)),
            activeProfile = MutableStateFlow(alpha)
        )
        advanceUntilIdle()
        h.viewModel.onAddServer()

        h.viewModel.onServerUrlChange("h")
        h.viewModel.onServerUrlChange("ht")
        advanceUntilIdle()

        coVerifyOrder {
            h.sessionManager.addRemoteProfile("", "h")
            h.sessionManager.switchProfile("new", false, false)
            h.sessionManager.setServerUrl("ht")
        }
    }

    // --- Issue #3866: drill-in server picker behaviours in the ViewModel ---

    @Test
    fun `selecting a remembered server refreshes sso passkey and biometric availability`() =
        runTest {
            var passkey = false
            val h = harness(
                storedServerUrl = "https://a.example.com",
                passkeyAvailableProvider = { passkey },
                biometricAvailable = false,
                profiles = MutableStateFlow(listOf(alpha, beta)),
                activeProfile = MutableStateFlow(alpha),
                oidcEnabled = false
            )
            advanceUntilIdle()
            val revisionBefore = h.viewModel.uiState.value.serverUrlRevision
            val stateBefore = h.viewModel.uiState.value
            assertEquals("https://a.example.com", stateBefore.serverUrl)
            assertFalse(stateBefore.ssoEnabled)
            assertFalse(stateBefore.passkeyAvailable)
            assertFalse(stateBefore.biometricAvailable)

            passkey = true
            every { h.localAuthCapabilities.canEnableLocalAuth() } returns true
            coEvery {
                h.deviceGrantRepository.hasStoredGrantFor("https://b.example.com/api")
            } returns true
            coEvery { h.authRepository.getAuthConfig() } returns Result.success(
                AuthConfig(enabled = true)
            )

            h.viewModel.onSelectServer("b")
            advanceUntilIdle()

            val state = h.viewModel.uiState.value
            assertEquals("https://b.example.com/api", state.serverUrl)
            assertEquals(revisionBefore + 1, state.serverUrlRevision)
            assertTrue(state.passkeyAvailable)
            assertTrue(state.biometricAvailable)
            assertTrue(state.ssoEnabled)
            coVerify { h.sessionManager.switchProfile("b", false, false) }
        }

    @Test
    fun `an active local profile is reported for the server row`() = runTest {
        val h = harness(
            profiles = MutableStateFlow(listOf(alpha, local)),
            activeProfile = MutableStateFlow(local)
        )
        advanceUntilIdle()

        assertTrue(h.viewModel.uiState.value.localProfileActive)
        assertTrue(h.viewModel.uiState.value.servers.none { it.active })
    }

    @Test
    fun `an active remote profile reports local mode inactive`() = runTest {
        val h = harness(
            storedServerUrl = "https://a.example.com",
            profiles = MutableStateFlow(listOf(alpha, local)),
            activeProfile = MutableStateFlow(alpha)
        )
        advanceUntilIdle()

        assertFalse(h.viewModel.uiState.value.localProfileActive)
    }

    @Test
    fun `forgetting the active server fills the fallback url`() = runTest {
        val h = harness(
            storedServerUrl = "https://a.example.com",
            profiles = MutableStateFlow(listOf(alpha, beta)),
            activeProfile = MutableStateFlow(alpha)
        )
        advanceUntilIdle()
        val revisionBefore = h.viewModel.uiState.value.serverUrlRevision
        coEvery { h.sessionManager.serverUrl() } returns "https://b.example.com/api"

        h.viewModel.onForgetServer("a")
        advanceUntilIdle()

        coVerify { h.sessionManager.removeProfile("a") }
        val state = h.viewModel.uiState.value
        assertEquals("https://b.example.com/api", state.serverUrl)
        assertEquals(revisionBefore + 1, state.serverUrlRevision)
    }

    // Issue #4177: a refused switch shows an error instead of crashing.
    @Test
    fun `selecting a server while a cache wipe is owed shows an error`() = runTest {
        val h = harness(
            storedServerUrl = "https://a.example.com",
            profiles = MutableStateFlow(listOf(alpha, beta)),
            activeProfile = MutableStateFlow(alpha)
        )
        advanceUntilIdle()
        coEvery { h.sessionManager.switchProfile(any(), any(), any()) } throws
            PendingWipeException(IllegalStateException("disk"))

        h.viewModel.onSelectServer("b")
        advanceUntilIdle()

        assertTrue(h.viewModel.uiState.value.error is ApiError.Unknown)
        assertEquals("https://a.example.com", h.viewModel.uiState.value.serverUrl)
    }

    @Test
    fun `a new server that cannot be switched to is dropped and stays being added`() = runTest {
        val h = harness(
            storedServerUrl = "https://a.example.com",
            profiles = MutableStateFlow(listOf(alpha)),
            activeProfile = MutableStateFlow(alpha)
        )
        advanceUntilIdle()
        coEvery { h.sessionManager.switchProfile(any(), any(), any()) } throws
            PendingWipeException(IllegalStateException("disk"))
        coEvery { h.sessionManager.removeProfile(any()) } returns Unit
        h.viewModel.onAddServer()

        h.viewModel.onServerUrlChange("https://c.example.com")
        advanceUntilIdle()

        coVerify { h.sessionManager.removeProfile("new") }
        assertTrue(h.viewModel.uiState.value.addingServer)
        assertTrue(h.viewModel.uiState.value.error is ApiError.Unknown)
    }

    // --- Issue #4316: another server would delete kept calls and texts, so ask ---

    private fun signedOutWithUnsent(count: Int) = harness(
        storedServerUrl = "https://a.example.com",
        profiles = MutableStateFlow(listOf(alpha, beta)),
        activeProfile = MutableStateFlow(alpha)
    ).also { h ->
        coEvery { h.sessionManager.dataAtRisk() } returns DataAtRisk(0, count, 0)
        coEvery { h.sessionManager.switchProfile(any(), false, any()) } returns
            SwitchProfileResult.NeedsConfirmation(DataAtRisk(0, count, 0))
        coEvery { h.sessionManager.switchProfile(any(), true, any()) } returns
            SwitchProfileResult.Switched
    }

    @Test
    fun `selecting a server with unsent items asks, and cancelling changes nothing`() = runTest {
        val h = signedOutWithUnsent(2)
        advanceUntilIdle()

        h.viewModel.onSelectServer("b")
        advanceUntilIdle()

        val asked = h.viewModel.uiState.value
        assertEquals(DataAtRisk(0, 2, 0), h.viewModel.dataLoss.value?.risk)
        assertEquals("https://a.example.com", asked.serverUrl)

        h.viewModel.onDataLoss(DataLossChoice.Cancel)
        advanceUntilIdle()
        assertNull(h.viewModel.dataLoss.value)
        assertEquals("https://a.example.com", h.viewModel.uiState.value.serverUrl)
        coVerify(exactly = 0) { h.sessionManager.switchProfile(any(), true, any()) }
    }

    @Test
    fun `confirming switches to the selected server and discards`() = runTest {
        val h = signedOutWithUnsent(2)
        advanceUntilIdle()
        h.viewModel.onSelectServer("b")
        advanceUntilIdle()

        h.viewModel.onDataLoss(DataLossChoice.Confirm)
        h.viewModel.onDataLoss(DataLossChoice.Confirm)
        advanceUntilIdle()

        coVerify(exactly = 1) { h.sessionManager.switchProfile("b", true, false) }
        assertNull(h.viewModel.dataLoss.value)
        assertEquals("https://b.example.com/api", h.viewModel.uiState.value.serverUrl)
    }

    @Test
    fun `adding a server with unsent items asks before the profile exists`() = runTest {
        val h = signedOutWithUnsent(2)
        advanceUntilIdle()

        h.viewModel.onAddServer()
        h.viewModel.onServerUrlChange("https://c.example.com")
        advanceUntilIdle()

        assertEquals(DataAtRisk(0, 2, 0), h.viewModel.dataLoss.value?.risk)
        coVerify(exactly = 0) { h.sessionManager.addRemoteProfile(any(), any()) }

        h.viewModel.onDataLoss(DataLossChoice.Confirm)
        advanceUntilIdle()
        coVerifyOrder {
            h.sessionManager.addRemoteProfile("", "https://c.example.com")
            h.sessionManager.switchProfile("new", true, false)
        }
        assertEquals("https://c.example.com", h.viewModel.uiState.value.serverUrl)
        assertFalse(h.viewModel.uiState.value.addingServer)
    }

    @Test
    fun `cancelling an added server returns to the old one and creates nothing`() = runTest {
        val h = signedOutWithUnsent(2)
        advanceUntilIdle()
        h.viewModel.onAddServer()
        h.viewModel.onServerUrlChange("https://c.example.com")
        advanceUntilIdle()

        h.viewModel.onDataLoss(DataLossChoice.Cancel)
        advanceUntilIdle()

        val state = h.viewModel.uiState.value
        assertEquals("https://a.example.com", state.serverUrl)
        assertFalse(state.addingServer)
        assertNull(h.viewModel.dataLoss.value)
        coVerify(exactly = 0) { h.sessionManager.addRemoteProfile(any(), any()) }
        coVerify(exactly = 0) { h.sessionManager.setServerUrl(any()) }
    }

    @Test
    fun `an item captured between the check and the switch still asks`() = runTest {
        val h = signedOutWithUnsent(1)
        coEvery { h.sessionManager.dataAtRisk() } returns DataAtRisk(0, 0, 0)
        advanceUntilIdle()
        h.viewModel.onAddServer()

        h.viewModel.onServerUrlChange("https://c.example.com")
        advanceUntilIdle()

        assertEquals(1, h.viewModel.dataLoss.value?.risk?.interactions)
        coVerify { h.sessionManager.removeProfile("new") }
    }

    @Test
    fun `typing while a new server waits edits that server, not the old one`() = runTest {
        val h = signedOutWithUnsent(2)
        advanceUntilIdle()
        h.viewModel.onAddServer()
        h.viewModel.onServerUrlChange("h")
        h.viewModel.onServerUrlChange("ht")
        advanceUntilIdle()

        assertEquals(DataAtRisk(0, 2, 0), h.viewModel.dataLoss.value?.risk)
        coVerify(exactly = 0) { h.sessionManager.setServerUrl(any()) }
        h.viewModel.onDataLoss(DataLossChoice.Confirm)
        advanceUntilIdle()
        coVerify { h.sessionManager.addRemoteProfile("", "ht") }
    }

    @Test
    fun `forgetting the active server with data at risk waits for the dialog`() = runTest {
        val h = signedOutWithUnsent(1)
        advanceUntilIdle()

        h.viewModel.onForgetServer("a")
        advanceUntilIdle()

        assertEquals(LoginDataLoss.Forget, h.viewModel.uiState.value.dataLossAction)
        assertEquals(1, h.viewModel.dataLoss.value?.risk?.interactions)
        coVerify(exactly = 0) { h.sessionManager.removeProfile(any()) }
        h.viewModel.onDataLoss(DataLossChoice.Confirm)
        advanceUntilIdle()
        coVerify(exactly = 1) { h.sessionManager.removeProfile("a") }
    }

    @Test
    fun `forgetting an inactive server adds no question`() = runTest {
        val h = signedOutWithUnsent(1)
        advanceUntilIdle()

        h.viewModel.onForgetServer("b")
        advanceUntilIdle()

        assertNull(h.viewModel.dataLoss.value)
        coVerify(exactly = 1) { h.sessionManager.removeProfile("b") }
    }

    // --- Issue #4585: sign-in waits for a server change that is still being applied ---

    @Test
    fun `signing in while an added server is still being set up keeps the session`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val counted = CompletableDeferred<Unit>()
            val manager = DefaultSessionManager(
                tokenStorage = InMemoryTokenStorage(),
                prefsStorage = InMemorySessionPrefsStorage(),
                dataAtRiskSource = DataAtRiskSource {
                    counted.await()
                    DataAtRisk(0, 0, 0)
                }
            )
            manager.init()
            val authRepository = mockk<AuthRepository>()
            coEvery { authRepository.getAuthConfig() } returns
                Result.success(AuthConfig(enabled = false))
            coEvery { authRepository.login("alice", "secret") } coAnswers {
                manager.setSession(manager.serverUrl().orEmpty(), "jwt", SessionState(userId = 1))
                Result.success(LoginOutcome.SessionEstablished)
            }
            val viewModel = LoginViewModel(
                loginUseCase = LoginUseCase(authRepository),
                loginWithApiTokenUseCase = LoginWithApiTokenUseCase(authRepository),
                sessionManager = manager,
                dataLossGate = DataLossGate(manager, NetworkStatus { false }),
                authRepository = authRepository,
                passkeyAvailability = PasskeyAvailability { false },
                passkeyClient = FakePasskeyClient(),
                deviceGrantRepository = mockk<DeviceGrantRepository>(relaxed = true),
                localAuthCapabilities = mockk<LocalAuthCapabilities>(relaxed = true),
                localAuthPrompt = LocalAuthPrompt { _, _, _, _ -> LocalAuthOutcome.NOT_AVAILABLE },
                localAuthSettings = mockk {
                    every { biometricEnrollmentStatus() } returns
                        MutableStateFlow(BiometricEnrollmentStatus.UNASKED)
                }
            )
            advanceUntilIdle()

            viewModel.onAddServer()
            viewModel.onServerUrlChange("https://c.example.com")
            viewModel.onSubmit("https://c.example.com", "alice", "secret", "")
            advanceUntilIdle()
            counted.complete(Unit)
            advanceUntilIdle()

            assertEquals("jwt", manager.bearerToken())
            assertEquals("https://c.example.com", manager.profiles().single().remoteUrl)
        }

    /** Signed out of Alpha, with "add server" held until the returned signal completes. */
    private fun TestScope.addingServerC(h: Harness): CompletableDeferred<Unit> {
        val counted = CompletableDeferred<Unit>()
        coEvery { h.sessionManager.dataAtRisk() } coAnswers {
            counted.await()
            DataAtRisk(0, 0, 0)
        }
        advanceUntilIdle()
        h.viewModel.onAddServer()
        h.viewModel.onServerUrlChange("https://c.example.com")
        return counted
    }

    private fun alphaAndBeta(passkey: Boolean = false, biometric: Boolean = false) = harness(
        storedServerUrl = "https://a.example.com",
        passkeyAvailable = passkey,
        biometricAvailable = biometric,
        profiles = MutableStateFlow(listOf(alpha, beta)),
        activeProfile = MutableStateFlow(alpha)
    )

    @Test
    fun `passkey sign-in waits for the added server`() = runTest {
        val h = alphaAndBeta(passkey = true)
        coEvery { h.authRepository.beginPasswordlessPasskeyLogin() } returns
            Result.failure(ApiError.Client(429, "locked"))
        val counted = addingServerC(h)

        h.viewModel.onUsePasswordlessPasskey(context)
        advanceUntilIdle()
        assertTrue(h.viewModel.uiState.value.isLoading)
        counted.complete(Unit)
        advanceUntilIdle()

        coVerifyOrder {
            h.sessionManager.switchProfile("new", false, false)
            h.sessionManager.setServerUrl("https://c.example.com")
            h.authRepository.beginPasswordlessPasskeyLogin()
        }
    }

    @Test
    fun `biometric sign-in waits for the added server`() = runTest {
        val h = alphaAndBeta(biometric = true)
        coEvery { h.authRepository.loginWithDeviceGrant("grant-token") } returns
            Result.success(Unit)
        val counted = addingServerC(h)

        h.viewModel.onUseBiometric(biometricActivity)
        advanceUntilIdle()
        assertEquals(0, h.localAuthPrompt.calls)
        counted.complete(Unit)
        advanceUntilIdle()

        coVerifyOrder {
            h.sessionManager.switchProfile("new", false, false)
            h.sessionManager.setServerUrl("https://c.example.com")
            h.authRepository.loginWithDeviceGrant("grant-token")
        }
    }

    @Test
    fun `sso waits for the added server`() = runTest {
        val h = alphaAndBeta()
        val started = mutableListOf<String>()
        val counted = addingServerC(h)

        h.viewModel.onSignInWithSso("https://c.example.com") { started += it }
        h.viewModel.onSignInWithSso("https://c.example.com") { started += it }
        advanceUntilIdle()
        assertEquals(emptyList<String>(), started)
        counted.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 1) { h.sessionManager.switchProfile("new", false, false) }
        assertEquals(listOf("https://c.example.com"), started)
        assertFalse(h.viewModel.uiState.value.isLoading)
    }

    /** The old server must be neither signed in to nor re-pointed at another address. */
    private fun assertNotSignedIn(h: Harness) {
        coVerify(exactly = 0) { h.authRepository.login(any(), any()) }
        coVerify(exactly = 0) { h.sessionManager.setServerUrl(any()) }
        assertFalse(h.viewModel.uiState.value.isLoading)
    }

    @Test
    fun `sign-in stops when the added server has to ask about unsent items`() = runTest {
        val h = signedOutWithUnsent(2)
        advanceUntilIdle()
        h.viewModel.onAddServer()
        h.viewModel.onServerUrlChange("https://c.example.com")

        submit(h, serverUrl = "https://c.example.com")
        advanceUntilIdle()

        assertEquals(DataAtRisk(0, 2, 0), h.viewModel.dataLoss.value?.risk)
        assertNotSignedIn(h)
    }

    @Test
    fun `sign-in stops when the chosen server cannot be switched to`() = runTest {
        val h = alphaAndBeta()
        advanceUntilIdle()
        coEvery { h.sessionManager.switchProfile(any(), any(), any()) } throws
            PendingWipeException(IllegalStateException("disk"))
        h.viewModel.onSelectServer("b")

        submit(h, serverUrl = "https://a.example.com")
        advanceUntilIdle()

        assertTrue(h.viewModel.uiState.value.error is ApiError.Unknown)
        assertNotSignedIn(h)
    }

    @Test
    fun `sign-in stops when the added server cannot be switched to`() = runTest {
        val h = alphaAndBeta()
        advanceUntilIdle()
        coEvery { h.sessionManager.switchProfile(any(), any(), any()) } throws
            PendingWipeException(IllegalStateException("disk"))
        h.viewModel.onAddServer()
        h.viewModel.onServerUrlChange("https://c.example.com")

        submit(h, serverUrl = "https://c.example.com")
        advanceUntilIdle()

        assertTrue(h.viewModel.uiState.value.error is ApiError.Unknown)
        assertNotSignedIn(h)
    }

    @Test
    fun `credentials are not sent to a server the form was not showing yet`() = runTest {
        val h = alphaAndBeta()
        advanceUntilIdle()
        h.viewModel.onSelectServer("b")

        submit(h, serverUrl = "https://a.example.com")
        advanceUntilIdle()

        assertEquals("https://b.example.com/api", h.viewModel.uiState.value.serverUrl)
        assertNotSignedIn(h)
    }

    @Test
    fun `sign-in waits until a forgotten server is really gone`() = runTest {
        val h = alphaAndBeta()
        advanceUntilIdle()
        // The removal is queued by a first step that is itself still running at the tap.
        val counted = CompletableDeferred<Unit>()
        coEvery { h.sessionManager.dataAtRisk() } coAnswers {
            counted.await()
            DataAtRisk(0, 0, 0)
        }
        val removed = CompletableDeferred<Unit>()
        coEvery { h.sessionManager.removeProfile("a") } coAnswers { removed.await() }
        coEvery { h.sessionManager.serverUrl() } returns "https://b.example.com/api"
        h.viewModel.onForgetServer("a")

        submit(h, serverUrl = "https://a.example.com")
        advanceUntilIdle()
        counted.complete(Unit)
        advanceUntilIdle()
        assertTrue(h.viewModel.uiState.value.isLoading)
        removed.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 1) { h.sessionManager.removeProfile("a") }
        assertNotSignedIn(h)
    }
}
