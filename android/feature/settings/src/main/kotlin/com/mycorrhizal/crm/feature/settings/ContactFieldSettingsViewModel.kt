package com.mycorrhizal.crm.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.model.network.ContactFieldKey
import com.mycorrhizal.crm.model.network.DEFAULT_ENABLED_CONTACT_FIELDS
import com.mycorrhizal.crm.model.network.resolveEnabledFields
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.toApiError
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ContactFieldSettingsUiState(
    val isLoading: Boolean = true,
    /** Issue #4181: true once both reads succeeded; nothing may be saved before that. */
    val loaded: Boolean = false,
    val enabled: Set<ContactFieldKey> = DEFAULT_ENABLED_CONTACT_FIELDS,
    /** The one row whose switch is disabled while its own PATCH is in flight. */
    val savingKey: ContactFieldKey? = null,
    /** Issue #1997: the account-wide hide-empty default (a contact can override it). */
    val hideEmpty: Boolean = false,
    val savingHideEmpty: Boolean = false,
    val loadError: ApiError? = null,
    val saveError: ApiError? = null,
    val hideEmptyError: ApiError? = null
)

/**
 * Issue #832 (web parity with `frontend/src/components/ContactFieldSettings.tsx`):
 * toggles which extended contact fields the detail/form screens show. Unlike
 * [ImmichSettingsViewModel]/[NotificationChannelsViewModel] (one batch Save),
 * this is self-saving per toggle — flipping a switch immediately PATCHes,
 * matching web exactly: there is no separate Save button here.
 */
@HiltViewModel
class ContactFieldSettingsViewModel @Inject constructor(
    private val authRepository: AuthRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(ContactFieldSettingsUiState())
    val uiState: StateFlow<ContactFieldSettingsUiState> = _uiState.asStateFlow()

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, loadError = null) }
            // Issue #4181: either read failing is a load failure, so that a
            // toggle can never PATCH placeholder defaults over stored settings.
            authRepository.getEnabledContactFields()
                .mapCatching { stored ->
                    stored to authRepository.getHideEmptyFields().getOrThrow()
                }
                .onSuccess { (stored, hideEmpty) ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            loaded = true,
                            enabled = resolveEnabledFields(stored),
                            hideEmpty = hideEmpty
                        )
                    }
                }
                .onFailure { e ->
                    _uiState.update { it.copy(isLoading = false, loadError = e.toApiError()) }
                }
        }
    }

    /**
     * Optimistically flip [key], then PATCH the full resulting set. On
     * failure, revert the flip and surface an inline error — mirrors web's
     * `handleToggle`.
     */
    fun onToggle(key: ContactFieldKey) {
        if (!_uiState.value.loaded || _uiState.value.savingKey != null) return
        val previous = _uiState.value.enabled
        val next = if (key in previous) previous - key else previous + key
        _uiState.update { it.copy(enabled = next, savingKey = key, saveError = null) }
        viewModelScope.launch {
            authRepository.updateEnabledContactFields(next.map { it.wireKey })
                .onSuccess {
                    _uiState.update { it.copy(savingKey = null) }
                }
                .onFailure { e ->
                    _uiState.update {
                        it.copy(
                            enabled = previous,
                            savingKey = null,
                            saveError = e.toApiError()
                        )
                    }
                }
        }
    }

    /**
     * Issue #1997: optimistically flip the account hide-empty default, then
     * PATCH it. On failure, revert and surface the inline error.
     */
    fun onToggleHideEmpty() {
        if (!_uiState.value.loaded || _uiState.value.savingHideEmpty) return
        val previous = _uiState.value.hideEmpty
        val next = !previous
        _uiState.update {
            it.copy(hideEmpty = next, savingHideEmpty = true, hideEmptyError = null)
        }
        viewModelScope.launch {
            authRepository.updateHideEmptyFields(next)
                .onSuccess {
                    _uiState.update { it.copy(savingHideEmpty = false) }
                }
                .onFailure { e ->
                    _uiState.update {
                        it.copy(
                            hideEmpty = previous,
                            savingHideEmpty = false,
                            hideEmptyError = e.toApiError()
                        )
                    }
                }
        }
    }

    fun onSaveErrorShown() {
        _uiState.update { it.copy(saveError = null, hideEmptyError = null) }
    }
}
