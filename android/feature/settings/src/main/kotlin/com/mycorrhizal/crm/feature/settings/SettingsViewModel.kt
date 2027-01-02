package com.mycorrhizal.crm.feature.settings

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.data.auth.DeviceGrantManager
import com.mycorrhizal.crm.data.passkey.PasskeyAvailability
import com.mycorrhizal.crm.data.passkey.PasskeyCredentialClient
import com.mycorrhizal.crm.data.repository.AppLocale
import com.mycorrhizal.crm.data.session.DataLossGate
import com.mycorrhizal.crm.domain.about.AppBuildInfo
import com.mycorrhizal.crm.domain.repository.AppSettingsRepository
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.AutoLockDelay
import com.mycorrhizal.crm.domain.repository.BiometricEnrollmentStatus
import com.mycorrhizal.crm.domain.repository.DataLossChoice
import com.mycorrhizal.crm.domain.repository.DataLossPrompt
import com.mycorrhizal.crm.domain.repository.DeviceGrantReauth
import com.mycorrhizal.crm.domain.repository.LocalAuthCapabilities
import com.mycorrhizal.crm.domain.repository.LocalAuthSettingsRepository
import com.mycorrhizal.crm.domain.repository.OfflineCacheAreaStats
import com.mycorrhizal.crm.domain.repository.OfflineCacheDiagnosticsRepository
import com.mycorrhizal.crm.domain.repository.PasskeyRepository
import com.mycorrhizal.crm.domain.repository.PendingInteractionRepository
import com.mycorrhizal.crm.domain.repository.SecondFactorProof
import com.mycorrhizal.crm.domain.repository.ServerCompatibilityRepository
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.domain.repository.TrackingSettingsRepository
import com.mycorrhizal.crm.feature.tracking.CallSmsTrackingCapability
import com.mycorrhizal.crm.feature.tracking.PermissionChecker
import com.mycorrhizal.crm.feature.tracking.TrackingCatchUpScheduler
import com.mycorrhizal.crm.feature.tracking.TrackingPermissions
import com.mycorrhizal.crm.model.network.ServerHealth
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.mayHaveBeenApplied
import com.mycorrhizal.crm.network.toApiError
import com.mycorrhizal.crm.ui.R
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Which opt-in a runtime-permission request belongs to. */
enum class TrackingPermissionRequest {
    CALL_TRACKING,
    SMS_TRACKING,
    NOTIFICATIONS
}

/**
 * Why a tracking-permission dialog is showing (issue #721).
 * [Rationale] follows a plain denial — explain and offer a retry.
 * [AppSettings] follows a permanent denial ("don't ask again") — the only
 * remaining path is the system app-settings page.
 */
sealed interface TrackingPermissionDialog {
    data class Rationale(val request: TrackingPermissionRequest) : TrackingPermissionDialog
    data class AppSettings(val request: TrackingPermissionRequest) : TrackingPermissionDialog
}

data class SettingsUiState(
    val session: SessionState = SessionState(),
    /** Issue #1293: the passkey gate is open, so Settings offers the Passkeys screen. */
    val passkeysAvailable: Boolean = false,
    /** Issue #4239: false only for an account the server reports as having no local password. */
    val hasPassword: Boolean = true,
    val isLoggingOut: Boolean = false,
    val callTrackingEnabled: Boolean = false,
    val smsTrackingEnabled: Boolean = false,
    /**
     * Issue #1200: whether this build offers the call/SMS capture feature at
     * all. False in the play flavor (Google Play restricts its permissions);
     * the screen then hides the two capture toggles and the unknown-numbers
     * option instead of offering a switch that cannot work.
     */
    val callSmsTrackingAvailable: Boolean = true,
    val notificationsEnabled: Boolean = true,
    /**
     * Issue #1029: stage interactions whose number matches no cached contact
     * (the pre-#1029 firehose). Off by default; turning it on also re-enables
     * the quick-capture overlay for unknown callers.
     */
    val includeUnknownNumbers: Boolean = false,
    /** Issue #1029: local-only count of interactions the capture policy dropped. */
    val filteredUnknownCount: Int = 0,
    /** Issue #3454: outbox rows that no longer retry; shown in Settings > Tracking. */
    val failedOutboxCount: Int = 0,
    val themePreference: String = AppSettingsRepository.THEME_SYSTEM,
    val themeId: String = AppSettingsRepository.THEME_ID_DEFAULT,
    val isChangingPassword: Boolean = false,
    /** Static password validation error as a string resource id, resolved in the UI (mirrors LoginViewModel). */
    @StringRes val passwordErrorRes: Int? = null,
    /** Dynamic password-change error text (server message). */
    val passwordError: ApiError? = null,
    // Issue #722: the opt-in local app lock.
    val requireLocalAuth: Boolean = false,
    val autoLockDelay: AutoLockDelay = AutoLockDelay.DEFAULT,
    // Issue #1741: opt-in FLAG_SECURE (block screenshots / screen recording). Device-local.
    val blockScreenshots: Boolean = false,
    /** Whether the device can currently satisfy the local gate (strong biometric or secure lock screen). */
    val localAuthSupported: Boolean = true,
    // Issue #722: fully biometric login — enrollment state + in-flight flags.
    val biometricEnrollmentStatus: BiometricEnrollmentStatus = BiometricEnrollmentStatus.UNASKED,
    val isBiometricBusy: Boolean = false,
    @StringRes val biometricErrorRes: Int? = null,
    /** Non-null while the "Confirm it's you" dialog for enabling biometric sign-in is open. */
    val biometricReauth: BiometricReauthPrompt? = null,
    /**
     * Issue #721: a tracking toggle was switched on whose OS permissions are
     * not (all) granted — the UI must show the runtime permission dialog for
     * this request and report the outcome back via
     * [SettingsViewModel.onPermissionRequestResult]. Null when no system
     * dialog is pending.
     */
    val pendingPermissionRequest: TrackingPermissionRequest? = null,
    /** Issue #721: a tracking-permission denial dialog to render (or null). */
    val permissionDialog: TrackingPermissionDialog? = null,
    /** ADR 0048: what is saved for offline reads (counts and times only), shown under About. */
    val offlineData: List<OfflineCacheAreaStats> = emptyList(),
    /** Issue #1420: this build's identity; null hides the About section. */
    val buildInfo: AppBuildInfo? = null,
    /** Issue #1420: the active server's /health, once looked up (null while loading or on failure). */
    val serverHealth: ServerHealth? = null,
    /** Issue #1420: the /health lookup failed — About shows a dash. Never blocks the screen. */
    val serverLookupFailed: Boolean = false
)

sealed interface SettingsEvent {
    data object LoggedOut : SettingsEvent

    /** A language change was persisted — the Activity must recreate to re-resolve resources. */
    data object LocaleChanged : SettingsEvent

    /** Password change succeeded; the server invalidated every JWT, so the user must re-login. */
    data object PasswordChanged : SettingsEvent
}

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val authRepository: AuthRepository,
    private val trackingSettings: TrackingSettingsRepository,
    private val pendingInteractions: PendingInteractionRepository,
    private val appSettings: AppSettingsRepository,
    private val localAuthSettings: LocalAuthSettingsRepository,
    private val localAuthCapabilities: LocalAuthCapabilities,
    private val deviceGrantManager: DeviceGrantManager,
    private val permissionChecker: PermissionChecker,
    private val catchUpScheduler: TrackingCatchUpScheduler,
    // Issue #1200: false in the play flavor, whose build omits the entire
    // call/SMS capture feature — the toggles are hidden rather than shown
    // broken, and the setters are inert.
    private val callSmsTrackingCapability: CallSmsTrackingCapability,
    // Issue #1293 / ADR 0034: gates the Passkeys entry point (server capability + device support).
    private val passkeyAvailability: PasskeyAvailability,
    private val passkeyRepository: PasskeyRepository,
    private val passkeyClient: PasskeyCredentialClient,
    // Issue #1420: the About section — build identity + the server's own /health.
    buildInfo: AppBuildInfo,
    private val serverCompatibility: ServerCompatibilityRepository,
    private val offlineCacheDiagnostics: OfflineCacheDiagnosticsRepository,
    @ApplicationContext private val appContext: Context,
    private val dataLossGate: DataLossGate
) : ViewModel() {

    private val trackingPreferencesMutex = Mutex()

    private var hasPasswordRead: Job? = null

    private val _uiState = MutableStateFlow(SettingsUiState(buildInfo = buildInfo))
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    private val _events = MutableStateFlow<SettingsEvent?>(null)
    val events: StateFlow<SettingsEvent?> = _events

    /** Serializes best-effort language PATCHes so a newer local choice is not overwritten server-side. */
    private val languageSync = Mutex()

    init {
        viewModelScope.launch {
            authRepository.observeSession().collect { session ->
                _uiState.update { it.copy(session = session) }
            }
        }
        viewModelScope.launch {
            val available = passkeyAvailability.isAvailable()
            _uiState.update { it.copy(passkeysAvailable = available) }
        }
        refreshPermissionState()
        // Informational, like the server lookup below: a failure just leaves the section out.
        viewModelScope.launch {
            val stats = runCatching { offlineCacheDiagnostics.stats() }.getOrDefault(emptyList())
            _uiState.update { it.copy(offlineData = stats) }
        }
        // Issue #1420: informational only — a failing (or throwing) lookup renders
        // a dash and must never block the rest of Settings.
        viewModelScope.launch {
            val result = runCatching {
                serverCompatibility.getServerHealth()
            }.getOrElse {
                Result.failure(
                    it
                )
            }
            result
                .onSuccess { health -> _uiState.update { it.copy(serverHealth = health) } }
                .onFailure { _uiState.update { it.copy(serverLookupFailed = true) } }
        }
        viewModelScope.launch {
            appSettings.themePreference().collect { pref ->
                _uiState.update { it.copy(themePreference = pref) }
            }
        }
        viewModelScope.launch {
            appSettings.themeId().collect { id ->
                _uiState.update { it.copy(themeId = id) }
            }
        }
        // Issue #722: the app-lock opt-in + its timeout, collected so the
        // toggle follows the persisted value live. The capability check is a
        // one-shot read (device posture doesn't change mid-session).
        viewModelScope.launch {
            localAuthSettings.requireLocalAuth().collect { enabled ->
                _uiState.update { it.copy(requireLocalAuth = enabled) }
            }
        }
        viewModelScope.launch {
            localAuthSettings.blockScreenshots().collect { enabled ->
                _uiState.update { it.copy(blockScreenshots = enabled) }
            }
        }
        viewModelScope.launch {
            localAuthSettings.autoLockDelay().collect { delay ->
                _uiState.update { it.copy(autoLockDelay = delay) }
            }
        }
        viewModelScope.launch {
            localAuthSettings.biometricEnrollmentStatus().collect { status ->
                _uiState.update { it.copy(biometricEnrollmentStatus = status) }
            }
        }
        _uiState.update { it.copy(localAuthSupported = localAuthCapabilities.canEnableLocalAuth()) }
    }

    /**
     * Issue #4239: re-reads `has_password` for the account on screen. Only an explicit false hides
     * the password row; an older server or a failed read keeps it. A newer read replaces an older
     * one, so an answer for a previous server profile cannot land last.
     */
    fun refreshHasPassword() {
        hasPasswordRead?.cancel()
        hasPasswordRead = viewModelScope.launch {
            val user = authRepository.fetchCurrentUser().getOrNull()
            ensureActive()
            _uiState.update { it.copy(hasPassword = user?.hasPassword != false) }
        }
    }

    /**
     * Issue #721: reconcile the tracking toggles with the real OS grant state.
     *
     * The DataStore flag is only ever true while the matching permissions are
     * granted. If the flag is true but a permission was revoked in system
     * settings since, tracking is *off*: the flag is persisted false, the
     * foreground detection service stops, and the toggle renders off — a
     * toggle that claims "on" while capturing nothing would be lying. Called
     * on ViewModel creation and again whenever the screen resumes (a revoke
     * while the Settings screen is open, followed by a return from system
     * settings, must flip the toggle immediately).
     */
    fun refreshPermissionState() {
        updateTrackingPreferences {
            val callStored = trackingSettings.callTrackingEnabled()
            val smsStored = trackingSettings.smsTrackingEnabled()
            val notificationsStored = trackingSettings.notificationsEnabled()
            val callGranted = callPermissionsGranted()
            val smsGranted = smsPermissionsGranted()
            val notificationsGranted = notificationsPermissionGranted()

            if (callStored && !callGranted) {
                trackingSettings.setCallTrackingEnabled(false)
                stopCallDetectionService()
            }
            if (smsStored && !smsGranted) {
                trackingSettings.setSmsTrackingEnabled(false)
            }
            // Issue #1919: the notifications toggle is the same kind of claim —
            // on only while the OS grant actually allows a notification to post.
            if (notificationsStored && !notificationsGranted) {
                trackingSettings.setNotificationsEnabled(false)
            }

            _uiState.update {
                it.copy(
                    callSmsTrackingAvailable = callSmsTrackingCapability.isAvailable(),
                    callTrackingEnabled = callStored && callGranted,
                    smsTrackingEnabled = smsStored && smsGranted,
                    notificationsEnabled = notificationsStored && notificationsGranted,
                    // Issue #1029: the capture-policy escape hatch + its
                    // diagnostics counter are plain reads (not flows), refreshed
                    // with the rest of the tracking state.
                    includeUnknownNumbers = trackingSettings.includeUnknownNumbers(),
                    filteredUnknownCount = trackingSettings.filteredUnknownCount(),
                    failedOutboxCount = pendingInteractions.failedPermanentlyCount()
                )
            }
        }
    }

    /**
     * Issue #4224: the screen resumes as soon as the permission dialog closes,
     * so a reconcile could read a toggle's old value while the new one was still
     * being written and switch it back off in the UI. Running reads and writes
     * one at a time, in call order, rules that out.
     */
    private fun updateTrackingPreferences(block: suspend () -> Unit) {
        viewModelScope.launch { trackingPreferencesMutex.withLock { block() } }
    }

    // --- tracking toggles (issue #721) ---

    /**
     * Turning call tracking on only takes effect once READ_CALL_LOG +
     * READ_PHONE_STATE are granted. Already granted → enable immediately;
     * otherwise ask the UI to show the runtime permission dialog (the toggle
     * itself stays off until [onPermissionRequestResult] reports the grant).
     */
    fun setCallTrackingEnabled(enabled: Boolean) {
        // Issue #1200: no-op in a build without the capture feature (the UI
        // hides the toggle, so this is only a defensive guard).
        if (!callSmsTrackingCapability.isAvailable()) return
        if (_uiState.value.pendingPermissionRequest != null && enabled) return
        if (!enabled) {
            // A disable wins over an in-flight request *for the same feature*:
            // the system dialog is modal, so a toggle-off while one is up is a
            // deliberate cancel — clearing the pending request also makes a
            // late dialog outcome (which the OS still delivers) a no-op in
            // onPermissionRequestResult.
            _uiState.update {
                it.copy(
                    callTrackingEnabled = false,
                    pendingPermissionRequest = if (_uiState.value.pendingPermissionRequest ==
                        TrackingPermissionRequest.CALL_TRACKING
                    ) {
                        null
                    } else {
                        _uiState.value.pendingPermissionRequest
                    }
                )
            }
            updateTrackingPreferences {
                trackingSettings.setCallTrackingEnabled(false)
                stopCallDetectionService()
            }
            return
        }
        if (callPermissionsGranted()) {
            enableCallTracking()
        } else {
            _uiState.update {
                it.copy(
                    pendingPermissionRequest = TrackingPermissionRequest.CALL_TRACKING
                )
            }
        }
    }

    /**
     * SMS tracking mirrors [setCallTrackingEnabled] with the READ_SMS +
     * RECEIVE_SMS grant set.
     */
    fun setSmsTrackingEnabled(enabled: Boolean) {
        if (!callSmsTrackingCapability.isAvailable()) return
        if (_uiState.value.pendingPermissionRequest != null && enabled) return
        if (!enabled) {
            _uiState.update {
                it.copy(
                    smsTrackingEnabled = false,
                    pendingPermissionRequest = if (_uiState.value.pendingPermissionRequest ==
                        TrackingPermissionRequest.SMS_TRACKING
                    ) {
                        null
                    } else {
                        _uiState.value.pendingPermissionRequest
                    }
                )
            }
            updateTrackingPreferences { trackingSettings.setSmsTrackingEnabled(false) }
            return
        }
        if (smsPermissionsGranted()) {
            enableSmsTracking()
        } else {
            _uiState.update {
                it.copy(
                    pendingPermissionRequest = TrackingPermissionRequest.SMS_TRACKING
                )
            }
        }
    }

    /**
     * Issue #1919: mirror the call/SMS flow for the notifications toggle. On
     * API 33+ turning it on requires POST_NOTIFICATIONS; without the grant the
     * preference is never persisted and the toggle stays off after the system's
     * denial, so the row can't claim notifications work when they cannot post.
     */
    fun setNotificationsEnabled(enabled: Boolean) {
        if (_uiState.value.pendingPermissionRequest != null && enabled) return
        if (!enabled) {
            _uiState.update {
                it.copy(
                    notificationsEnabled = false,
                    pendingPermissionRequest = if (_uiState.value.pendingPermissionRequest ==
                        TrackingPermissionRequest.NOTIFICATIONS
                    ) {
                        null
                    } else {
                        _uiState.value.pendingPermissionRequest
                    }
                )
            }
            updateTrackingPreferences { trackingSettings.setNotificationsEnabled(false) }
            return
        }
        if (notificationsPermissionGranted()) {
            enableNotifications()
        } else {
            _uiState.update {
                it.copy(
                    pendingPermissionRequest = TrackingPermissionRequest.NOTIFICATIONS
                )
            }
        }
    }

    /**
     * Issue #1029: the capture-policy escape hatch. On (the default) only
     * interactions whose number resolves to a contact are staged; off restores
     * the old "every device row" behavior.
     */
    fun setIncludeUnknownNumbers(enabled: Boolean) {
        _uiState.update { it.copy(includeUnknownNumbers = enabled) }
        viewModelScope.launch { trackingSettings.setIncludeUnknownNumbers(enabled) }
    }

    // --- Issue #722: the opt-in local app lock ---

    /**
     * Toggle the "require biometric / device PIN to open the app" preference.
     * The toggle itself is disabled (never shown interactively) when the
     * device cannot satisfy the gate, so the guard below is defensive only.
     * Enabling never locks the current session — it applies to the next cold
     * start or the next time the app is backgrounded past the grace period.
     */
    fun setRequireLocalAuth(enabled: Boolean) {
        if (enabled && !_uiState.value.localAuthSupported) return
        _uiState.update { it.copy(requireLocalAuth = enabled) }
        viewModelScope.launch { localAuthSettings.setRequireLocalAuth(enabled) }
    }

    /**
     * Issue #1759: the single App lock control. Switching it on also enrolls this device for
     * biometric sign-in when [offerBiometricSignIn] (the server supports device grants) and the
     * device is not enrolled yet, so there is no separate "Set up biometric sign-in" button.
     * Enrolling from Settings re-authenticates first ([requestBiometricReauth]): the password,
     * plus a second-factor proof when the account has one — the server refuses the grant without it.
     * Switching it off removes an existing enrollment: biometric sign-in is a part of the lock,
     * and a grant left behind with the lock off would be a passwordless credential with nothing in
     * front of it. So the grant is revoked FIRST and the lock only turns off once the server has
     * revoked it ([performAppLockOff]); a failed revoke (offline, server error) leaves the lock on
     * and says why, rather than leaving a live grant behind an open app.
     */
    fun setAppLock(enabled: Boolean, offerBiometricSignIn: Boolean) {
        if (enabled && !_uiState.value.localAuthSupported) return
        val enrolled =
            _uiState.value.biometricEnrollmentStatus == BiometricEnrollmentStatus.ENROLLED
        when {
            enabled -> {
                setRequireLocalAuth(true)
                if (offerBiometricSignIn && !enrolled) requestBiometricReauth()
            }

            enrolled -> viewModelScope.launch { performAppLockOff() }

            else -> setRequireLocalAuth(false)
        }
    }

    /**
     * Turn the app lock off for an enrolled install: revoke the grant, then clear the lock. Factored
     * out of [setAppLock] so the ordering is testable without a launched coroutine.
     */
    internal suspend fun performAppLockOff() {
        if (performBiometricRemove()) setRequireLocalAuth(false)
    }

    /** Issue #1741: opt in/out of FLAG_SECURE; MainActivity observes the stored value live. */
    fun setBlockScreenshots(enabled: Boolean) {
        _uiState.update { it.copy(blockScreenshots = enabled) }
        viewModelScope.launch { localAuthSettings.setBlockScreenshots(enabled) }
    }

    /** Change how long the app may sit in the background before re-locking. */
    fun setAutoLockDelay(delay: AutoLockDelay) {
        if (!_uiState.value.requireLocalAuth) return
        _uiState.update { it.copy(autoLockDelay = delay) }
        viewModelScope.launch { localAuthSettings.setAutoLockDelay(delay) }
    }

    // --- Issue #722: fully biometric login (device-grant enrollment) ---

    /**
     * Open the "Confirm it's you" dialog. It asks for a second-factor proof when the authenticator
     * app is on or the account has a passkey (issue #4378: the two-factor status reports only the
     * former). If either cannot be read the code field is shown, since the server asks for a proof
     * whenever any factor is enrolled. A 404 for the passkey list is an answer, not a failure: a
     * server from before passkeys has none.
     */
    private fun requestBiometricReauth() {
        viewModelScope.launch {
            val status = authRepository.getTwoFactorStatus().getOrNull()
            val passkeys = passkeyRepository.listPasskeys()
            val hasPasskey = passkeys.getOrNull()?.isNotEmpty() == true
            val passkeysUnknown = passkeys.exceptionOrNull()
                ?.toApiError()?.let { !it.isNotFound() } == true
            val prompt = BiometricReauthPrompt(
                needsCode = status == null || status.enabled || hasPasskey || passkeysUnknown,
                hasPasskey = hasPasskey && passkeyAvailability.isAvailable(),
                authenticatorApp = status?.enabled ?: true
            )
            _uiState.update { it.copy(biometricReauth = prompt) }
        }
    }

    /** Submit the dialog: enroll with the password (and the code, when the account needs one). */
    fun submitBiometricReauth(password: String, code: String) {
        viewModelScope.launch { performBiometricReauth(password, code) }
    }

    internal suspend fun performBiometricReauth(password: String, code: String) {
        val prompt = startBiometricReauth() ?: return
        val proof = code.trim().takeIf { prompt.needsCode && it.isNotEmpty() }
            ?.let { SecondFactorProof.Code(it) }
        enrollBiometric(prompt, DeviceGrantReauth(password, proof))
    }

    /**
     * The same, proving the second factor with one of the account's passkeys: the platform prompt
     * opens on [context], and only an approved prompt enrolls.
     */
    fun submitBiometricReauthWithPasskey(context: Context, password: String) {
        if (_uiState.value.biometricReauth?.hasPasskey != true) return
        val prompt = startBiometricReauth() ?: return
        viewModelScope.launch {
            when (val outcome = provePasskey(passkeyRepository, passkeyClient, context)) {
                is PasskeyProofOutcome.Proven ->
                    enrollBiometric(prompt, DeviceGrantReauth(password, outcome.proof))

                PasskeyProofOutcome.Cancelled -> showBiometricReauth(prompt)

                is PasskeyProofOutcome.Refused ->
                    showBiometricReauth(prompt.copy(error = outcome.error))

                is PasskeyProofOutcome.Failed ->
                    showBiometricReauth(prompt.copy(errorRes = outcome.messageRes))
            }
        }
    }

    /** Marks the dialog busy and clears its last error; null when nothing may be submitted. */
    private fun startBiometricReauth(): BiometricReauthPrompt? {
        val current = _uiState.value.biometricReauth ?: return null
        if (_uiState.value.isBiometricBusy) return null
        val prompt = current.copy(errorRes = null, error = null)
        _uiState.update { it.copy(isBiometricBusy = true, biometricReauth = prompt) }
        return prompt
    }

    private fun showBiometricReauth(prompt: BiometricReauthPrompt?) {
        _uiState.update { it.copy(isBiometricBusy = false, biometricReauth = prompt) }
    }

    private suspend fun enrollBiometric(prompt: BiometricReauthPrompt, reauth: DeviceGrantReauth) {
        deviceGrantManager.enroll(deviceLabel(), reauth).fold(
            onSuccess = { showBiometricReauth(null) },
            onFailure = { error ->
                // A lost answer says nothing about the password, and may have enrolled.
                val message = if ((error as? ApiError)?.mayHaveBeenApplied() == true) {
                    R.string.biometric_enroll_lost
                } else {
                    R.string.biometric_reauth_error
                }
                showBiometricReauth(prompt.copy(errorRes = message))
            }
        )
    }

    /** Close the dialog without enrolling: the lock stays on, with no sign-in grant. */
    fun cancelBiometricReauth() {
        _uiState.update { it.copy(biometricReauth = null) }
    }

    /** Revoke this device's grant and clear the local copy (status drops to OPTED_OUT). */
    fun removeBiometricSignIn() {
        viewModelScope.launch { performBiometricRemove() }
    }

    /**
     * Remove-and-finish, factored out of [removeBiometricSignIn] so the
     * deterministic state transitions are testable without a launched
     * coroutine.
     */
    internal suspend fun performBiometricRemove(): Boolean {
        if (_uiState.value.isBiometricBusy) return false
        _uiState.update { it.copy(isBiometricBusy = true, biometricErrorRes = null) }
        return deviceGrantManager.removeEnrollment().fold(
            onSuccess = {
                _uiState.update { it.copy(isBiometricBusy = false) }
                true
            },
            onFailure = {
                _uiState.update {
                    it.copy(
                        isBiometricBusy = false,
                        biometricErrorRes = R.string.biometric_remove_error
                    )
                }
                false
            }
        )
    }

    private fun deviceLabel(): String = (Build.MODEL ?: "").ifBlank { "Android" }

    /**
     * The OS permission dialog for [request] closed. The grant is re-read
     * from the real permission state (the most reliable source — the result
     * map and the checker can diverge on partial grants). Granted → enable
     * (persist flag, start capture, kick the immediate catch-up). Denied →
     * leave the flag false and raise the rationale dialog, or the
     * permanent-denial "open system settings" dialog when [permanentlyDenied]
     * (the user checked "don't ask again", so the OS will not show the dialog
     * again).
     */
    fun onPermissionRequestResult(request: TrackingPermissionRequest, permanentlyDenied: Boolean) {
        // A disable issued while the (modal) system dialog was up cleared the
        // pending request; the OS still delivers the outcome, but the cancel
        // wins — only a request we are still waiting on is acted on.
        if (_uiState.value.pendingPermissionRequest != request) return
        _uiState.update { it.copy(pendingPermissionRequest = null) }
        val granted = when (request) {
            TrackingPermissionRequest.CALL_TRACKING -> callPermissionsGranted()
            TrackingPermissionRequest.SMS_TRACKING -> smsPermissionsGranted()
            TrackingPermissionRequest.NOTIFICATIONS -> notificationsPermissionGranted()
        }
        if (granted) {
            when (request) {
                TrackingPermissionRequest.CALL_TRACKING -> enableCallTracking()
                TrackingPermissionRequest.SMS_TRACKING -> enableSmsTracking()
                TrackingPermissionRequest.NOTIFICATIONS -> enableNotifications()
            }
        } else {
            _uiState.update {
                it.copy(
                    permissionDialog = if (permanentlyDenied) {
                        TrackingPermissionDialog.AppSettings(request)
                    } else {
                        TrackingPermissionDialog.Rationale(request)
                    }
                )
            }
        }
    }

    /** "Not now" (or the system back button) on a tracking-permission dialog. */
    fun onPermissionDialogDismiss() {
        _uiState.update { it.copy(permissionDialog = null) }
    }

    /** "Try again" on a rationale dialog — re-request the same permission set. */
    fun onPermissionDialogRetry() {
        val request =
            (_uiState.value.permissionDialog as? TrackingPermissionDialog.Rationale)?.request
                ?: return
        _uiState.update {
            it.copy(permissionDialog = null, pendingPermissionRequest = request)
        }
    }

    private fun callPermissionsGranted(): Boolean =
        TrackingPermissions.CALL_TRACKING.all { permissionChecker.isGranted(it) }

    private fun smsPermissionsGranted(): Boolean =
        TrackingPermissions.SMS_TRACKING.all { permissionChecker.isGranted(it) }

    private fun notificationsPermissionGranted(): Boolean =
        TrackingPermissions.NOTIFICATIONS.all { permissionChecker.isGranted(it) }

    private fun enableNotifications() {
        _uiState.update { it.copy(notificationsEnabled = true) }
        updateTrackingPreferences {
            trackingSettings.setNotificationsEnabled(true)
            // A reconcile queued ahead of this write may have published the old value.
            _uiState.update { it.copy(notificationsEnabled = true) }
        }
    }

    private fun enableCallTracking() {
        _uiState.update { it.copy(callTrackingEnabled = true) }
        updateTrackingPreferences {
            trackingSettings.setCallTrackingEnabled(true)
            _uiState.update { it.copy(callTrackingEnabled = true) }
            startCallDetectionService()
            // Issue #721 scope #5: don't wait for the periodic cadence or the
            // next call — stage recent call-log history right after the grant.
            catchUpScheduler.enqueueCallLogCatchUp()
        }
    }

    private fun enableSmsTracking() {
        _uiState.update { it.copy(smsTrackingEnabled = true) }
        updateTrackingPreferences {
            trackingSettings.setSmsTrackingEnabled(true)
            _uiState.update { it.copy(smsTrackingEnabled = true) }
            // Issue #721 scope #5: stage recent outgoing texts right after the grant.
            catchUpScheduler.enqueueSmsBackfill()
        }
    }

    // --- M25: profile & channels ---

    /**
     * Persist the language locally first and request a locale change, then
     * best-effort sync it to the server when the server does not know it yet.
     * The activity recreates on [SettingsEvent.LocaleChanged] so the `values-XX`
     * resources resolve in the new language without a restart. Issue #3945: the
     * display language is a device setting, so an older server rejecting the
     * value, an offline server, or leaving the screen must never lose or delay
     * the local choice; the server copy only controls server-written text such
     * as emails.
     */
    fun updateLanguage(language: String) {
        // #2937: "System default" clears the in-app override and the OS per-app locale; it has
        // no server-side counterpart, so the server language is left as it is.
        if (language == LANGUAGE_SYSTEM) {
            viewModelScope.launch {
                appSettings.setLanguageOverride(null)
                AppLocale.applyToSystem(appContext, null)
                _events.value = SettingsEvent.LocaleChanged
            }
            return
        }
        val serverKnows = language == _uiState.value.session.language
        val deviceUses = language == AppLocale.languageTag
        // Issue #1921: re-selecting the current language still reconciles the OS
        // per-app locale, which the user may have changed from system Settings
        // to a different value. applyToSystem is a no-op when they already match.
        // Issue #3945: check the device tag too — after a rejected change the
        // server still says "en" while the app shows Dutch, so switching back to
        // English must not take this early return.
        if (serverKnows && deviceUses) {
            AppLocale.applyToSystem(appContext, language)
            return
        }
        viewModelScope.launch {
            // Apply locally first so the choice is immediate and survives an
            // unreachable server or the ViewModel being cleared mid-sync.
            appSettings.setLanguageOverride(language)
            // The OS picker (API 33+) is kept in step with the in-app choice.
            AppLocale.applyToSystem(appContext, language)
            _events.value = SettingsEvent.LocaleChanged
            languageSync.withLock {
                // Serialize syncs and re-check: a newer choice may have
                // superseded this one while an earlier PATCH was in flight.
                // Best-effort: an older server 400s and an offline one fails,
                // but the local display language already stands.
                val superseded = AppLocale.languageTag != language
                val known = authRepository.observeSession().first().language
                if (!superseded && language != known) {
                    authRepository.updateLanguage(language)
                }
            }
        }
    }

    /** Persist the date-format preference server-side; SessionState re-emits so screens update live. */
    fun updateDateFormat(dateFormat: String) {
        val current = _uiState.value.session.dateFormat
        if (dateFormat == current) return
        viewModelScope.launch {
            authRepository.updateDateFormat(dateFormat)
        }
    }

    /** Like [updateDateFormat]: the session, and so the screens, change only once saved. */
    fun updateTimeFormat(timeFormat: String) {
        val current = _uiState.value.session.timeFormat
        if (timeFormat == current) return
        viewModelScope.launch {
            authRepository.updateTimeFormat(timeFormat)
        }
    }

    fun setThemePreference(preference: String) {
        viewModelScope.launch {
            appSettings.setThemePreference(preference)
        }
    }

    /** Picks the colour theme (assets/themes/<id>.json); independent of light/dark. */
    fun setThemeId(themeId: String) {
        viewModelScope.launch {
            appSettings.setThemeId(themeId)
        }
    }

    /**
     * Change the password. [newPassword] must equal [confirmPassword]; the
     * mismatch is a UI validation error, never sent to the server. On success
     * the server invalidates every JWT, so the session is cleared and
     * [SettingsEvent.PasswordChanged] asks the user to sign in again. Passwords
     * never live in [SettingsUiState].
     */
    fun changePassword(currentPassword: String, newPassword: String, confirmPassword: String) {
        if (_uiState.value.isChangingPassword) return
        if (newPassword != confirmPassword) {
            _uiState.update {
                it.copy(
                    passwordErrorRes = R.string.settings_password_mismatch,
                    passwordError = null
                )
            }
            return
        }
        _uiState.update {
            it.copy(
                isChangingPassword = true,
                passwordErrorRes = null,
                passwordError = null
            )
        }
        viewModelScope.launch {
            authRepository.changePassword(currentPassword, newPassword)
                .onSuccess {
                    _uiState.update { it.copy(isChangingPassword = false) }
                    // Every JWT was invalidated server-side; the web re-issues a
                    // cookie, a bearer-token client cannot. Force a clean re-login.
                    // ADR 0052: this is not a sign-out, so unsent data stays.
                    authRepository.endSessionKeepingUnsent()
                    _events.value = SettingsEvent.PasswordChanged
                }
                .onFailure { error ->
                    _uiState.update {
                        it.copy(isChangingPassword = false, passwordError = error.toApiError())
                    }
                }
        }
    }

    private fun startCallDetectionService() {
        // minSdk is 26, so startForegroundService is always the correct path
        // (the pre-O branch could never be taken — M5 §7 cleanup).
        appContext.startForegroundService(
            Intent(
                appContext,
                com.mycorrhizal.crm.feature.tracking.CallDetectionService::class.java
            )
        )
    }

    private fun stopCallDetectionService() {
        appContext.stopService(
            Intent(
                appContext,
                com.mycorrhizal.crm.feature.tracking.CallDetectionService::class.java
            )
        )
    }

    /** ADR 0052: the sign-out confirmation, or null. */
    val dataLoss: StateFlow<DataLossPrompt?> = dataLossGate.prompt

    /** The Sign out row: always asks first, listing anything that signing out would delete. */
    fun logout() {
        if (_uiState.value.isLoggingOut) return
        viewModelScope.launch {
            dataLossGate.request(confirmWhenClean = true) {
                _uiState.update { it.copy(isLoggingOut = true) }
                authRepository.logout()
                _events.value = SettingsEvent.LoggedOut
            }
        }
    }

    fun onDataLoss(choice: DataLossChoice) {
        viewModelScope.launch { dataLossGate.answer(choice) }
    }

    /** Clear the one-shot event so the screen's LaunchedEffect doesn't re-fire it. */
    fun onEventShown() {
        _events.value = null
    }
}

/**
 * The open "Confirm it's you" dialog for enabling biometric sign-in from Settings. [needsCode]
 * adds the code field, which takes a recovery code only when [authenticatorApp] is false;
 * [hasPasskey] also offers a passkey. [errorRes] is the last rejection, [error] the server's
 * refusal to start the passkey prompt.
 */
data class BiometricReauthPrompt(
    val needsCode: Boolean,
    @StringRes val errorRes: Int? = null,
    val hasPasskey: Boolean = false,
    val authenticatorApp: Boolean = true,
    val error: ApiError? = null
)
