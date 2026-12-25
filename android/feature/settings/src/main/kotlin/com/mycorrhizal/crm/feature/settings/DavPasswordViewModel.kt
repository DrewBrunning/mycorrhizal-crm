package com.mycorrhizal.crm.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.PasskeyRepository
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.toApiError
import com.mycorrhizal.crm.ui.R
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Issue #3895: the CardDAV/CalDAV account-password policy in Settings > Account's Security
 * section, directly above API tokens (web parity: `DAVPasswordSettings.tsx`). [checked] is what
 * the switch shows; with an authenticator app or a passkey enrolled the switch is off and locked,
 * and an API-token sign-in (which the credential routes refuse with 403
 * `auth_interactive_session_required`) hides the row instead of showing an error.
 */
data class DavPasswordUiState(
    val checked: Boolean = false,
    val hasSecondFactor: Boolean = false,
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    val error: ApiError? = null,
    val messageRes: Int? = null,
    val isAvailable: Boolean = true,
    val hasLoaded: Boolean = false
) {
    /** Readable or saveable only once a read succeeded; a failed read leaves the value unknown. */
    val canToggle: Boolean
        get() = isAvailable && hasLoaded && !isLoading && !isSaving && !hasSecondFactor
}

@HiltViewModel
class DavPasswordViewModel @Inject constructor(
    private val authRepository: AuthRepository,
    private val passkeyRepository: PasskeyRepository,
    private val sessionManager: SessionManager
) : ViewModel() {

    private val _uiState = MutableStateFlow(DavPasswordUiState())
    val uiState: StateFlow<DavPasswordUiState> = _uiState.asStateFlow()

    private var loading = false
    private var saving = false
    private var reloadAfterSave = false

    /** Counts server switches; an answer to a request sent before the latest one is dropped. */
    private var profileGeneration = 0

    init {
        load()
        // Issue #4031: the policy belongs to one server profile.
        viewModelScope.launch {
            sessionManager.observeActiveProfile()
                .map { it?.id }
                .distinctUntilChanged()
                .drop(1)
                .collect { onActiveProfileChanged() }
        }
    }

    private fun onActiveProfileChanged() {
        profileGeneration++
        loading = false
        saving = false
        reloadAfterSave = false
        _uiState.value = DavPasswordUiState()
        load()
    }

    /**
     * Reads the stored policy, the authenticator-app status and the passkey list. A reload keeps
     * the last known values when a read fails, so a later failure cannot forget a second factor.
     * Asked for while a save is in flight, it runs once the save has answered, so the two cannot
     * overwrite each other.
     */
    fun load() {
        if (saving) {
            reloadAfterSave = true
            return
        }
        read(keepSaveResult = false)
    }

    /** [keepSaveResult] leaves the message or error of the save that led to this read on screen. */
    private fun read(keepSaveResult: Boolean) {
        if (loading) return
        loading = true
        val generation = profileGeneration
        _uiState.update {
            if (keepSaveResult) {
                it.copy(isLoading = true)
            } else {
                it.copy(isLoading = true, error = null, messageRes = null)
            }
        }
        viewModelScope.launch {
            try {
                val profile = authRepository.fetchCurrentUser().getOrElse {
                    finishLoadFailure(generation, it, keepSaveResult)
                    return@launch
                }
                val status = authRepository.getTwoFactorStatus().getOrElse {
                    finishLoadFailure(generation, it, keepSaveResult)
                    return@launch
                }
                val passkeys = passkeyRepository.listPasskeys().getOrElse {
                    finishLoadFailure(generation, it, keepSaveResult)
                    return@launch
                }
                if (generation != profileGeneration) return@launch
                val hasSecondFactor = status.enabled || passkeys.isNotEmpty()
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        checked = profile.allowDavPassword && !hasSecondFactor,
                        hasSecondFactor = hasSecondFactor,
                        error = if (keepSaveResult) it.error else null,
                        isAvailable = true,
                        hasLoaded = true
                    )
                }
            } finally {
                if (generation == profileGeneration) loading = false
            }
        }
    }

    /**
     * Saves the requested value; the switch shows whatever the server stored. A failure does not
     * say whether the server stored it (a lost response, a factor added elsewhere), so everything
     * is read again, and the switch stays locked unless that read succeeds.
     */
    fun setAllowed(allowed: Boolean) {
        val current = _uiState.value
        if (saving || !current.canToggle) return
        saving = true
        reloadAfterSave = false
        _uiState.update { it.copy(isSaving = true, error = null, messageRes = null) }
        val generation = profileGeneration
        viewModelScope.launch {
            try {
                val result = authRepository.updateDavPasswordPolicy(allowed)
                if (generation != profileGeneration) return@launch
                result.fold(
                    onSuccess = { stored ->
                        _uiState.update {
                            it.copy(
                                isSaving = false,
                                checked = stored && !it.hasSecondFactor,
                                error = null,
                                messageRes = R.string.settings_dav_password_success
                            )
                        }
                        if (reloadAfterSave) read(keepSaveResult = true)
                    },
                    onFailure = { failure ->
                        val error = failure.toApiError()
                        if (error.isInteractiveSessionRequired()) {
                            _uiState.update {
                                it.copy(
                                    isSaving = false,
                                    isAvailable = false,
                                    error = null,
                                    messageRes = null
                                )
                            }
                        } else {
                            _uiState.update {
                                it.copy(isSaving = false, hasLoaded = false, error = error)
                            }
                            read(keepSaveResult = true)
                        }
                    }
                )
            } finally {
                if (generation == profileGeneration) saving = false
            }
        }
    }

    /** A failed read keeps the previous second-factor state; an API-token 403 hides the row. */
    private fun finishLoadFailure(generation: Int, failure: Throwable, keepSaveResult: Boolean) {
        if (generation != profileGeneration) return
        val error = failure.toApiError()
        if (error.isInteractiveSessionRequired()) {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    isAvailable = false,
                    hasLoaded = false,
                    error = null,
                    messageRes = null
                )
            }
        } else {
            _uiState.update {
                // The save's own error says more than the failure to check it.
                val shown = if (keepSaveResult) it.error ?: error else error
                it.copy(isLoading = false, hasLoaded = false, error = shown)
            }
        }
    }

    private fun ApiError.isInteractiveSessionRequired(): Boolean =
        this is ApiError.Client && code == 403 &&
            reason?.code == ErrorReasonCode.AUTH_INTERACTIVE_SESSION_REQUIRED
}
