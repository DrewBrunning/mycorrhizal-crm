package com.mycorrhizal.crm.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Issue #3895: the CardDAV/CalDAV account-password policy at the top of Settings > Account's
 * Security section (web parity: `DAVPasswordSettings.tsx`). [checked] is what the switch shows;
 * with an authenticator app or a passkey enrolled the switch is off and locked, and an API-token
 * sign-in (which the credential routes refuse with 403 `auth_interactive_session_required`) hides
 * the row instead of showing an error.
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
    private val passkeyRepository: PasskeyRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(DavPasswordUiState())
    val uiState: StateFlow<DavPasswordUiState> = _uiState.asStateFlow()

    private var loading = false
    private var saving = false

    init {
        load()
    }

    /**
     * Reads the stored policy, the authenticator-app status and the passkey list. A reload keeps
     * the last known values when a read fails, so a later failure cannot forget a second factor.
     */
    fun load() {
        if (loading) return
        loading = true
        _uiState.update { it.copy(isLoading = true, error = null, messageRes = null) }
        viewModelScope.launch {
            try {
                val profile = authRepository.fetchCurrentUser().getOrElse {
                    finishLoadFailure(it)
                    return@launch
                }
                val status = authRepository.getTwoFactorStatus().getOrElse {
                    finishLoadFailure(it)
                    return@launch
                }
                val passkeys = passkeyRepository.listPasskeys().getOrElse {
                    finishLoadFailure(it)
                    return@launch
                }
                val hasSecondFactor = status.enabled || passkeys.isNotEmpty()
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        checked = profile.allowDavPassword && !hasSecondFactor,
                        hasSecondFactor = hasSecondFactor,
                        error = null,
                        isAvailable = true,
                        hasLoaded = true
                    )
                }
            } finally {
                loading = false
            }
        }
    }

    /** Saves the requested value; the switch shows whatever the server stored. */
    fun setAllowed(allowed: Boolean) {
        val current = _uiState.value
        if (saving || !current.canToggle) return
        saving = true
        _uiState.update { it.copy(isSaving = true, error = null, messageRes = null) }
        viewModelScope.launch {
            try {
                authRepository.updateDavPasswordPolicy(allowed).fold(
                    onSuccess = { stored ->
                        _uiState.update {
                            it.copy(
                                isSaving = false,
                                checked = stored && !it.hasSecondFactor,
                                error = null,
                                messageRes = R.string.settings_dav_password_success
                            )
                        }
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
                            _uiState.update { it.copy(isSaving = false, error = error) }
                        }
                    }
                )
            } finally {
                saving = false
            }
        }
    }

    /** A failed read keeps the previous second-factor state; an API-token 403 hides the row. */
    private fun finishLoadFailure(failure: Throwable) {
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
                it.copy(isLoading = false, hasLoaded = false, error = error)
            }
        }
    }

    private fun ApiError.isInteractiveSessionRequired(): Boolean =
        this is ApiError.Client && code == 403 &&
            reason?.code == ErrorReasonCode.AUTH_INTERACTIVE_SESSION_REQUIRED
}
