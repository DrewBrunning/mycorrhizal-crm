package com.mycorrhizal.crm.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.toApiError
import com.mycorrhizal.crm.ui.R
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Issue #3897: Settings > Account > Your contact (web parity: `SelfContactSettings.tsx`).
 *
 * [isSet] is whether the account has a contact marked as "me", whether or not it could be resolved:
 * a trashed contact or a failed lookup still leaves Clear available. [isLoading] is true while the
 * marked contact's summary is being looked up, so the row can avoid briefly saying "Not set".
 */
data class SelfContactUiState(
    val isSet: Boolean = false,
    val contact: ContactSummary? = null,
    val isLoading: Boolean = true,
    val isClearing: Boolean = false,
    val error: ApiError? = null,
    val messageRes: Int? = null
)

@HiltViewModel
class SelfContactViewModel @Inject constructor(
    private val authRepository: AuthRepository,
    private val contactRepository: ContactRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(SelfContactUiState())
    val uiState: StateFlow<SelfContactUiState> = _uiState.asStateFlow()

    private var currentUid: String? = null
    private var hasSession = false
    private var lookupJob: Job? = null

    init {
        viewModelScope.launch {
            authRepository.observeSession()
                .map { it.selfContactVCardUid }
                .distinctUntilChanged()
                .collect { uid ->
                    currentUid = uid
                    hasSession = true
                    if (uid != null) {
                        _uiState.update { it.copy(error = null, messageRes = null) }
                    }
                    load(uid, keepContact = false)
                }
        }
    }

    /** Re-resolves the current contact, for example when the Account screen resumes. */
    fun refresh() {
        if (!hasSession || _uiState.value.isLoading) return
        load(currentUid, keepContact = true)
    }

    /** Clears the "me" pointer; [AuthRepository.updateSelfContact] updates the session on success. */
    fun clear() {
        if (_uiState.value.isClearing) return
        _uiState.update { it.copy(isClearing = true, error = null, messageRes = null) }
        viewModelScope.launch {
            authRepository.updateSelfContact(null).fold(
                onSuccess = {
                    lookupJob?.cancel()
                    lookupJob = null
                    _uiState.update {
                        it.copy(
                            isSet = false,
                            contact = null,
                            isLoading = false,
                            isClearing = false,
                            error = null,
                            messageRes = R.string.settings_self_contact_clear_success
                        )
                    }
                },
                onFailure = { failure ->
                    _uiState.update {
                        it.copy(isClearing = false, error = failure.toApiError())
                    }
                }
            )
        }
    }

    private fun load(uid: String?, keepContact: Boolean) {
        lookupJob?.cancel()
        lookupJob = null
        if (uid == null) {
            _uiState.update { it.copy(isSet = false, contact = null, isLoading = false) }
            return
        }
        _uiState.update {
            it.copy(
                isSet = true,
                contact = if (keepContact) it.contact else null,
                isLoading = true
            )
        }
        lookupJob = viewModelScope.launch {
            contactRepository.resolveByUid(listOf(uid)).fold(
                onSuccess = { found ->
                    _uiState.update {
                        it.copy(contact = found[uid], isLoading = false)
                    }
                },
                onFailure = {
                    _uiState.update {
                        it.copy(
                            contact = if (keepContact) it.contact else null,
                            isLoading = false
                        )
                    }
                }
            )
        }
    }
}
