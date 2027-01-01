package com.mycorrhizal.crm.feature.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.mycorrhizal.crm.data.auth.DeviceGrantManager
import com.mycorrhizal.crm.data.passkey.PasskeyAvailability
import com.mycorrhizal.crm.data.passkey.PasskeyResult
import com.mycorrhizal.crm.data.queue.NetworkStatus
import com.mycorrhizal.crm.data.repository.AppLocale
import com.mycorrhizal.crm.data.session.DataLossGate
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.about.AppBuildInfo
import com.mycorrhizal.crm.domain.repository.AppSettingsRepository
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.AutoLockDelay
import com.mycorrhizal.crm.domain.repository.BiometricEnrollmentStatus
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import com.mycorrhizal.crm.domain.repository.DataLossChoice
import com.mycorrhizal.crm.domain.repository.DeviceGrantReauth
import com.mycorrhizal.crm.domain.repository.LocalAuthCapabilities
import com.mycorrhizal.crm.domain.repository.LocalAuthSettingsRepository
import com.mycorrhizal.crm.domain.repository.OfflineCacheArea
import com.mycorrhizal.crm.domain.repository.OfflineCacheAreaStats
import com.mycorrhizal.crm.domain.repository.OfflineCacheDiagnosticsRepository
import com.mycorrhizal.crm.domain.repository.PasskeyRepository
import com.mycorrhizal.crm.domain.repository.PendingInteractionRepository
import com.mycorrhizal.crm.domain.repository.SecondFactorProof.Assertion
import com.mycorrhizal.crm.domain.repository.SecondFactorProof.Code
import com.mycorrhizal.crm.domain.repository.ServerCompatibilityRepository
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.domain.repository.TrackingSettingsRepository
import com.mycorrhizal.crm.feature.tracking.CallSmsTrackingCapability
import com.mycorrhizal.crm.feature.tracking.PermissionChecker
import com.mycorrhizal.crm.feature.tracking.TrackingCatchUpScheduler
import com.mycorrhizal.crm.feature.tracking.TrackingPermissions
import com.mycorrhizal.crm.model.network.ServerHealth
import com.mycorrhizal.crm.model.network.TwoFactorStatusResponse
import com.mycorrhizal.crm.model.network.UserProfile
import com.mycorrhizal.crm.model.network.WebAuthnCredential
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.FakePasskeyClient
import com.mycorrhizal.crm.testing.MainDispatcherRule
import com.mycorrhizal.crm.ui.R
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class SettingsViewModelTest {

    private val sessionManager = mockk<SessionManager> {
        coEvery { dataAtRisk() } returns DataAtRisk(0, 0, 0)
        coEvery { token() } returns null
    }
    private val dataLossGate = DataLossGate(sessionManager, NetworkStatus { false })

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private var localeMocked = false
    private var localeTag: String? = null

    @Before
    fun clearLocaleState() {
        AppLocale.languageTag = null
    }

    @After
    fun resetLocaleState() {
        if (localeMocked) unmockkObject(AppLocale)
        localeTag = null
        AppLocale.languageTag = null
    }

    /**
     * Mocks the global [AppLocale] with a mutable current tag, so writing
     * [AppLocale.languageTag] (as the real override repository does) is visible
     * to the ViewModel's superseded-choice check.
     */
    private fun mockLocale(languageTag: String) {
        mockkObject(AppLocale)
        localeMocked = true
        localeTag = languageTag
        every { AppLocale.languageTag } answers { localeTag }
        every { AppLocale.languageTag = any() } answers {
            val tag: String? = firstArg()
            localeTag = tag
        }
        every { AppLocale.applyToSystem(any(), any()) } just Runs
    }

    /** Mimics the real repository: persisting the override updates [AppLocale.languageTag]. */
    private fun stubLanguageOverride() {
        coEvery { appSettings.setLanguageOverride(any()) } answers {
            val tag: String? = firstArg()
            AppLocale.languageTag = tag
        }
    }

    /** Clears this ViewModel through a store, as popping its nav destination does. */
    @Suppress("UNCHECKED_CAST")
    private fun <T : ViewModel> T.leaveScreen() {
        val self = this
        val store = ViewModelStore()
        ViewModelProvider(
            store,
            object : ViewModelProvider.Factory {
                override fun <V : ViewModel> create(modelClass: Class<V>): V = self as V
            }
        )[self.javaClass]
        store.clear()
    }

    private val authRepository = mockk<AuthRepository>()
    private val trackingSettings = mockk<TrackingSettingsRepository>()
    private val pendingInteractions = mockk<PendingInteractionRepository>()
    private val appSettings = mockk<AppSettingsRepository>()
    private val permissionChecker = mockk<PermissionChecker>()
    private val catchUpScheduler = mockk<TrackingCatchUpScheduler>(relaxed = true)
    private val localAuthSettings = mockk<LocalAuthSettingsRepository>()
    private val localAuthCapabilities = mockk<LocalAuthCapabilities>()
    private val deviceGrantManager = mockk<DeviceGrantManager>()
    private val callSmsTrackingCapability = mockk<CallSmsTrackingCapability>()
    private val appContext = mockk<Context>(relaxed = true)
    private val serverCompatibility = mockk<ServerCompatibilityRepository>()
    private val buildInfo = AppBuildInfo(
        "1.3.0",
        1042,
        "release",
        "obtainium",
        "com.mycorrhizal.crm"
    )

    private val passkeyRepository = mockk<PasskeyRepository> {
        coEvery { listPasskeys() } returns Result.success(emptyList())
        coEvery { beginProof(null) } returns Result.success(OPTIONS)
    }
    private val passkeyClient = FakePasskeyClient().apply {
        getResult = PasskeyResult.Success(ASSERTION)
    }
    private var passkeysSupported = true

    /** A factory defaulting to "no tracking permissions granted, nothing stored". */
    private fun viewModel(
        session: SessionState = SessionState(),
        themePreference: String = AppSettingsRepository.THEME_SYSTEM,
        themeId: String = AppSettingsRepository.THEME_ID_DEFAULT,
        callStored: Boolean = false,
        smsStored: Boolean = false,
        notificationsStored: Boolean = true,
        callGranted: Boolean = false,
        smsGranted: Boolean = false,
        notificationsGranted: Boolean = true,
        includeUnknown: Boolean = false,
        filteredCount: Int = 0,
        callSmsAvailable: Boolean = true,
        health: Result<ServerHealth> = Result.success(ServerHealth(version = "1.3.0")),
        healthThrows: Throwable? = null,
        enrollment: BiometricEnrollmentStatus = BiometricEnrollmentStatus.UNASKED,
        localAuthSupported: Boolean = true,
        requireLocalAuth: Boolean = false,
        failedOutboxCount: Int = 0,
        offlineData: List<OfflineCacheAreaStats> = emptyList(),
        sessionFlow: MutableStateFlow<SessionState> = MutableStateFlow(session)
    ): SettingsViewModel {
        if (healthThrows != null) {
            coEvery { serverCompatibility.getServerHealth() } throws healthThrows
        } else {
            coEvery { serverCompatibility.getServerHealth() } returns health
        }
        coEvery { trackingSettings.callTrackingEnabled() } returns callStored
        coEvery { trackingSettings.smsTrackingEnabled() } returns smsStored
        coEvery { trackingSettings.notificationsEnabled() } returns notificationsStored
        coEvery { trackingSettings.includeUnknownNumbers() } returns includeUnknown
        coEvery { trackingSettings.filteredUnknownCount() } returns filteredCount
        coEvery { pendingInteractions.failedPermanentlyCount() } returns failedOutboxCount
        coEvery { trackingSettings.setCallTrackingEnabled(any()) } returns Unit
        coEvery { trackingSettings.setSmsTrackingEnabled(any()) } returns Unit
        coEvery { trackingSettings.setNotificationsEnabled(any()) } returns Unit
        coEvery { trackingSettings.setIncludeUnknownNumbers(any()) } returns Unit
        every { authRepository.observeSession() } returns sessionFlow
        coEvery { appSettings.themePreference() } returns flowOf(themePreference)
        coEvery { appSettings.themeId() } returns flowOf(themeId)
        every { localAuthSettings.requireLocalAuth() } returns MutableStateFlow(requireLocalAuth)
        every { localAuthSettings.blockScreenshots() } returns MutableStateFlow(false)
        every { localAuthSettings.autoLockDelay() } returns MutableStateFlow(AutoLockDelay.DEFAULT)
        every { localAuthSettings.biometricEnrollmentStatus() } returns MutableStateFlow(enrollment)
        every { localAuthCapabilities.canEnableLocalAuth() } returns localAuthSupported
        every { callSmsTrackingCapability.isAvailable() } returns callSmsAvailable
        every { permissionChecker.isGranted(any()) } returns false
        every {
            permissionChecker.isGranted(TrackingPermissions.READ_CALL_LOG)
        } returns callGranted
        every {
            permissionChecker.isGranted(TrackingPermissions.READ_PHONE_STATE)
        } returns callGranted
        every {
            permissionChecker.isGranted(TrackingPermissions.READ_SMS)
        } returns smsGranted
        every {
            permissionChecker.isGranted(TrackingPermissions.RECEIVE_SMS)
        } returns smsGranted
        every {
            permissionChecker.isGranted(TrackingPermissions.POST_NOTIFICATIONS)
        } returns notificationsGranted
        return SettingsViewModel(
            authRepository,
            trackingSettings,
            pendingInteractions,
            appSettings,
            localAuthSettings,
            localAuthCapabilities,
            deviceGrantManager,
            permissionChecker,
            catchUpScheduler,
            callSmsTrackingCapability,
            PasskeyAvailability { passkeysSupported },
            passkeyRepository,
            passkeyClient,
            buildInfo,
            serverCompatibility,
            mockk<OfflineCacheDiagnosticsRepository> { coEvery { stats() } returns offlineData },
            appContext,
            dataLossGate
        )
    }

    @Test
    fun `exposes what is saved for offline reads for About`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val saved = listOf(
            OfflineCacheAreaStats(OfflineCacheArea.NOTES, 3, "2026-12-20T12:00:00Z")
        )
        val vm = viewModel(offlineData = saved)
        advanceUntilIdle()

        assertEquals(saved, vm.uiState.value.offlineData)
    }

    @Test
    fun `the copied build details list offline counts and times`() {
        val text = AboutDetails.format(
            buildInfo,
            null,
            listOf(
                OfflineCacheAreaStats(OfflineCacheArea.NOTES, 3, "2026-12-20T12:00:00Z"),
                OfflineCacheAreaStats(OfflineCacheArea.GIFTS, 0)
            )
        )

        assertTrue(text.contains("offline notes: 3 (updated 2026-12-20T12:00:00Z)"))
        assertTrue(text.contains("offline gifts: 0 (updated never)"))
    }

    @Test
    fun `exposes the build info and the server health for About`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = viewModel(
            health = Result.success(ServerHealth(version = "1.3.0", commit = "abc1234"))
        )
        advanceUntilIdle()

        assertEquals(buildInfo, vm.uiState.value.buildInfo)
        assertEquals("abc1234", vm.uiState.value.serverHealth?.commit)
        assertFalse(vm.uiState.value.serverLookupFailed)
    }

    @Test
    fun `a failed server lookup is flagged and does not break the rest of the state`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(
                session = SessionState(username = "alice"),
                health = Result.failure(java.io.IOException("offline"))
            )
            advanceUntilIdle()

            assertTrue(vm.uiState.value.serverLookupFailed)
            assertNull(vm.uiState.value.serverHealth)
            assertEquals("alice", vm.uiState.value.session.username)
        }

    @Test
    fun `a throwing server lookup is treated as a failed lookup`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = viewModel(healthThrows = IllegalStateException("boom"))
        advanceUntilIdle()

        assertTrue(vm.uiState.value.serverLookupFailed)
        assertEquals(buildInfo, vm.uiState.value.buildInfo)
    }

    @Test
    fun `exposes the current session`() = runTest(mainDispatcherRule.testDispatcher) {
        val vm = viewModel(
            SessionState(
                serverUrl = "https://crm.example.com",
                username = "alice",
                isAdmin = true,
                language = "en"
            )
        )
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals("https://crm.example.com", state.session.serverUrl)
        assertEquals("alice", state.session.username)
        assertTrue(state.session.isAdmin)
    }

    @Test
    fun `logout clears the session and emits LoggedOut`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { authRepository.logout() } returns Unit
        val vm = viewModel(
            SessionState(
                serverUrl = "https://crm.example.com",
                username = "alice",
                isLoggedIn = true
            )
        )
        advanceUntilIdle()

        vm.logout()
        advanceUntilIdle()
        vm.onDataLoss(DataLossChoice.Confirm)
        advanceUntilIdle()

        coVerify { authRepository.logout() }
        assertEquals(SettingsEvent.LoggedOut, vm.events.value)
    }

    // --- Issue #721: tracking toggles are permission-gated --------------------

    @Test
    fun `enabling call tracking with the grant present enables, persists and kicks the catch-up`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(callGranted = true)
            advanceUntilIdle()

            vm.setCallTrackingEnabled(true)
            advanceUntilIdle()

            assertTrue(vm.uiState.value.callTrackingEnabled)
            coVerify { trackingSettings.setCallTrackingEnabled(true) }
            verify { catchUpScheduler.enqueueCallLogCatchUp() }
            // No system dialog is needed when the grant is already present.
            assertNull(vm.uiState.value.pendingPermissionRequest)
        }

    @Test
    fun `enabling SMS tracking with the grant present enables, persists and kicks the backfill`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(smsGranted = true)
            advanceUntilIdle()

            vm.setSmsTrackingEnabled(true)
            advanceUntilIdle()

            assertTrue(vm.uiState.value.smsTrackingEnabled)
            coVerify { trackingSettings.setSmsTrackingEnabled(true) }
            verify { catchUpScheduler.enqueueSmsBackfill() }
            assertNull(vm.uiState.value.pendingPermissionRequest)
        }

    @Test
    fun `enabling call tracking without the grant requests the permission dialog and stays off`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(callGranted = false)
            advanceUntilIdle()

            vm.setCallTrackingEnabled(true)
            advanceUntilIdle()

            // The toggle must not flip on, and the flag must not be persisted,
            // until the OS grant actually lands.
            assertFalse(vm.uiState.value.callTrackingEnabled)
            assertEquals(
                TrackingPermissionRequest.CALL_TRACKING,
                vm.uiState.value.pendingPermissionRequest
            )
            coVerify(exactly = 0) { trackingSettings.setCallTrackingEnabled(true) }
            verify(exactly = 0) { catchUpScheduler.enqueueCallLogCatchUp() }
        }

    @Test
    fun `enabling SMS tracking without the grant requests the permission dialog and stays off`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(smsGranted = false)
            advanceUntilIdle()

            vm.setSmsTrackingEnabled(true)
            advanceUntilIdle()

            assertFalse(vm.uiState.value.smsTrackingEnabled)
            assertEquals(
                TrackingPermissionRequest.SMS_TRACKING,
                vm.uiState.value.pendingPermissionRequest
            )
            coVerify(exactly = 0) { trackingSettings.setSmsTrackingEnabled(true) }
        }

    @Test
    fun `exposes the count of outbox rows that failed permanently (issue 3454)`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(failedOutboxCount = 4)
            advanceUntilIdle()

            assertEquals(4, vm.uiState.value.failedOutboxCount)
        }

    @Test
    fun `exposes the include-unknown capture setting and the filtered count (issue #1029)`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(includeUnknown = true, filteredCount = 7)
            advanceUntilIdle()

            assertTrue(vm.uiState.value.includeUnknownNumbers)
            assertEquals(7, vm.uiState.value.filteredUnknownCount)
        }

    @Test
    fun `setIncludeUnknownNumbers persists the escape hatch and updates the state`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(includeUnknown = false)
            advanceUntilIdle()

            vm.setIncludeUnknownNumbers(true)
            advanceUntilIdle()

            assertTrue(vm.uiState.value.includeUnknownNumbers)
            coVerify { trackingSettings.setIncludeUnknownNumbers(true) }
        }

    @Test
    fun `a call permission grant result enables tracking and persists the flag`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(callGranted = false)
            advanceUntilIdle()
            vm.setCallTrackingEnabled(true)
            advanceUntilIdle()

            // The OS dialog was shown; the user granted everything. The grant is
            // re-read from the real permission state, which is now present.
            every { permissionChecker.isGranted(TrackingPermissions.READ_CALL_LOG) } returns true
            every { permissionChecker.isGranted(TrackingPermissions.READ_PHONE_STATE) } returns true

            vm.onPermissionRequestResult(
                TrackingPermissionRequest.CALL_TRACKING,
                permanentlyDenied = false
            )
            advanceUntilIdle()

            assertTrue(vm.uiState.value.callTrackingEnabled)
            assertNull(vm.uiState.value.pendingPermissionRequest)
            assertNull(vm.uiState.value.permissionDialog)
            coVerify { trackingSettings.setCallTrackingEnabled(true) }
            verify { catchUpScheduler.enqueueCallLogCatchUp() }
        }

    @Test
    fun `a denied call permission result leaves the flag false and raises the rationale dialog`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(callGranted = false)
            advanceUntilIdle()
            vm.setCallTrackingEnabled(true)
            advanceUntilIdle()

            vm.onPermissionRequestResult(
                TrackingPermissionRequest.CALL_TRACKING,
                permanentlyDenied = false
            )
            advanceUntilIdle()

            assertFalse(vm.uiState.value.callTrackingEnabled)
            assertEquals(
                TrackingPermissionDialog.Rationale(TrackingPermissionRequest.CALL_TRACKING),
                vm.uiState.value.permissionDialog
            )
            coVerify(exactly = 0) { trackingSettings.setCallTrackingEnabled(true) }
        }

    @Test
    fun `a permanently denied call permission raises the open-settings dialog`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(callGranted = false)
            advanceUntilIdle()
            vm.setCallTrackingEnabled(true)
            advanceUntilIdle()

            vm.onPermissionRequestResult(
                TrackingPermissionRequest.CALL_TRACKING,
                permanentlyDenied = true
            )
            advanceUntilIdle()

            assertEquals(
                TrackingPermissionDialog.AppSettings(TrackingPermissionRequest.CALL_TRACKING),
                vm.uiState.value.permissionDialog
            )
            assertNull(vm.uiState.value.pendingPermissionRequest)
        }

    @Test
    fun `a denied SMS permission result raises the SMS rationale dialog`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(smsGranted = false)
            advanceUntilIdle()
            vm.setSmsTrackingEnabled(true)
            advanceUntilIdle()

            vm.onPermissionRequestResult(
                TrackingPermissionRequest.SMS_TRACKING,
                permanentlyDenied = false
            )
            advanceUntilIdle()

            assertFalse(vm.uiState.value.smsTrackingEnabled)
            assertEquals(
                TrackingPermissionDialog.Rationale(TrackingPermissionRequest.SMS_TRACKING),
                vm.uiState.value.permissionDialog
            )
            coVerify(exactly = 0) { trackingSettings.setSmsTrackingEnabled(true) }
        }

    @Test
    fun `a rationale retry re-requests the same permission set`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(callGranted = false)
            advanceUntilIdle()
            vm.setCallTrackingEnabled(true)
            advanceUntilIdle()
            vm.onPermissionRequestResult(
                TrackingPermissionRequest.CALL_TRACKING,
                permanentlyDenied = false
            )
            advanceUntilIdle()

            vm.onPermissionDialogRetry()
            advanceUntilIdle()

            assertNull(vm.uiState.value.permissionDialog)
            assertEquals(
                TrackingPermissionRequest.CALL_TRACKING,
                vm.uiState.value.pendingPermissionRequest
            )
        }

    @Test
    fun `dismissing the permission dialog clears it`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = viewModel(callGranted = false)
        advanceUntilIdle()
        vm.setCallTrackingEnabled(true)
        advanceUntilIdle()
        vm.onPermissionRequestResult(
            TrackingPermissionRequest.CALL_TRACKING,
            permanentlyDenied = true
        )
        advanceUntilIdle()
        assertTrue(vm.uiState.value.permissionDialog is TrackingPermissionDialog.AppSettings)

        vm.onPermissionDialogDismiss()
        advanceUntilIdle()

        assertNull(vm.uiState.value.permissionDialog)
        assertNull(vm.uiState.value.pendingPermissionRequest)
    }

    @Test
    fun `disabling tracking while a request is pending cancels the request and beats its late result`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(callGranted = false)
            advanceUntilIdle()
            vm.setCallTrackingEnabled(true)
            advanceUntilIdle()
            assertEquals(
                TrackingPermissionRequest.CALL_TRACKING,
                vm.uiState.value.pendingPermissionRequest
            )

            vm.setCallTrackingEnabled(false)
            advanceUntilIdle()

            assertFalse(vm.uiState.value.callTrackingEnabled)
            assertNull(vm.uiState.value.pendingPermissionRequest)
            coVerify { trackingSettings.setCallTrackingEnabled(false) }

            // The OS still delivers the dialog outcome after the cancel (the
            // dialog is modal, the user could not toggle mid-flight — but a
            // late/cancelled flow must not re-enable behind the user's back).
            every { permissionChecker.isGranted(TrackingPermissions.READ_CALL_LOG) } returns true
            every { permissionChecker.isGranted(TrackingPermissions.READ_PHONE_STATE) } returns true
            vm.onPermissionRequestResult(
                TrackingPermissionRequest.CALL_TRACKING,
                permanentlyDenied = false
            )
            advanceUntilIdle()

            assertFalse(vm.uiState.value.callTrackingEnabled)
            coVerify(exactly = 1) { trackingSettings.setCallTrackingEnabled(false) }
            verify(exactly = 0) { catchUpScheduler.enqueueCallLogCatchUp() }
        }

    @Test
    fun `a double enable while a request is pending does not stack a second request`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(callGranted = false)
            advanceUntilIdle()

            vm.setCallTrackingEnabled(true)
            vm.setCallTrackingEnabled(true)
            advanceUntilIdle()

            // Exactly one pending request drives exactly one system dialog.
            assertEquals(
                TrackingPermissionRequest.CALL_TRACKING,
                vm.uiState.value.pendingPermissionRequest
            )
        }

    @Test
    fun `a stored call-tracking flag whose permission was revoked is reverted on refresh`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(callStored = true, callGranted = false)
            advanceUntilIdle()

            // The stored flag said "on" but the OS grant is gone (revoked in
            // system settings): the toggle must render off and the flag be
            // persisted off so the capture workers stop being fooled.
            assertFalse(vm.uiState.value.callTrackingEnabled)
            coVerify { trackingSettings.setCallTrackingEnabled(false) }
        }

    @Test
    fun `a stored SMS flag whose permission was revoked is reverted on refresh`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(smsStored = true, smsGranted = false)
            advanceUntilIdle()

            assertFalse(vm.uiState.value.smsTrackingEnabled)
            coVerify { trackingSettings.setSmsTrackingEnabled(false) }
        }

    @Test
    fun `a stored call flag with the grant still present stays on`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(callStored = true, callGranted = true)
            advanceUntilIdle()

            assertTrue(vm.uiState.value.callTrackingEnabled)
            coVerify(exactly = 0) { trackingSettings.setCallTrackingEnabled(false) }
        }

    @Test
    fun `refreshPermissionState reconciles after a permission is revoked`() =
        runTest(mainDispatcherRule.testDispatcher) {
            // Start granted + on (the state right after the user enabled it).
            val vm = viewModel(callStored = true, callGranted = true)
            advanceUntilIdle()
            assertTrue(vm.uiState.value.callTrackingEnabled)

            // The permission is revoked while the Settings screen stays open;
            // the resume-driven refresh must flip the toggle off.
            every { permissionChecker.isGranted(TrackingPermissions.READ_CALL_LOG) } returns false
            every {
                permissionChecker.isGranted(
                    TrackingPermissions.READ_PHONE_STATE
                )
            } returns false
            vm.refreshPermissionState()
            advanceUntilIdle()

            assertFalse(vm.uiState.value.callTrackingEnabled)
            coVerify { trackingSettings.setCallTrackingEnabled(false) }
        }

    // --- Issue #1919: the notifications toggle owns its runtime permission ---

    @Test
    fun `enabling notifications requests POST_NOTIFICATIONS when the grant is missing`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(notificationsStored = false, notificationsGranted = false)
            advanceUntilIdle()

            vm.setNotificationsEnabled(true)
            advanceUntilIdle()

            // The toggle stays off and nothing is persisted until the OS grants
            // the permission; the screen launches the system dialog instead.
            assertFalse(vm.uiState.value.notificationsEnabled)
            assertEquals(
                TrackingPermissionRequest.NOTIFICATIONS,
                vm.uiState.value.pendingPermissionRequest
            )
            coVerify(exactly = 0) { trackingSettings.setNotificationsEnabled(true) }
        }

    @Test
    fun `granting the notification permission persists the opt-in and turns the toggle on`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(notificationsStored = false, notificationsGranted = false)
            advanceUntilIdle()
            vm.setNotificationsEnabled(true)
            advanceUntilIdle()

            every {
                permissionChecker.isGranted(TrackingPermissions.POST_NOTIFICATIONS)
            } returns true
            vm.onPermissionRequestResult(
                TrackingPermissionRequest.NOTIFICATIONS,
                permanentlyDenied = false
            )
            advanceUntilIdle()

            assertTrue(vm.uiState.value.notificationsEnabled)
            assertNull(vm.uiState.value.pendingPermissionRequest)
            assertNull(vm.uiState.value.permissionDialog)
            coVerify { trackingSettings.setNotificationsEnabled(true) }
        }

    @Test
    fun `denying the notification permission leaves the toggle off and offers a rationale`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(notificationsStored = false, notificationsGranted = false)
            advanceUntilIdle()
            vm.setNotificationsEnabled(true)
            advanceUntilIdle()

            vm.onPermissionRequestResult(
                TrackingPermissionRequest.NOTIFICATIONS,
                permanentlyDenied = false
            )
            advanceUntilIdle()

            assertFalse(vm.uiState.value.notificationsEnabled)
            assertEquals(
                TrackingPermissionDialog.Rationale(TrackingPermissionRequest.NOTIFICATIONS),
                vm.uiState.value.permissionDialog
            )
            coVerify(exactly = 0) { trackingSettings.setNotificationsEnabled(true) }
        }

    @Test
    fun `a permanently denied notification permission offers the system settings path`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(notificationsStored = false, notificationsGranted = false)
            advanceUntilIdle()
            vm.setNotificationsEnabled(true)
            advanceUntilIdle()

            vm.onPermissionRequestResult(
                TrackingPermissionRequest.NOTIFICATIONS,
                permanentlyDenied = true
            )
            advanceUntilIdle()

            assertEquals(
                TrackingPermissionDialog.AppSettings(TrackingPermissionRequest.NOTIFICATIONS),
                vm.uiState.value.permissionDialog
            )
        }

    @Test
    fun `a stored notifications flag whose permission was revoked is reverted on refresh`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(notificationsStored = true, notificationsGranted = false)
            advanceUntilIdle()

            // The stored flag said "on" but POST_NOTIFICATIONS is denied: the
            // row must render off and the preference be persisted off, or the
            // workers keep queuing notifications that can never post.
            assertFalse(vm.uiState.value.notificationsEnabled)
            coVerify { trackingSettings.setNotificationsEnabled(false) }
        }

    @Test
    fun `a stored notifications flag with the grant still present stays on`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(notificationsStored = true, notificationsGranted = true)
            advanceUntilIdle()

            assertTrue(vm.uiState.value.notificationsEnabled)
            coVerify(exactly = 0) { trackingSettings.setNotificationsEnabled(false) }
        }

    @Test
    fun `disabling notifications while a request is pending cancels the request`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(notificationsStored = false, notificationsGranted = false)
            advanceUntilIdle()
            vm.setNotificationsEnabled(true)
            advanceUntilIdle()

            vm.setNotificationsEnabled(false)
            advanceUntilIdle()

            assertFalse(vm.uiState.value.notificationsEnabled)
            assertNull(vm.uiState.value.pendingPermissionRequest)
            coVerify { trackingSettings.setNotificationsEnabled(false) }
        }

    // --- Issue #1200: distribution builds without the call/SMS capture feature ---

    @Test
    fun `the capture feature is reported unavailable when the build omits it`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(callSmsAvailable = false)
            advanceUntilIdle()

            assertFalse(vm.uiState.value.callSmsTrackingAvailable)
            // Even a stored "on" flag from a prior build cannot make it render on.
            assertFalse(vm.uiState.value.callTrackingEnabled)
            assertFalse(vm.uiState.value.smsTrackingEnabled)
        }

    @Test
    fun `enabling call tracking is inert when the build omits the feature`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(callSmsAvailable = false, callGranted = true)
            advanceUntilIdle()

            vm.setCallTrackingEnabled(true)
            advanceUntilIdle()

            // No permission request, no persisted flag, no capture catch-up —
            // the toggle is hidden, so this is only the defensive guard.
            assertNull(vm.uiState.value.pendingPermissionRequest)
            assertFalse(vm.uiState.value.callTrackingEnabled)
            coVerify(exactly = 0) { trackingSettings.setCallTrackingEnabled(true) }
            verify(exactly = 0) { catchUpScheduler.enqueueCallLogCatchUp() }
        }

    @Test
    fun `enabling SMS tracking is inert when the build omits the feature`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(callSmsAvailable = false, smsGranted = true)
            advanceUntilIdle()

            vm.setSmsTrackingEnabled(true)
            advanceUntilIdle()

            assertNull(vm.uiState.value.pendingPermissionRequest)
            assertFalse(vm.uiState.value.smsTrackingEnabled)
            coVerify(exactly = 0) { trackingSettings.setSmsTrackingEnabled(true) }
            verify(exactly = 0) { catchUpScheduler.enqueueSmsBackfill() }
        }

    // --- M25 ---

    @Test
    fun `updateLanguage caches locally, persists server-side and emits LocaleChanged`() =
        runTest(mainDispatcherRule.testDispatcher) {
            mockLocale("en")
            stubLanguageOverride()
            val sessionFlow = MutableStateFlow(SessionState(language = "en"))
            coEvery { authRepository.updateLanguage("fr") } answers {
                sessionFlow.value = sessionFlow.value.copy(language = "fr")
                Result.success(Unit)
            }
            val vm = viewModel(SessionState(language = "en"), sessionFlow = sessionFlow)
            advanceUntilIdle()

            vm.updateLanguage("fr")
            advanceUntilIdle()

            coVerify(exactly = 1) { authRepository.updateLanguage("fr") }
            coVerify { appSettings.setLanguageOverride("fr") }
            verify { AppLocale.applyToSystem(appContext, "fr") }
            assertEquals("fr", AppLocale.languageTag)
            assertEquals("fr", vm.uiState.value.session.language)
            assertEquals(SettingsEvent.LocaleChanged, vm.events.value)
        }

    // Issue #3945: a rejected server language change must not lose the device language choice.
    @Test
    fun `updateLanguage still applies locally when an older server rejects it`() =
        runTest(mainDispatcherRule.testDispatcher) {
            mockLocale("en")
            stubLanguageOverride()
            coEvery { authRepository.updateLanguage("nl") } returns Result.failure(
                ApiError.Client(400, "Invalid value for field 'language'")
            )
            val vm = viewModel(SessionState(language = "en"))
            advanceUntilIdle()

            vm.updateLanguage("nl")
            advanceUntilIdle()

            coVerify(exactly = 1) { authRepository.updateLanguage("nl") }
            coVerify { appSettings.setLanguageOverride("nl") }
            verify { AppLocale.applyToSystem(appContext, "nl") }
            assertEquals("nl", AppLocale.languageTag)
            assertEquals("en", vm.uiState.value.session.language)
            assertEquals(SettingsEvent.LocaleChanged, vm.events.value)
        }

    @Test
    fun `updateLanguage still applies locally when the server is unreachable`() =
        runTest(mainDispatcherRule.testDispatcher) {
            mockLocale("en")
            stubLanguageOverride()
            coEvery { authRepository.updateLanguage("nl") } returns Result.failure(
                ApiError.Network(java.io.IOException("offline"))
            )
            val vm = viewModel(SessionState(language = "en"))
            advanceUntilIdle()

            vm.updateLanguage("nl")
            advanceUntilIdle()

            coVerify(exactly = 1) { authRepository.updateLanguage("nl") }
            coVerify { appSettings.setLanguageOverride("nl") }
            verify { AppLocale.applyToSystem(appContext, "nl") }
            assertEquals("nl", AppLocale.languageTag)
            assertEquals(SettingsEvent.LocaleChanged, vm.events.value)
        }

    @Test
    fun `switching back after a rejected change applies the language without another server call`() =
        runTest(mainDispatcherRule.testDispatcher) {
            mockLocale("nl")
            stubLanguageOverride()
            val vm = viewModel(SessionState(language = "en"))
            advanceUntilIdle()

            vm.updateLanguage("en")
            advanceUntilIdle()

            coVerify(exactly = 0) { authRepository.updateLanguage(any()) }
            coVerify { appSettings.setLanguageOverride("en") }
            verify { AppLocale.applyToSystem(appContext, "en") }
            assertEquals("en", AppLocale.languageTag)
            assertEquals(SettingsEvent.LocaleChanged, vm.events.value)
        }

    @Test
    fun `updateLanguage applies locally and emits LocaleChanged without waiting for the server`() =
        runTest(mainDispatcherRule.testDispatcher) {
            mockLocale("en")
            stubLanguageOverride()
            val serverCall = CompletableDeferred<Result<Unit>>()
            coEvery { authRepository.updateLanguage("nl") } coAnswers { serverCall.await() }
            val vm = viewModel(SessionState(language = "en"))
            advanceUntilIdle()

            vm.updateLanguage("nl")
            runCurrent()

            coVerify { appSettings.setLanguageOverride("nl") }
            verify { AppLocale.applyToSystem(appContext, "nl") }
            assertEquals("nl", AppLocale.languageTag)
            assertEquals(SettingsEvent.LocaleChanged, vm.events.value)
            coVerify(exactly = 1) { authRepository.updateLanguage("nl") }

            serverCall.complete(Result.success(Unit))
            advanceUntilIdle()
        }

    @Test
    fun `picking English while a Dutch sync is pending ends on English`() =
        runTest(mainDispatcherRule.testDispatcher) {
            mockLocale("en")
            stubLanguageOverride()
            val sessionFlow = MutableStateFlow(SessionState(language = "en"))
            val pendingDutch = CompletableDeferred<Unit>()
            coEvery { authRepository.updateLanguage("nl") } coAnswers {
                pendingDutch.await()
                sessionFlow.value = sessionFlow.value.copy(language = "nl")
                Result.success(Unit)
            }
            coEvery { authRepository.updateLanguage("en") } coAnswers {
                sessionFlow.value = sessionFlow.value.copy(language = "en")
                Result.success(Unit)
            }
            val vm = viewModel(SessionState(language = "en"), sessionFlow = sessionFlow)
            advanceUntilIdle()

            vm.updateLanguage("nl")
            runCurrent()
            vm.updateLanguage("en")
            runCurrent()

            assertEquals("en", AppLocale.languageTag)

            pendingDutch.complete(Unit)
            advanceUntilIdle()

            assertEquals("en", AppLocale.languageTag)
            assertEquals("en", vm.uiState.value.session.language)
            coVerify(exactly = 1) { authRepository.updateLanguage("nl") }
            coVerify(exactly = 1) { authRepository.updateLanguage("en") }
        }

    @Test
    fun `a choice superseded while waiting on the sync lock sends no PATCH of its own`() =
        runTest(mainDispatcherRule.testDispatcher) {
            mockLocale("en")
            stubLanguageOverride()
            val sessionFlow = MutableStateFlow(SessionState(language = "en"))
            val pendingDutch = CompletableDeferred<Unit>()
            coEvery { authRepository.updateLanguage("nl") } coAnswers {
                pendingDutch.await()
                sessionFlow.value = sessionFlow.value.copy(language = "nl")
                Result.success(Unit)
            }
            coEvery { authRepository.updateLanguage("en") } returns Result.success(Unit)
            val vm = viewModel(SessionState(language = "en"), sessionFlow = sessionFlow)
            advanceUntilIdle()

            vm.updateLanguage("nl")
            runCurrent()
            vm.updateLanguage("en")
            runCurrent()
            vm.updateLanguage("nl")
            runCurrent()

            assertEquals("nl", AppLocale.languageTag)

            pendingDutch.complete(Unit)
            advanceUntilIdle()

            assertEquals("nl", AppLocale.languageTag)
            coVerify(exactly = 1) { authRepository.updateLanguage("nl") }
            coVerify(exactly = 0) { authRepository.updateLanguage("en") }
        }

    @Test
    fun `picking System default while a Dutch sync is pending leaves no override`() =
        runTest(mainDispatcherRule.testDispatcher) {
            mockLocale("en")
            stubLanguageOverride()
            val sessionFlow = MutableStateFlow(SessionState(language = "en"))
            val pendingDutch = CompletableDeferred<Unit>()
            coEvery { authRepository.updateLanguage("nl") } coAnswers {
                pendingDutch.await()
                sessionFlow.value = sessionFlow.value.copy(language = "nl")
                Result.success(Unit)
            }
            val vm = viewModel(SessionState(language = "en"), sessionFlow = sessionFlow)
            advanceUntilIdle()

            vm.updateLanguage("nl")
            runCurrent()
            vm.updateLanguage(LANGUAGE_SYSTEM)
            runCurrent()

            assertNull(AppLocale.languageTag)

            pendingDutch.complete(Unit)
            advanceUntilIdle()

            assertNull(AppLocale.languageTag)
            coVerify { appSettings.setLanguageOverride(null) }
            verify { AppLocale.applyToSystem(appContext, null) }
        }

    @Test
    fun `clearing the ViewModel while a Dutch sync is pending keeps the choice`() =
        runTest(mainDispatcherRule.testDispatcher) {
            mockLocale("en")
            stubLanguageOverride()
            val pendingDutch = CompletableDeferred<Result<Unit>>()
            coEvery { authRepository.updateLanguage("nl") } coAnswers { pendingDutch.await() }
            val vm = viewModel(SessionState(language = "en"))
            advanceUntilIdle()

            vm.updateLanguage("nl")
            runCurrent()

            vm.leaveScreen()
            advanceUntilIdle()

            assertEquals("nl", AppLocale.languageTag)
            coVerify { appSettings.setLanguageOverride("nl") }
            verify { AppLocale.applyToSystem(appContext, "nl") }
        }

    // #2937: "System default" clears the local override and never touches the server language.
    @Test
    fun `updateLanguage to system default clears the override without a server call`() =
        runTest(mainDispatcherRule.testDispatcher) {
            mockLocale("nl")
            stubLanguageOverride()
            val vm = viewModel(SessionState(language = "de"))
            advanceUntilIdle()

            vm.updateLanguage(LANGUAGE_SYSTEM)
            advanceUntilIdle()

            coVerify { appSettings.setLanguageOverride(null) }
            coVerify(exactly = 0) { authRepository.updateLanguage(any()) }
            verify { AppLocale.applyToSystem(appContext, null) }
            assertNull(AppLocale.languageTag)
            assertEquals(SettingsEvent.LocaleChanged, vm.events.value)
        }

    @Test
    fun `updateLanguage to the current value is a no-op`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        mockLocale("de")
        val vm = viewModel(SessionState(language = "de"))
        advanceUntilIdle()

        vm.updateLanguage("de")
        advanceUntilIdle()

        coVerify(exactly = 0) { authRepository.updateLanguage(any()) }
        coVerify(exactly = 0) { appSettings.setLanguageOverride(any()) }
        verify { AppLocale.applyToSystem(appContext, "de") }
        assertNull(vm.events.value)
    }

    @Test
    fun `updateDateFormat persists server-side`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { authRepository.updateDateFormat("us") } returns Result.success(Unit)
        val vm = viewModel(SessionState(dateFormat = "eu"))
        advanceUntilIdle()

        vm.updateDateFormat("us")
        advanceUntilIdle()

        coVerify { authRepository.updateDateFormat("us") }
        assertNull(vm.events.value)
    }

    // Issue #4442.
    @Test
    fun `updateTimeFormat saves the choice on the server once`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { authRepository.updateTimeFormat(any()) } returns Result.success(Unit)
            val vm = viewModel(SessionState(timeFormat = "auto"))
            advanceUntilIdle()

            vm.updateTimeFormat("auto")
            vm.updateTimeFormat("24h")
            advanceUntilIdle()

            coVerify(exactly = 1) { authRepository.updateTimeFormat(any()) }
            coVerify(exactly = 1) { authRepository.updateTimeFormat("24h") }
            assertNull(vm.events.value)
        }

    @Test
    fun `a time format that could not be saved is not shown, and can be chosen again`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { authRepository.updateTimeFormat("24h") } returns
                Result.failure(ApiError.Server(500, "raw server text"))
            val vm = viewModel(SessionState(timeFormat = "12h"))
            advanceUntilIdle()

            repeat(2) {
                vm.updateTimeFormat("24h")
                advanceUntilIdle()
                assertEquals("12h", vm.uiState.value.session.timeFormat)
            }

            coVerify(exactly = 2) { authRepository.updateTimeFormat("24h") }
        }

    @Test
    fun `setThemePreference persists locally`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { appSettings.setThemePreference(AppSettingsRepository.THEME_DARK) } returns Unit
        val vm = viewModel()
        advanceUntilIdle()

        vm.setThemePreference(AppSettingsRepository.THEME_DARK)
        advanceUntilIdle()

        coVerify { appSettings.setThemePreference(AppSettingsRepository.THEME_DARK) }
    }

    @Test
    fun `setThemeId persists locally`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { appSettings.setThemeId("sprout") } returns Unit
        val vm = viewModel()
        advanceUntilIdle()

        vm.setThemeId("sprout")
        advanceUntilIdle()

        coVerify { appSettings.setThemeId("sprout") }
    }

    @Test
    fun `themeId flows into the ui state`() = runTest(mainDispatcherRule.testDispatcher) {
        val vm = viewModel(themeId = "sprout")
        advanceUntilIdle()

        assertEquals("sprout", vm.uiState.value.themeId)
    }

    @Test
    fun `changePassword success ends the session keeping unsent data and emits PasswordChanged`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery {
                authRepository.changePassword(
                    "old",
                    "new-pass"
                )
            } returns Result.success(Unit)
            coEvery { authRepository.endSessionKeepingUnsent() } returns Unit
            val vm = viewModel()
            advanceUntilIdle()

            vm.changePassword("old", "new-pass", "new-pass")
            advanceUntilIdle()

            coVerify { authRepository.changePassword("old", "new-pass") }
            coVerify { authRepository.endSessionKeepingUnsent() }
            coVerify(exactly = 0) { authRepository.logout() }
            assertEquals(SettingsEvent.PasswordChanged, vm.events.value)
            assertNull(vm.uiState.value.passwordError)
        }

    @Test
    fun `changePassword with a wrong current password surfaces the server error`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { authRepository.changePassword("wrong", "new-pass") } returns
                Result.failure(ApiError.Client(400, "Invalid value for field 'current_password'"))
            val vm = viewModel()
            advanceUntilIdle()

            vm.changePassword("wrong", "new-pass", "new-pass")
            advanceUntilIdle()

            assertEquals(
                "Invalid value for field 'current_password'",
                vm.uiState.value.passwordError?.message
            )
            assertNull(vm.events.value)
        }

    @Test
    fun `changePassword with mismatched confirm never reaches the server`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel()
            advanceUntilIdle()

            vm.changePassword("old", "new-pass", "different")
            advanceUntilIdle()

            coVerify(exactly = 0) { authRepository.changePassword(any(), any()) }
            assertEquals(R.string.settings_password_mismatch, vm.uiState.value.passwordErrorRes)
            assertNull(vm.uiState.value.passwordError)
        }

    @Test
    fun `themePreference flows into the ui state`() = runTest(mainDispatcherRule.testDispatcher) {
        val vm = viewModel(themePreference = AppSettingsRepository.THEME_DARK)
        advanceUntilIdle()

        assertEquals(AppSettingsRepository.THEME_DARK, vm.uiState.value.themePreference)
    }

    // --- Issue #722: fully biometric login ---

    @Test
    fun `block screenshots defaults to off and setting it persists device-locally`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { localAuthSettings.setBlockScreenshots(any()) } returns Unit
            val vm = viewModel()
            advanceUntilIdle()
            assertFalse(vm.uiState.value.blockScreenshots)

            vm.setBlockScreenshots(true)
            advanceUntilIdle()

            assertTrue(vm.uiState.value.blockScreenshots)
            coVerify { localAuthSettings.setBlockScreenshots(true) }
        }

    @Test
    fun `removing biometric sign-in calls the device grant manager`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { deviceGrantManager.removeEnrollment() } returns Result.success(Unit)
        val vm = viewModel()
        advanceUntilIdle()

        vm.performBiometricRemove()

        coVerify { deviceGrantManager.removeEnrollment() }
        assertFalse(vm.uiState.value.isBiometricBusy)
    }

    // --- Issue #1759: App lock is one control; biometric sign-in follows it ---

    // Enabling biometric sign-in from Settings re-authenticates (maintainer spec): switching the
    // lock on asks for the password (plus a code when TOTP is on) before any grant is minted.
    @Test
    fun `switching app lock on asks to re-authenticate before enrolling biometric sign-in`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { localAuthSettings.setRequireLocalAuth(any()) } returns Unit
            coEvery { authRepository.getTwoFactorStatus() } returns
                Result.success(TwoFactorStatusResponse(enabled = false))
            val vm = viewModel()
            advanceUntilIdle()

            vm.setAppLock(enabled = true, offerBiometricSignIn = true)
            advanceUntilIdle()

            assertTrue(vm.uiState.value.requireLocalAuth)
            coVerify { localAuthSettings.setRequireLocalAuth(true) }
            coVerify(exactly = 0) { deviceGrantManager.enroll(any(), any()) }
            val prompt = vm.uiState.value.biometricReauth
            assertNotNull(prompt)
            assertFalse(prompt!!.needsCode)
        }

    @Test
    fun `the re-auth prompt asks for a code when TOTP is on`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { localAuthSettings.setRequireLocalAuth(any()) } returns Unit
            coEvery { authRepository.getTwoFactorStatus() } returns
                Result.success(TwoFactorStatusResponse(enabled = true))
            val vm = viewModel()
            advanceUntilIdle()

            vm.setAppLock(enabled = true, offerBiometricSignIn = true)
            advanceUntilIdle()

            assertTrue(vm.uiState.value.biometricReauth!!.needsCode)
        }

    @Test
    fun `submitting the re-auth enrolls with the password and code`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { localAuthSettings.setRequireLocalAuth(any()) } returns Unit
            coEvery { authRepository.getTwoFactorStatus() } returns
                Result.success(TwoFactorStatusResponse(enabled = true))
            coEvery { deviceGrantManager.enroll(any(), any()) } returns Result.success(Unit)
            val vm = viewModel()
            advanceUntilIdle()
            vm.setAppLock(enabled = true, offerBiometricSignIn = true)
            advanceUntilIdle()

            vm.submitBiometricReauth(password = "hunter22", code = " 123456 ")
            advanceUntilIdle()

            coVerify(exactly = 1) {
                deviceGrantManager.enroll(any(), DeviceGrantReauth("hunter22", Code("123456")))
            }
            assertNull(vm.uiState.value.biometricReauth)
        }

    @Test
    fun `a rejected re-auth keeps the prompt open with an error`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { localAuthSettings.setRequireLocalAuth(any()) } returns Unit
            coEvery { authRepository.getTwoFactorStatus() } returns
                Result.success(TwoFactorStatusResponse(enabled = false))
            coEvery { deviceGrantManager.enroll(any(), any()) } returns
                Result.failure(Exception("400"))
            val vm = viewModel()
            advanceUntilIdle()
            vm.setAppLock(enabled = true, offerBiometricSignIn = true)
            advanceUntilIdle()

            vm.submitBiometricReauth(password = "wrong", code = "")
            advanceUntilIdle()

            coVerify { deviceGrantManager.enroll(any(), DeviceGrantReauth("wrong", null)) }
            assertEquals(
                R.string.biometric_reauth_error,
                vm.uiState.value.biometricReauth?.errorRes
            )
        }

    @Test
    fun `cancelling the re-auth mints no grant`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { localAuthSettings.setRequireLocalAuth(any()) } returns Unit
        coEvery { authRepository.getTwoFactorStatus() } returns
            Result.success(TwoFactorStatusResponse(enabled = false))
        val vm = viewModel()
        advanceUntilIdle()
        vm.setAppLock(enabled = true, offerBiometricSignIn = true)
        advanceUntilIdle()

        vm.cancelBiometricReauth()
        advanceUntilIdle()

        assertNull(vm.uiState.value.biometricReauth)
        coVerify(exactly = 0) { deviceGrantManager.enroll(any(), any()) }
    }

    @Test
    fun `switching app lock on does not enroll when the server predates device grants`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { localAuthSettings.setRequireLocalAuth(any()) } returns Unit
            val vm = viewModel()
            advanceUntilIdle()

            vm.setAppLock(enabled = true, offerBiometricSignIn = false)
            advanceUntilIdle()

            assertTrue(vm.uiState.value.requireLocalAuth)
            coVerify(exactly = 0) { deviceGrantManager.enroll(any(), any()) }
        }

    @Test
    fun `switching app lock on does not enroll twice`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { localAuthSettings.setRequireLocalAuth(any()) } returns Unit
        val vm = viewModel(enrollment = BiometricEnrollmentStatus.ENROLLED)
        advanceUntilIdle()

        vm.setAppLock(enabled = true, offerBiometricSignIn = true)
        advanceUntilIdle()

        coVerify(exactly = 0) { deviceGrantManager.enroll(any(), any()) }
    }

    @Test
    fun `switching app lock off removes an existing biometric enrolment`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { localAuthSettings.setRequireLocalAuth(any()) } returns Unit
            coEvery { deviceGrantManager.removeEnrollment() } returns Result.success(Unit)
            val vm = viewModel(enrollment = BiometricEnrollmentStatus.ENROLLED)
            advanceUntilIdle()

            // Even on an old server (offer = false) an enrolled install can always revoke.
            vm.setAppLock(enabled = false, offerBiometricSignIn = false)
            advanceUntilIdle()

            assertFalse(vm.uiState.value.requireLocalAuth)
            coVerify(exactly = 1) { deviceGrantManager.removeEnrollment() }
        }

    @Test
    fun `switching app lock off revokes the grant before it clears the lock`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { localAuthSettings.setRequireLocalAuth(any()) } returns Unit
            lateinit var vm: SettingsViewModel
            var lockOnWhileRevoking: Boolean? = null
            coEvery { deviceGrantManager.removeEnrollment() } answers {
                lockOnWhileRevoking = vm.uiState.value.requireLocalAuth
                Result.success(Unit)
            }
            vm = viewModel(enrollment = BiometricEnrollmentStatus.ENROLLED, requireLocalAuth = true)
            advanceUntilIdle()

            vm.setAppLock(enabled = false, offerBiometricSignIn = true)
            advanceUntilIdle()

            // The lock was still on while the server revoked the grant, and only came off after.
            assertEquals(true, lockOnWhileRevoking)
            assertFalse(vm.uiState.value.requireLocalAuth)
            coVerify { localAuthSettings.setRequireLocalAuth(false) }
        }

    @Test
    fun `a failed revoke leaves the app lock on and says so`() =
        runTest(mainDispatcherRule.testDispatcher) {
            // Offline / server error: the grant is still live server-side, so the lock in front of it
            // must not come off.
            coEvery { deviceGrantManager.removeEnrollment() } returns Result.failure(
                Exception("offline")
            )
            val vm = viewModel(
                enrollment = BiometricEnrollmentStatus.ENROLLED,
                requireLocalAuth = true
            )
            advanceUntilIdle()

            vm.setAppLock(enabled = false, offerBiometricSignIn = true)
            advanceUntilIdle()

            assertTrue(vm.uiState.value.requireLocalAuth)
            coVerify(exactly = 0) { localAuthSettings.setRequireLocalAuth(false) }
            assertEquals(R.string.biometric_remove_error, vm.uiState.value.biometricErrorRes)
            assertFalse(vm.uiState.value.isBiometricBusy)
        }

    @Test
    fun `switching app lock off without an enrolment only clears the lock`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { localAuthSettings.setRequireLocalAuth(any()) } returns Unit
            val vm = viewModel()
            advanceUntilIdle()

            vm.setAppLock(enabled = false, offerBiometricSignIn = true)
            advanceUntilIdle()

            coVerify { localAuthSettings.setRequireLocalAuth(false) }
            coVerify(exactly = 0) { deviceGrantManager.removeEnrollment() }
        }

    @Test
    fun `app lock cannot be switched on where the device cannot satisfy it`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(localAuthSupported = false)
            advanceUntilIdle()

            vm.setAppLock(enabled = true, offerBiometricSignIn = true)
            advanceUntilIdle()

            assertFalse(vm.uiState.value.requireLocalAuth)
            coVerify(exactly = 0) { deviceGrantManager.enroll(any(), any()) }
        }

    // Issue #4039: the grant may exist although its token never arrived.
    @Test
    fun `a lost answer to enrollment does not blame the password`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { localAuthSettings.setRequireLocalAuth(any()) } returns Unit
            coEvery { authRepository.getTwoFactorStatus() } returns
                Result.success(TwoFactorStatusResponse(enabled = false))
            coEvery { deviceGrantManager.enroll(any(), any()) } returns
                Result.failure(ApiError.Network(java.io.IOException("reset")))
            val vm = viewModel()
            advanceUntilIdle()
            vm.setAppLock(enabled = true, offerBiometricSignIn = true)
            advanceUntilIdle()

            vm.submitBiometricReauth("password", "")
            advanceUntilIdle()

            assertEquals(
                R.string.biometric_enroll_lost,
                vm.uiState.value.biometricReauth?.errorRes
            )
        }

    // Issue #4224: the screen resumes right after the permission dialog, while
    // the new value is still being written.
    @Test
    fun `resuming while the call grant is being saved leaves the switch on`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel()
            var stored = false
            coEvery { trackingSettings.callTrackingEnabled() } coAnswers { stored }
            coEvery { trackingSettings.setCallTrackingEnabled(any()) } coAnswers {
                delay(100)
                stored = firstArg()
            }
            advanceUntilIdle()
            vm.setCallTrackingEnabled(true)
            every { permissionChecker.isGranted(TrackingPermissions.READ_CALL_LOG) } returns true
            every { permissionChecker.isGranted(TrackingPermissions.READ_PHONE_STATE) } returns true

            vm.onPermissionRequestResult(
                TrackingPermissionRequest.CALL_TRACKING,
                permanentlyDenied = false
            )
            vm.refreshPermissionState()
            advanceUntilIdle()

            assertTrue(vm.uiState.value.callTrackingEnabled)
        }

    // Issue #4224: the screen resumes right after the permission dialog, while
    // the new value is still being written.
    @Test
    fun `resuming while the SMS grant is being saved leaves the switch on`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel()
            var stored = false
            coEvery { trackingSettings.smsTrackingEnabled() } coAnswers { stored }
            coEvery { trackingSettings.setSmsTrackingEnabled(any()) } coAnswers {
                delay(100)
                stored = firstArg()
            }
            advanceUntilIdle()
            vm.setSmsTrackingEnabled(true)
            every { permissionChecker.isGranted(TrackingPermissions.READ_SMS) } returns true
            every { permissionChecker.isGranted(TrackingPermissions.RECEIVE_SMS) } returns true

            vm.onPermissionRequestResult(
                TrackingPermissionRequest.SMS_TRACKING,
                permanentlyDenied = false
            )
            vm.refreshPermissionState()
            advanceUntilIdle()

            assertTrue(vm.uiState.value.smsTrackingEnabled)
        }

    // Issue #4224: the screen resumes right after the permission dialog, while
    // the new value is still being written.
    @Test
    fun `resuming while the notification grant is being saved leaves the switch on`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel(notificationsStored = false, notificationsGranted = false)
            var stored = false
            coEvery { trackingSettings.notificationsEnabled() } coAnswers { stored }
            coEvery { trackingSettings.setNotificationsEnabled(any()) } coAnswers {
                delay(100)
                stored = firstArg()
            }
            advanceUntilIdle()
            vm.setNotificationsEnabled(true)
            every { permissionChecker.isGranted(TrackingPermissions.POST_NOTIFICATIONS) } returns
                true

            vm.onPermissionRequestResult(
                TrackingPermissionRequest.NOTIFICATIONS,
                permanentlyDenied = false
            )
            vm.refreshPermissionState()
            advanceUntilIdle()

            assertTrue(vm.uiState.value.notificationsEnabled)
        }

    // Issue #4239: only an explicit has_password = false marks the account passwordless.
    @Test
    fun `refreshHasPassword is false only when the server says so`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel()
            listOf(false to false, true to true, null to true).forEach { (reported, expected) ->
                coEvery { authRepository.fetchCurrentUser() } returns
                    Result.success(UserProfile(id = 7, hasPassword = reported))
                vm.refreshHasPassword()
                advanceUntilIdle()

                assertEquals(expected, vm.uiState.value.hasPassword)
            }
        }

    @Test
    fun `a failed has_password read does not keep hiding the password row`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel()
            coEvery { authRepository.fetchCurrentUser() } returns
                Result.success(UserProfile(id = 7, hasPassword = false))
            vm.refreshHasPassword()
            advanceUntilIdle()
            coEvery { authRepository.fetchCurrentUser() } returns
                Result.failure(IllegalStateException("offline"))

            vm.refreshHasPassword()
            advanceUntilIdle()

            assertTrue(vm.uiState.value.hasPassword)
        }

    @Test
    fun `a newer has_password read wins over a slower older one`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = viewModel()
            coEvery { authRepository.fetchCurrentUser() } coAnswers {
                delay(100)
                Result.success(UserProfile(id = 7, hasPassword = false))
            }
            vm.refreshHasPassword()
            runCurrent()
            coEvery { authRepository.fetchCurrentUser() } returns
                Result.success(UserProfile(id = 8, hasPassword = true))

            vm.refreshHasPassword()
            advanceUntilIdle()

            assertTrue(vm.uiState.value.hasPassword)
        }

    @Test
    fun `signing out waits for the dialog, with or without data at risk`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        listOf(DataAtRisk(0, 0, 0), DataAtRisk(2, 0, 1)).forEach { risk ->
            coEvery { sessionManager.dataAtRisk() } returns risk
            coEvery { authRepository.logout() } returns Unit
            val vm = viewModel()
            advanceUntilIdle()

            vm.logout()
            advanceUntilIdle()
            assertEquals(risk, vm.dataLoss.value?.risk)
            vm.onDataLoss(DataLossChoice.Cancel)
            advanceUntilIdle()
        }
        coVerify(exactly = 0) { authRepository.logout() }
    }

    // Issue #4378: the two-factor status reports only the authenticator app, so the
    // prompt also reads the passkey list.

    /** Switches the app lock on against an account and returns the open prompt's ViewModel. */
    private fun TestScope.openReauthPrompt(
        authenticatorApp: Boolean = false,
        passkeys: Result<List<WebAuthnCredential>> = Result.success(listOf(PASSKEY))
    ): SettingsViewModel {
        coEvery { localAuthSettings.setRequireLocalAuth(any()) } returns Unit
        coEvery { authRepository.getTwoFactorStatus() } returns
            Result.success(TwoFactorStatusResponse(enabled = authenticatorApp))
        coEvery { passkeyRepository.listPasskeys() } returns passkeys
        coEvery { deviceGrantManager.enroll(any(), any()) } returns Result.success(Unit)
        val vm = viewModel()
        advanceUntilIdle()
        vm.setAppLock(enabled = true, offerBiometricSignIn = true)
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `a passkey-only account is asked for a recovery code or a passkey`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val prompt = openReauthPrompt().uiState.value.biometricReauth!!

            assertTrue(prompt.needsCode)
            assertTrue(prompt.hasPasskey)
            assertFalse(prompt.authenticatorApp)
        }

    @Test
    fun `a passkey-only account turns on biometric sign-in with a passkey`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = openReauthPrompt()

            vm.submitBiometricReauthWithPasskey(appContext, "hunter22")
            advanceUntilIdle()

            coVerify(exactly = 1) {
                deviceGrantManager.enroll(
                    any(),
                    DeviceGrantReauth("hunter22", Assertion(ASSERTION))
                )
            }
            assertEquals(listOf(OPTIONS), passkeyClient.requested)
            assertNull(vm.uiState.value.biometricReauth)
            assertFalse(vm.uiState.value.isBiometricBusy)
        }

    @Test
    fun `a passkey-only account uses a recovery code`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = openReauthPrompt()

            vm.submitBiometricReauth("hunter22", " AAAAA-BBBBB ")
            advanceUntilIdle()

            coVerify(exactly = 1) {
                deviceGrantManager.enroll(
                    any(),
                    DeviceGrantReauth("hunter22", Code("AAAAA-BBBBB"))
                )
            }
        }

    @Test
    fun `an account without a second factor is asked for the password only`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = openReauthPrompt(passkeys = Result.success(emptyList()))

            val prompt = vm.uiState.value.biometricReauth!!
            assertFalse(prompt.needsCode)
            assertFalse(prompt.hasPasskey)
        }

    @Test
    fun `a failed passkey list shows the code field`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = openReauthPrompt(
                passkeys = Result.failure(ApiError.Network(java.io.IOException("offline")))
            )

            val prompt = vm.uiState.value.biometricReauth!!
            assertTrue(prompt.needsCode)
            assertFalse(prompt.hasPasskey)
        }

    @Test
    fun `a server without the passkey list asks for the password only`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = openReauthPrompt(
                passkeys = Result.failure(ApiError.Client(404, "not found"))
            )

            assertFalse(vm.uiState.value.biometricReauth!!.needsCode)
        }

    @Test
    fun `a failed two-factor status still offers the passkey and either code`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { localAuthSettings.setRequireLocalAuth(any()) } returns Unit
            coEvery { authRepository.getTwoFactorStatus() } returns
                Result.failure(ApiError.Server(500, "boom"))
            coEvery { passkeyRepository.listPasskeys() } returns Result.success(listOf(PASSKEY))
            val vm = viewModel()
            advanceUntilIdle()

            vm.setAppLock(enabled = true, offerBiometricSignIn = true)
            advanceUntilIdle()

            val prompt = vm.uiState.value.biometricReauth!!
            assertTrue(prompt.needsCode)
            assertTrue(prompt.hasPasskey)
            assertTrue(prompt.authenticatorApp)
        }

    @Test
    fun `a device without passkey support still asks for a recovery code`() =
        runTest(mainDispatcherRule.testDispatcher) {
            passkeysSupported = false

            val prompt = openReauthPrompt().uiState.value.biometricReauth!!

            assertTrue(prompt.needsCode)
            assertFalse(prompt.hasPasskey)
        }

    @Test
    fun `closing the passkey prompt sends nothing and keeps the dialog`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = openReauthPrompt()
            passkeyClient.getResult = PasskeyResult.Cancelled

            vm.submitBiometricReauthWithPasskey(appContext, "hunter22")
            advanceUntilIdle()

            coVerify(exactly = 0) { deviceGrantManager.enroll(any(), any()) }
            assertNull(vm.uiState.value.biometricReauth!!.errorRes)
            assertFalse(vm.uiState.value.isBiometricBusy)
        }

    @Test
    fun `a passkey the device cannot use says why`() = runTest(mainDispatcherRule.testDispatcher) {
        val vm = openReauthPrompt()
        passkeyClient.getResult = PasskeyResult.NoMatchingPasskey

        vm.submitBiometricReauthWithPasskey(appContext, "hunter22")
        advanceUntilIdle()

        coVerify(exactly = 0) { deviceGrantManager.enroll(any(), any()) }
        assertEquals(
            R.string.settings_passkeys_no_other_here,
            vm.uiState.value.biometricReauth!!.errorRes
        )
        assertFalse(vm.uiState.value.isBiometricBusy)
    }

    @Test
    fun `refused passkey options show the server's answer`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = openReauthPrompt()
            val refusal = ApiError.Client(429, "slow down")
            coEvery { passkeyRepository.beginProof(null) } returns Result.failure(refusal)

            vm.submitBiometricReauthWithPasskey(appContext, "hunter22")
            advanceUntilIdle()

            coVerify(exactly = 0) { deviceGrantManager.enroll(any(), any()) }
            assertEquals(refusal, vm.uiState.value.biometricReauth!!.error)
            assertFalse(vm.uiState.value.isBiometricBusy)
        }

    @Test
    fun `a second tap while the passkey prompt is open does nothing`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = openReauthPrompt()

            vm.submitBiometricReauthWithPasskey(appContext, "hunter22")
            vm.submitBiometricReauthWithPasskey(appContext, "hunter22")
            vm.submitBiometricReauth("hunter22", "AAAAA-BBBBB")
            advanceUntilIdle()

            coVerify(exactly = 1) { deviceGrantManager.enroll(any(), any()) }
            coVerify(exactly = 1) { passkeyRepository.beginProof(null) }
        }

    @Test
    fun `no passkey ceremony runs unless the prompt offers one`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = openReauthPrompt(passkeys = Result.success(emptyList()))

            vm.submitBiometricReauthWithPasskey(appContext, "hunter22")
            advanceUntilIdle()

            coVerify(exactly = 0) { passkeyRepository.beginProof(any()) }
            coVerify(exactly = 0) { deviceGrantManager.enroll(any(), any()) }
        }

    private companion object {
        const val OPTIONS = """{"publicKey":{}}"""
        const val ASSERTION = """{"id":"asserted"}"""
        val PASSKEY = WebAuthnCredential("id-phone", "Phone", "2026-09-01T10:00:00Z", null)
    }
}
