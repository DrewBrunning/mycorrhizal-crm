package com.mycorrhizal.crm.feature.timeline

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.ReminderRepository
import com.mycorrhizal.crm.model.network.Reminder
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.foldApiError
import com.mycorrhizal.crm.ui.R
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Clock
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class RemindersUiState(
    val contactId: Int = 0,
    val reminders: List<Reminder> = emptyList(),
    val isLoading: Boolean = false,
    val completingId: Int? = null,
    val deletingId: Int? = null,
    @StringRes val errorRes: Int? = null,
    val error: ApiError? = null,
    /** ADR 0008: a delete was rejected with 412 — the record changed elsewhere since the list loaded. */
    val conflict: Boolean = false,
    /** The signed-in user's `date_format` preference (see `SessionState`); null until loaded. */
    val dateFormat: String? = null
)

@HiltViewModel
class RemindersViewModel @Inject constructor(
    private val reminderRepository: ReminderRepository,
    private val authRepository: AuthRepository,
    savedStateHandle: SavedStateHandle,
    clock: Clock
) : ViewModel() {

    /** The device's calendar day, from the injected clock (deterministic in tests). */
    val today: LocalDate = LocalDate.now(clock)

    private val contactId: Int = run {
        val raw: Any? = savedStateHandle["contactId"]
        (raw as? Int) ?: (raw as? String)?.toIntOrNull() ?: 0
    }

    private val _uiState = MutableStateFlow(RemindersUiState(contactId = contactId))
    val uiState: StateFlow<RemindersUiState> = _uiState.asStateFlow()

    init {
        load()
        viewModelScope.launch {
            authRepository.observeSession().collect { session ->
                _uiState.update { it.copy(dateFormat = session.dateFormat) }
            }
        }
    }

    /** True once the first load has settled; gates [onResumed] so it never doubles the init fetch. */
    private var hasLoaded = false

    /**
     * ON_RESUME: this list sits beneath the create/edit form on the back stack, so its ViewModel
     * outlives the form and would otherwise keep showing the pre-save list. A no-op until the
     * first load has settled (ON_RESUME also fires right after the first composition).
     */
    fun onResumed() {
        if (!hasLoaded || _uiState.value.isLoading) return
        load()
    }

    fun load() {
        if (contactId == 0) {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorRes = R.string.reminder_error_missing_id,
                    error = null
                )
            }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            reminderRepository.listForContact(contactId).foldApiError(
                onSuccess = { reminders ->
                    hasLoaded = true
                    _uiState.update { it.copy(isLoading = false, reminders = reminders) }
                },
                onError = { error ->
                    hasLoaded = true
                    _uiState.update { it.copy(isLoading = false, error = error) }
                }
            )
        }
    }

    fun complete(id: Int) {
        if (_uiState.value.completingId != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(completingId = id) }
            reminderRepository.complete(id).foldApiError(
                onSuccess = { reminder ->
                    if (reminder == null) {
                        // Once reminder: soft-deleted server-side, drop it from the list.
                        _uiState.update { state ->
                            state.copy(
                                completingId = null,
                                reminders = state.reminders.filterNot { it.id == id }
                            )
                        }
                    } else {
                        // Recurring reminder: rescheduled, replace with the new occurrence.
                        _uiState.update { state ->
                            state.copy(
                                completingId = null,
                                reminders = state.reminders.map {
                                    if (it.id ==
                                        id
                                    ) {
                                        reminder
                                    } else {
                                        it
                                    }
                                }
                            )
                        }
                    }
                },
                onError = { error ->
                    _uiState.update { it.copy(completingId = null, error = error) }
                }
            )
        }
    }

    fun onErrorShown() {
        _uiState.update { it.copy(errorRes = null, error = null) }
    }

    /** Conflict dialog "Not now": nothing was deleted; the list stays as it is. */
    fun onConflictDismissed() {
        _uiState.update { it.copy(conflict = false) }
    }

    /** Conflict dialog "Load latest version": refetch the list so the row shows the server's copy. */
    fun onConflictLoadLatest() {
        _uiState.update { it.copy(conflict = false) }
        load()
    }

    private fun revisionOf(id: Int): Int? = _uiState.value.reminders.firstOrNull {
        it.id == id
    }?.revision

    fun delete(id: Int) {
        if (_uiState.value.deletingId != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(deletingId = id) }
            reminderRepository.delete(id, revisionOf(id)).foldApiError(
                onSuccess = {
                    _uiState.update { state ->
                        state.copy(
                            deletingId = null,
                            reminders = state.reminders.filterNot { it.id == id }
                        )
                    }
                },
                onError = { error ->
                    _uiState.update {
                        if (error is ApiError.PreconditionFailed) {
                            it.copy(deletingId = null, conflict = true)
                        } else {
                            it.copy(deletingId = null, error = error)
                        }
                    }
                }
            )
        }
    }
}
