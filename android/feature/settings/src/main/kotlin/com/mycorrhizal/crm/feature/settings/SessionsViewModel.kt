package com.mycorrhizal.crm.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.data.session.DataLossGate
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.DataLossChoice
import com.mycorrhizal.crm.domain.repository.DataLossPrompt
import com.mycorrhizal.crm.domain.repository.SessionsRepository
import com.mycorrhizal.crm.model.network.SessionInfo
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
 * Issue #3896: Settings > Account > Active sessions (web parity: `SessionsSettings.tsx`).
 *
 * Signing out *this* device deliberately calls only [AuthRepository.logout], the same path as
 * Settings > Log out: it deregisters push while the session is still valid, revokes the current
 * session, then clears the local copy. Revoking the session first would make the push teardown
 * 401 and leave the phone registered on the server. That path has no failure result (logout
 * works offline too), so there is no error branch for the current session.
 */
data class SessionsUiState(
    val sessions: List<SessionInfo> = emptyList(),
    val isLoading: Boolean = false,
    /** The initial list load failed; shown in place of the list, with Retry. */
    val loadError: ApiError? = null,
    /** A revoke or reload after an action failed; shown above the list. */
    val error: ApiError? = null,
    /** The server's count after "log out all other devices", including 0. */
    val revokedOthersCount: Int? = null,
    /** One-shot success text (e.g. "Session revoked") as a string resource. */
    val messageRes: Int? = null,
    /** Session ids with a revoke in flight, so its button is disabled. */
    val busyIds: Set<String> = emptySet(),
    val isRevokingOthers: Boolean = false
)

@HiltViewModel
class SessionsViewModel @Inject constructor(
    private val repository: SessionsRepository,
    private val authRepository: AuthRepository,
    private val dataLossGate: DataLossGate
) : ViewModel() {

    private val _uiState = MutableStateFlow(SessionsUiState())
    val uiState: StateFlow<SessionsUiState> = _uiState.asStateFlow()

    private val _events = MutableStateFlow<SettingsEvent?>(null)
    val events: StateFlow<SettingsEvent?> = _events

    private var loading = false
    private var loggingOut = false

    /** Numbers every list request: an answer that a newer request has overtaken is dropped. */
    private var latestListRequest = 0

    init {
        load()
    }

    fun load() {
        if (loading) return
        loading = true
        _uiState.update {
            it.copy(
                isLoading = true,
                loadError = null,
                error = null,
                messageRes = null,
                revokedOthersCount = null
            )
        }
        val request = ++latestListRequest
        viewModelScope.launch {
            try {
                repository.list().fold(
                    onSuccess = { list ->
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                sessions = if (request == latestListRequest) list else it.sessions,
                                loadError = null
                            )
                        }
                    },
                    onFailure = { failure ->
                        _uiState.update {
                            it.copy(isLoading = false, loadError = failure.toApiError())
                        }
                    }
                )
            } finally {
                loading = false
            }
        }
    }

    fun revoke(session: SessionInfo) {
        if (session.id in _uiState.value.busyIds) return
        if (session.current) {
            logoutThisDevice(session)
            return
        }
        _uiState.update {
            it.copy(
                error = null,
                messageRes = null,
                revokedOthersCount = null,
                busyIds = it.busyIds + session.id
            )
        }
        viewModelScope.launch {
            val failure = repository.revoke(session.id).exceptionOrNull()?.toApiError()
            if (failure == null || failure.isNotFound()) {
                // The session is gone whether this call or an earlier one removed it. Drop the
                // row immediately so a failed reload cannot keep showing a revoked session.
                _uiState.update {
                    it.copy(
                        sessions = it.sessions.filterNot { row -> row.id == session.id },
                        busyIds = it.busyIds - session.id,
                        messageRes = R.string.settings_sessions_revoke_success,
                        error = null
                    )
                }
            } else {
                _uiState.update {
                    it.copy(busyIds = it.busyIds - session.id, error = failure)
                }
            }
            // Also after a failure: a lost answer can hide a revoke the server carried out.
            refreshListAfterAction()
        }
    }

    /** ADR 0052: always asks first, listing anything that signing out would delete. */
    private fun logoutThisDevice(session: SessionInfo) {
        if (loggingOut) return
        viewModelScope.launch {
            dataLossGate.request(confirmWhenClean = true) {
                loggingOut = true
                _uiState.update {
                    it.copy(error = null, messageRes = null, busyIds = it.busyIds + session.id)
                }
                try {
                    authRepository.logout()
                    _events.value = SettingsEvent.LoggedOut
                } finally {
                    loggingOut = false
                }
            }
        }
    }

    val dataLoss: StateFlow<DataLossPrompt?> = dataLossGate.prompt

    fun onDataLoss(choice: DataLossChoice) {
        viewModelScope.launch { dataLossGate.answer(choice) }
    }

    fun revokeOthers() {
        if (_uiState.value.isRevokingOthers) return
        _uiState.update {
            it.copy(
                isRevokingOthers = true,
                error = null,
                messageRes = null,
                revokedOthersCount = null
            )
        }
        viewModelScope.launch {
            repository.revokeOthers().fold(
                onSuccess = { count ->
                    _uiState.update {
                        it.copy(
                            sessions = it.sessions.filter { row -> row.current },
                            isRevokingOthers = false,
                            revokedOthersCount = count,
                            error = null
                        )
                    }
                },
                onFailure = { failure ->
                    _uiState.update {
                        it.copy(isRevokingOthers = false, error = failure.toApiError())
                    }
                }
            )
            refreshListAfterAction()
        }
    }

    /**
     * Reloads after an action. The action's message, count and error survive the reload; a reload
     * error is shown only when the action itself left none.
     */
    private suspend fun refreshListAfterAction() {
        val request = ++latestListRequest
        val result = repository.list()
        if (request != latestListRequest) return
        result.fold(
            onSuccess = { list -> _uiState.update { it.copy(sessions = list) } },
            onFailure = { failure ->
                _uiState.update { it.copy(error = it.error ?: failure.toApiError()) }
            }
        )
    }

    /** Clear the one-shot event so the screen's LaunchedEffect doesn't re-fire it. */
    fun onEventShown() {
        _events.value = null
    }
}

private fun ApiError.isNotFound(): Boolean = this is ApiError.Client && code == 404
