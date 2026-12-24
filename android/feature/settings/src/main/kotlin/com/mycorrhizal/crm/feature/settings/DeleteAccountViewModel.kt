package com.mycorrhizal.crm.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.repository.AuthRepository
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
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Issue #3898: Settings > Account > Delete account (web parity: `DeleteAccountSettings.tsx`,
 * ADR 0020). Secrets ([password], [code]) are method arguments only and never enter the state;
 * [codeResetKey] increments when an answer consumed, or may have consumed, the code so the screen
 * clears its field.
 */
data class DeleteAccountUiState(
    val isLoading: Boolean = true,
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
    val accountChanged: Boolean = false
)

@HiltViewModel
class DeleteAccountViewModel @Inject constructor(
    private val authRepository: AuthRepository,
    private val sessionManager: SessionManager
) : ViewModel() {

    private val _uiState = MutableStateFlow(DeleteAccountUiState())
    val uiState: StateFlow<DeleteAccountUiState> = _uiState.asStateFlow()

    private val _events = MutableStateFlow<SettingsEvent?>(null)
    val events: StateFlow<SettingsEvent?> = _events

    private var loading = false
    private var deleting = false
    private var deleted = false
    private var statusReady = false

    init {
        viewModelScope.launch {
            sessionManager.observeActiveProfile()
                .map { it?.id }
                .distinctUntilChanged()
                .drop(1)
                // Drawer navigation saves this screen, so it can come back after a switch.
                .collect {
                    _uiState.value = DeleteAccountUiState(isLoading = false, accountChanged = true)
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
                val result = authRepository.getTwoFactorStatus()
                if (_uiState.value.accountChanged) return@launch
                result.fold(
                    onSuccess = { status ->
                        statusReady = true
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                needsCode = status.enabled,
                                statusFailed = false,
                                error = null
                            )
                        }
                    },
                    onFailure = { failure ->
                        statusReady = false
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                statusFailed = true,
                                error = failure.toApiError()
                            )
                        }
                    }
                )
            } finally {
                loading = false
            }
        }
    }

    /**
     * Sends the deletion after local validation. Nothing is cleared on failure; on success the
     * session is cleared through [AuthRepository.logout] before the one-shot LoggedOut event.
     * Once sent, the request and the log-out finish even if this ViewModel is cleared: the server
     * deletes the account either way, and its data must not stay on the phone.
     */
    fun delete(password: String, code: String) {
        val current = _uiState.value
        if (deleting || deleted || current.isLoading || !statusReady) return
        if (current.accountChanged) return
        if (password.isEmpty()) return
        if (current.needsCode && code.trim().isEmpty()) return
        if (current.candidates.isNotEmpty() && current.newAdmin == null) return

        deleting = true
        _uiState.update { it.copy(isDeleting = true, error = null) }
        val totpCode = code.trim().takeIf { current.needsCode }
        val promoteUserId = current.newAdmin.takeIf { current.candidates.isNotEmpty() }

        viewModelScope.launch {
            withContext(NonCancellable) {
                try {
                    val profileId = sessionManager.activeProfileId()
                    authRepository.deleteAccount(password, totpCode, promoteUserId).fold(
                        onSuccess = {
                            deleted = true
                            // After a switch, logging out would end the other server's session.
                            if (sessionManager.activeProfileId() == profileId) {
                                authRepository.logout()
                                _events.value = SettingsEvent.LoggedOut
                            }
                        },
                        onFailure = { onDeleteFailed(it.toApiError()) }
                    )
                } finally {
                    deleting = false
                    if (_uiState.value.isDeleting) {
                        _uiState.update { it.copy(isDeleting = false) }
                    }
                }
            }
        }
    }

    private fun onDeleteFailed(error: ApiError) {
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
                    codeUsed = it.needsCode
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
