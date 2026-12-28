package com.mycorrhizal.crm.feature.settings

import android.content.Context
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.data.passkey.PasskeyAvailability
import com.mycorrhizal.crm.data.passkey.PasskeyCredentialClient
import com.mycorrhizal.crm.data.session.DataLossGate
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.DataLossChoice
import com.mycorrhizal.crm.domain.repository.DataLossPrompt
import com.mycorrhizal.crm.domain.repository.OidcReauthProof
import com.mycorrhizal.crm.domain.repository.OidcReauthRepository
import com.mycorrhizal.crm.domain.repository.OidcReauthStatus
import com.mycorrhizal.crm.domain.repository.PasskeyRepository
import com.mycorrhizal.crm.domain.repository.SecondFactorProof
import com.mycorrhizal.crm.model.network.UserDirectoryEntry
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.toApiError
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A localised message for the fresh OIDC re-authentication step (#4028/#4051). */
enum class ReauthNotice {
    /** The provider sign-in or its state binding failed. */
    Failed,

    /** The stored proof expired or was refused (400 `oidc_reauth_proof`). */
    Expired
}

/**
 * Issue #3898 (plus #4028/#4051 for password-less accounts): Settings >
 * Account > Delete account (web parity: `DeleteAccountSettings.tsx`,
 * ADR 0020). Secrets ([password], [code], a passkey assertion, the OIDC re-authentication proof and
 * verifier) are method/private members only and never enter the state;
 * [codeResetKey] increments when an answer consumed, or may have consumed, the
 * code so the screen clears its field.
 */
data class DeleteAccountUiState(
    val isLoading: Boolean = true,
    /** A second factor is enrolled (authenticator app or passkey), so a proof is needed. */
    val needsCode: Boolean = false,
    val candidates: List<UserDirectoryEntry> = emptyList(),
    val newAdmin: Long? = null,
    val isDeleting: Boolean = false,
    val error: ApiError? = null,
    /** The two-factor status read failed; Retry calls [DeleteAccountViewModel.loadStatus]. */
    val statusFailed: Boolean = false,
    val codeResetKey: Int = 0,
    /** A promotion answer used up the last authenticator code, so the field says why it is empty. */
    val codeUsed: Boolean = false,
    /** The app moved to another server profile, so this confirmation is for someone else. */
    val accountChanged: Boolean = false,
    /** True when GET /users/me says this account has no password (OIDC-created). */
    val passwordless: Boolean = false,
    /** Name of the linked provider for the "Sign in again with …" copy (defaults to SSO). */
    val providerName: String = "SSO",
    /** Waiting for the provider browser round trip. */
    val reauthAwaiting: Boolean = false,
    /** A fresh re-authentication proof is held for this session; Delete may be sent. */
    val reauthConfirmed: Boolean = false,
    /** The last re-authentication failure to show, if any. */
    val reauthNotice: ReauthNotice? = null,
    /** One-shot provider URL for the screen to open in the browser. */
    val reauthUrl: String? = null,
    /** The authenticator app is on; without it the field takes a recovery code. */
    val authenticatorApp: Boolean = false,
    /** The account has a passkey and this device and server can use it. */
    val canProveWithPasskey: Boolean = false,
    /** The passkey prompt, or the request for its options, is in progress. */
    val proving: Boolean = false,
    /** Why the passkey could not be used. */
    @StringRes val errorRes: Int? = null
)

@HiltViewModel
class DeleteAccountViewModel @Inject constructor(
    private val authRepository: AuthRepository,
    private val sessionManager: SessionManager,
    private val oidcReauth: OidcReauthRepository,
    private val dataLossGate: DataLossGate,
    private val passkeyRepository: PasskeyRepository,
    private val passkeyClient: PasskeyCredentialClient,
    private val passkeyAvailability: PasskeyAvailability
) : ViewModel() {

    private val _uiState = MutableStateFlow(DeleteAccountUiState())
    val uiState: StateFlow<DeleteAccountUiState> = _uiState.asStateFlow()

    private val _events = MutableStateFlow<SettingsEvent?>(null)
    val events: StateFlow<SettingsEvent?> = _events

    private var loading = false
    private var deleting = false
    private var deleted = false
    private var statusReady = false
    private var startingReauth = false

    /** The secret proof+verifier for DELETE /account; never copied into [_uiState]. */
    private var reauthProof: OidcReauthProof? = null

    init {
        viewModelScope.launch {
            var previousProfileId: String? = null
            var first = true
            sessionManager.observeActiveProfile()
                .map { it?.id }
                .distinctUntilChanged()
                .collect { profileId ->
                    if (first) {
                        first = false
                        previousProfileId = profileId
                        return@collect
                    }
                    if (profileId != previousProfileId) {
                        val old = previousProfileId
                        previousProfileId = profileId
                        reauthProof = null
                        dataLossGate.cancel()
                        if (old != null) oidcReauth.clear(old)
                        _uiState.value = DeleteAccountUiState(
                            isLoading = false,
                            accountChanged = true
                        )
                    }
                }
        }
        viewModelScope.launch {
            oidcReauth.refresh()
            oidcReauth.status.collect { status ->
                if (_uiState.value.accountChanged) return@collect
                when (status) {
                    OidcReauthStatus.Confirmed -> {
                        val proof = oidcReauth.proof()
                        reauthProof = proof
                        _uiState.update {
                            it.copy(
                                reauthConfirmed = proof != null,
                                reauthAwaiting = false,
                                reauthNotice = null
                            )
                        }
                    }

                    OidcReauthStatus.Awaiting -> {
                        reauthProof = null
                        _uiState.update {
                            it.copy(
                                reauthConfirmed = false,
                                reauthAwaiting = true,
                                reauthNotice = null
                            )
                        }
                    }

                    OidcReauthStatus.Failed -> {
                        reauthProof = null
                        _uiState.update {
                            it.copy(
                                reauthConfirmed = false,
                                reauthAwaiting = false,
                                reauthNotice = ReauthNotice.Failed
                            )
                        }
                    }

                    OidcReauthStatus.Idle -> {
                        reauthProof = null
                        _uiState.update {
                            it.copy(reauthConfirmed = false, reauthAwaiting = false)
                        }
                    }
                }
            }
        }
        loadStatus()
    }

    /** Reads whether the account needs an authenticator code before any delete can be sent. */
    fun loadStatus() {
        if (loading || deleting || deleted || _uiState.value.accountChanged) return
        loading = true
        statusReady = false
        _uiState.update {
            it.copy(isLoading = true, statusFailed = false, error = null)
        }
        viewModelScope.launch {
            try {
                readStatus()
            } finally {
                loading = false
            }
        }
    }

    private suspend fun readStatus() {
        val status = authRepository.getTwoFactorStatus().getOrElse { return onStatusFailed(it) }
        if (_uiState.value.accountChanged) return
        // The status reports only the authenticator app; passkeys are listed separately (#4377).
        val hasPasskey = passkeyRepository.listPasskeys().fold(
            onSuccess = { it.isNotEmpty() },
            onFailure = { failure ->
                // A server from before passkeys has no such list, and no passkeys.
                if (!failure.toApiError().isNotFound()) return onStatusFailed(failure)
                false
            }
        )
        if (_uiState.value.accountChanged) return
        val canProveWithPasskey = hasPasskey && passkeyAvailability.isAvailable()
        val user = authRepository.fetchCurrentUser().getOrNull()
        if (_uiState.value.accountChanged) return
        val passwordless = user?.hasPassword == false
        val providerName = if (passwordless) {
            authRepository.getAuthConfig().getOrNull()
                ?.providerName?.trim()?.takeIf { it.isNotEmpty() } ?: "SSO"
        } else {
            "SSO"
        }
        if (_uiState.value.accountChanged) return
        statusReady = true
        _uiState.update {
            it.copy(
                isLoading = false,
                needsCode = status.enabled || hasPasskey,
                authenticatorApp = status.enabled,
                canProveWithPasskey = canProveWithPasskey,
                passwordless = passwordless,
                providerName = providerName,
                statusFailed = false,
                error = null
            )
        }
    }

    private fun onStatusFailed(failure: Throwable) {
        if (_uiState.value.accountChanged) return
        statusReady = false
        _uiState.update {
            it.copy(isLoading = false, statusFailed = true, error = failure.toApiError())
        }
    }

    /** Starts the fresh OIDC re-authentication; the returned URL is opened by the screen. */
    fun startReauth() {
        val current = _uiState.value
        if (current.isDeleting || current.isLoading || current.statusFailed ||
            current.accountChanged || current.reauthAwaiting || startingReauth
        ) {
            return
        }
        startingReauth = true
        _uiState.update { it.copy(error = null, reauthNotice = null, reauthUrl = null) }
        viewModelScope.launch {
            try {
                val profileId = sessionManager.activeProfileId()
                oidcReauth.start().fold(
                    onSuccess = { url ->
                        if (_uiState.value.accountChanged) {
                            oidcReauth.clear(profileId)
                        } else {
                            _uiState.update { it.copy(reauthUrl = url) }
                        }
                    },
                    onFailure = { failure ->
                        if (!_uiState.value.accountChanged) {
                            _uiState.update { it.copy(error = failure.toApiError()) }
                        }
                    }
                )
            } finally {
                startingReauth = false
            }
        }
    }

    /** The screen opened (or tried to open) [DeleteAccountUiState.reauthUrl]. */
    fun onReauthUrlShown() {
        _uiState.update { it.copy(reauthUrl = null) }
    }

    /**
     * Sends the deletion after local validation, proving the second factor with [code] when one
     * is needed. Nothing is cleared on failure; on success the
     * session is cleared through [SessionManager.clearDeletedAccountSession] before the one-shot LoggedOut event.
     * Once sent, the request and the log-out finish even if this ViewModel is cleared: the server
     * deletes the account either way, and its data must not stay on the phone.
     */
    fun delete(password: String, code: String) {
        if (!canSubmit(password)) return
        val needsCode = _uiState.value.needsCode
        if (needsCode && code.trim().isEmpty()) return
        submit(password, if (needsCode) SecondFactorProof.Code(code.trim()) else null)
    }

    /**
     * The same, proving the second factor with one of the account's passkeys: the platform
     * prompt opens on [context], and only an approved prompt sends anything.
     */
    fun deleteWithPasskey(context: Context, password: String) {
        if (!canSubmit(password) || !_uiState.value.canProveWithPasskey) return
        _uiState.update { it.copy(proving = true, error = null, errorRes = null) }
        viewModelScope.launch {
            val outcome = provePasskey(passkeyRepository, passkeyClient, context)
            if (_uiState.value.accountChanged) return@launch
            _uiState.update { it.copy(proving = false) }
            when (outcome) {
                is PasskeyProofOutcome.Proven -> submit(password, outcome.proof)

                PasskeyProofOutcome.Cancelled -> Unit

                is PasskeyProofOutcome.Refused ->
                    _uiState.update { it.copy(error = outcome.error) }

                is PasskeyProofOutcome.Failed ->
                    _uiState.update { it.copy(errorRes = outcome.messageRes) }
            }
        }
    }

    /** Everything a deletion needs apart from the second-factor proof. */
    private fun canSubmit(password: String): Boolean {
        val current = _uiState.value
        if (deleting || deleted || !statusReady) return false
        if (current.isLoading || current.proving || current.accountChanged) return false
        val identified = if (current.passwordless) reauthProof != null else password.isNotEmpty()
        return identified && (current.candidates.isEmpty() || current.newAdmin != null)
    }

    private fun submit(password: String, secondFactor: SecondFactorProof?) {
        if (!canSubmit(password)) return
        val current = _uiState.value
        val promoteUserId = current.newAdmin.takeIf { current.candidates.isNotEmpty() }
        val proof = if (current.passwordless) reauthProof else null
        val currentPassword = if (current.passwordless) null else password

        // ADR 0052: asked before the request, which cannot be undone once sent.
        viewModelScope.launch {
            dataLossGate.request {
                send(currentPassword, secondFactor, promoteUserId, proof)
            }
        }
    }

    /** ADR 0052: the confirmation before deleting would also delete unsent data, or null. */
    val dataLoss: StateFlow<DataLossPrompt?> = dataLossGate.prompt

    fun onDataLoss(choice: DataLossChoice) {
        viewModelScope.launch { dataLossGate.answer(choice) }
    }

    private suspend fun send(
        currentPassword: String?,
        secondFactor: SecondFactorProof?,
        promoteUserId: Long?,
        proof: OidcReauthProof?
    ) {
        if (deleting || deleted || _uiState.value.accountChanged) return
        deleting = true
        _uiState.update { it.copy(isDeleting = true, error = null, errorRes = null) }
        withContext(NonCancellable) {
            try {
                val profileId = sessionManager.activeProfileId()
                val result = authRepository.deleteAccount(
                    currentPassword = currentPassword,
                    proof = secondFactor,
                    promoteUserId = promoteUserId,
                    oidcReauthProof = proof?.proof,
                    oidcReauthCodeVerifier = proof?.codeVerifier
                )
                val failure = result.exceptionOrNull()
                if (failure == null) {
                    deleted = true
                    reauthProof = null
                    oidcReauth.clear(profileId)
                    // After a switch, logging out would end the other server's session.
                    if (sessionManager.clearDeletedAccountSession(profileId)) {
                        _events.value = SettingsEvent.LoggedOut
                    }
                } else {
                    onDeleteFailed(failure.toApiError(), secondFactor is SecondFactorProof.Code)
                }
            } finally {
                deleting = false
                if (_uiState.value.isDeleting) {
                    _uiState.update { it.copy(isDeleting = false) }
                }
            }
        }
    }

    private suspend fun onDeleteFailed(error: ApiError, sentCode: Boolean) {
        if (_uiState.value.accountChanged) return
        if (error is ApiError.AccountDeletionRequiresPromotion) {
            _uiState.update {
                it.copy(
                    candidates = error.candidates,
                    newAdmin = it.newAdmin?.takeIf { id ->
                        error.candidates.any { candidate -> candidate.id == id }
                    },
                    error = null,
                    isDeleting = false,
                    // The 409 consumed the one-time code; ask for the next one.
                    codeResetKey = it.codeResetKey + 1,
                    codeUsed = sentCode
                )
            }
            return
        }
        if (error.isOidcReauthProofMissing()) {
            reauthProof = null
            oidcReauth.invalidateProof()
            _uiState.update {
                it.copy(
                    passwordless = true,
                    reauthConfirmed = false,
                    reauthAwaiting = false,
                    reauthNotice = ReauthNotice.Expired,
                    error = null,
                    isDeleting = false
                )
            }
            return
        }
        // A 5xx or a lost answer may come after the server used the code up.
        val codeMayBeUsed = error is ApiError.Server ||
            error is ApiError.Timeout ||
            error is ApiError.Network
        _uiState.update {
            it.copy(
                error = error,
                isDeleting = false,
                codeResetKey = it.codeResetKey + if (codeMayBeUsed) 1 else 0
            )
        }
    }

    /** Selects who becomes admin when the account is the only admin; sends nothing by itself. */
    fun chooseNewAdmin(id: Long) {
        val current = _uiState.value
        if (current.candidates.none { it.id == id }) return
        _uiState.update { it.copy(newAdmin = id) }
    }

    /** Clear the one-shot event so the screen's LaunchedEffect doesn't re-fire it. */
    fun onEventShown() {
        _events.value = null
    }
}

private fun ApiError.isNotFound(): Boolean = this is ApiError.Client && code == 404

/** A 400 whose `details.field` is `oidc_reauth_proof`: the proof expired or never matched. */
private fun ApiError.isOidcReauthProofMissing(): Boolean = this is ApiError.Client &&
    code == 400 &&
    details?.get("field") == "oidc_reauth_proof"
