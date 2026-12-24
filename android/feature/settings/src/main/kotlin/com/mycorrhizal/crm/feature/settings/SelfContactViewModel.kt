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
 * marked contact's summary is being looked up, and while a restored session's profile has not been
 * read, so the row does not say "Not set" when it does not know yet.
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

    /** The session's "me" pointer; [isKnown] is false until the profile has been read. */
    private data class Pointer(val uid: String?, val isKnown: Boolean)

    private var pointer = Pointer(uid = null, isKnown = false)
    private var lookupJob: Job? = null
    private var readJob: Job? = null
    private var readAfterClear = false

    init {
        viewModelScope.launch {
            authRepository.observeSession()
                .map {
                    Pointer(
                        uid = it.selfContactVCardUid,
                        isKnown = it.selfContactVCardUid != null || it.username != null
                    )
                }
                .distinctUntilChanged()
                .collect { next ->
                    pointer = next
                    _uiState.update {
                        // A change to null keeps the message: it is how a Clear reports success.
                        val message = if (next.uid == null) it.messageRes else null
                        it.copy(error = null, messageRes = message)
                    }
                    if (next.isKnown) {
                        load(next.uid, keepContact = false)
                    } else {
                        // A server switch: the previous server's contact must not stay.
                        lookupJob?.cancel()
                        _uiState.update {
                            it.copy(isSet = false, contact = null, isLoading = true)
                        }
                    }
                }
        }
    }

    /**
     * Called when the Account screen resumes: drops old messages, looks the contact up again and,
     * with [readProfile], re-reads which contact is marked. A read asked for while a clear is in
     * flight waits for its answer. Pass false for a server on which a read can undo a clear.
     */
    fun refresh(readProfile: Boolean) {
        if (_uiState.value.isClearing) {
            readAfterClear = readAfterClear || readProfile
            return
        }
        _uiState.update { it.copy(error = null, messageRes = null) }
        if (!_uiState.value.isLoading) load(pointer.uid, keepContact = true)
        if (readProfile) read()
    }

    /** A failed read is silent: the row keeps what it last knew. */
    private fun read() {
        readJob?.cancel()
        readJob = viewModelScope.launch { authRepository.refreshProfile() }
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
            if (readAfterClear) {
                readAfterClear = false
                read()
            }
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
