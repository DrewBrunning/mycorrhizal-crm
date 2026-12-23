package com.mycorrhizal.crm.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.CalendarSubscriptionRepository
import com.mycorrhizal.crm.domain.repository.ContactSubscriptionRepository
import com.mycorrhizal.crm.model.network.CalendarSubscription
import com.mycorrhizal.crm.model.network.CalendarSubscriptionInput
import com.mycorrhizal.crm.model.network.CalendarSyncResult
import com.mycorrhizal.crm.model.network.ContactSubscription
import com.mycorrhizal.crm.model.network.ContactSubscriptionInput
import com.mycorrhizal.crm.model.network.ContactSyncResult
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.toApiError
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Issue #3901: what the user typed into the contact-subscription form. This lives only in the
 * form's composition (never in [CalendarSyncUiState], which can be inspected or restored), so
 * the write-only password is never kept in UI state.
 */
data class ContactSubscriptionForm(
    val name: String,
    val url: String,
    val username: String = "",
    val password: String = "",
    val clearPassword: Boolean = false,
    val syncEnabled: Boolean = true
)

/** The open contact-subscription editor. [subscription] is null when adding a new one. */
data class ContactEditorState(
    val subscription: ContactSubscription? = null,
    val isSaving: Boolean = false,
    val error: ApiError? = null
)

data class CalendarSyncUiState(
    val calendars: List<CalendarSubscription> = emptyList(),
    /** CardDAV contact subscriptions and their sync health (issue #3901: now manageable). */
    val contactSubscriptions: List<ContactSubscription> = emptyList(),
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    /** Ids of calendars whose sync-now call is in flight. */
    val syncingIds: Set<Int> = emptySet(),
    /** The most recent calendar sync's tallies, shown once and then cleared. */
    val lastSyncResult: CalendarSyncResult? = null,
    /** The open contact-subscription editor; null means closed. Never carries a password. */
    val contactEditor: ContactEditorState? = null,
    /** Ids of contact subscriptions whose sync-now call is in flight. */
    val syncingContactIds: Set<Int> = emptySet(),
    /** The most recent contact sync's tallies. */
    val lastContactSyncResult: ContactSyncResult? = null,
    /** A transient action error (load/save/delete/sync), shown and then cleared. */
    val error: ApiError? = null
) {
    val isEmpty: Boolean get() = calendars.isEmpty() && contactSubscriptions.isEmpty()
}

/**
 * Calendar (CalDAV/iCal) subscription list/create/edit/delete/sync-now, plus
 * contact (CardDAV) subscription management — issue #390's Android follow-up
 * (#628) and #3901. Calendars mirror web's `CalendarSyncSettings.tsx`; contact
 * subscriptions mirror web's `ContactSyncSettings.tsx`.
 *
 * Create/update patch the returned subscription into state directly (it
 * already carries the full sync-health surface); delete filters locally;
 * sync-now re-fetches the list afterward since the sync response itself
 * doesn't carry the updated health fields. A new subscription starts its first
 * sync immediately, as web and the calendar form do.
 */
@HiltViewModel
class CalendarSyncViewModel @Inject constructor(
    private val calendarRepository: CalendarSubscriptionRepository,
    private val contactSubscriptionRepository: ContactSubscriptionRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(CalendarSyncUiState())
    val uiState: StateFlow<CalendarSyncUiState> = _uiState.asStateFlow()

    /** Contact subscriptions with a delete in flight, so a repeated tap sends one request. */
    private val deletingContactIds = mutableSetOf<Int>()

    init {
        load()
    }

    fun load() {
        if (_uiState.value.isLoading) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            calendarRepository.list()
                .onSuccess { list ->
                    _uiState.update {
                        it.copy(
                            calendars = list
                        )
                    }
                }
                .onFailure { e ->
                    _uiState.update {
                        it.copy(
                            error = e.toApiError()
                        )
                    }
                }
            contactSubscriptionRepository.list()
                .onSuccess { list -> _uiState.update { it.copy(contactSubscriptions = list) } }
                .onFailure { e ->
                    // Don't clobber a calendar-load error already on screen with this one.
                    _uiState.update {
                        if (it.error == null) {
                            it.copy(
                                error = e.toApiError()
                            )
                        } else {
                            it
                        }
                    }
                }
            // Keep the screen in its loading state until both lists have answered, so an
            // empty contact list is never reported as "none connected" while still loading.
            _uiState.update { it.copy(isLoading = false) }
        }
    }

    fun save(input: CalendarSubscriptionInput, editingId: Int?) {
        if (_uiState.value.isSaving) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true, error = null) }
            if (editingId == null) {
                calendarRepository.create(input)
                    .onSuccess { created ->
                        _uiState.update {
                            it.copy(
                                isSaving = false,
                                calendars = it.calendars + created
                            )
                        }
                        // Web: trigger the first sync right away so the user gets feedback.
                        sync(created)
                    }
                    .onFailure { e ->
                        _uiState.update {
                            it.copy(
                                isSaving = false,
                                error = e.toApiError()
                            )
                        }
                    }
            } else {
                calendarRepository.update(editingId, input)
                    .onSuccess { updated ->
                        _uiState.update {
                            it.copy(
                                isSaving = false,
                                calendars = it.calendars.map { c ->
                                    if (c.id ==
                                        editingId
                                    ) {
                                        updated
                                    } else {
                                        c
                                    }
                                }
                            )
                        }
                    }
                    .onFailure { e ->
                        _uiState.update {
                            it.copy(
                                isSaving = false,
                                error = e.toApiError()
                            )
                        }
                    }
            }
        }
    }

    fun delete(calendar: CalendarSubscription) {
        viewModelScope.launch {
            _uiState.update { it.copy(error = null) }
            calendarRepository.delete(calendar.id)
                .onSuccess {
                    _uiState.update {
                        it.copy(
                            calendars = it.calendars.filterNot { c -> c.id == calendar.id }
                        )
                    }
                }
                .onFailure { e -> _uiState.update { it.copy(error = e.toApiError()) } }
        }
    }

    fun sync(calendar: CalendarSubscription) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    syncingIds = it.syncingIds + calendar.id,
                    error = null,
                    lastSyncResult = null
                )
            }
            calendarRepository.sync(calendar.id)
                .onSuccess { result -> _uiState.update { it.copy(lastSyncResult = result) } }
                .onFailure { e -> _uiState.update { it.copy(error = e.toApiError()) } }
            _uiState.update { it.copy(syncingIds = it.syncingIds - calendar.id) }
            // Health fields (consecutive_failures, last_run_stats, ...) live on the
            // subscription, not the sync response -- refresh to pick them up.
            calendarRepository.list().onSuccess { list ->
                _uiState.update {
                    it.copy(
                        calendars = list
                    )
                }
            }
        }
    }

    // --- Contact (CardDAV) subscriptions (issue #3901) ------------------------------------------

    fun openContactEditor(subscription: ContactSubscription?) {
        _uiState.update {
            it.copy(contactEditor = ContactEditorState(subscription = subscription))
        }
    }

    fun closeContactEditor() {
        _uiState.update { state ->
            val editor = state.contactEditor ?: return@update state
            // A refusal that arrives after a save was started must not be hidden by closing.
            if (editor.isSaving) state else state.copy(contactEditor = null)
        }
    }

    fun saveContact(form: ContactSubscriptionForm) {
        val state = _uiState.value
        val editor = state.contactEditor ?: return
        if (editor.isSaving) return
        val editing = editor.subscription
        // Mark synchronously so a double tap before the coroutine starts still sends one request.
        _uiState.update {
            it.copy(contactEditor = it.contactEditor?.copy(isSaving = true, error = null))
        }
        val input = form.toInput(editing)
        viewModelScope.launch {
            val result = if (editing == null) {
                contactSubscriptionRepository.create(input)
            } else {
                contactSubscriptionRepository.update(editing.id, input)
            }
            result.onSuccess { saved ->
                _uiState.update { current ->
                    current.copy(
                        contactSubscriptions = if (editing == null) {
                            current.contactSubscriptions + saved
                        } else {
                            current.contactSubscriptions.map { book ->
                                if (book.id == editing.id) saved else book
                            }
                        },
                        contactEditor = null
                    )
                }
                // Web: start the first sync at once so the user learns whether the address works.
                if (editing == null) syncContact(saved)
            }.onFailure { e ->
                _uiState.update { current ->
                    val currentEditor = current.contactEditor ?: return@update current
                    current.copy(
                        contactEditor = currentEditor.copy(
                            isSaving = false,
                            error = e.toApiError()
                        )
                    )
                }
            }
        }
    }

    fun deleteContact(subscription: ContactSubscription) {
        val id = subscription.id
        if (id in deletingContactIds) return
        if (_uiState.value.contactSubscriptions.none { it.id == id }) return
        deletingContactIds += id
        _uiState.update { it.copy(error = null) }
        viewModelScope.launch {
            contactSubscriptionRepository.delete(id)
                .onSuccess {
                    _uiState.update { state ->
                        state.copy(
                            contactSubscriptions = state.contactSubscriptions.filterNot {
                                it.id == id
                            }
                        )
                    }
                }
                .onFailure { e ->
                    val error = e.toApiError()
                    // A 404 means someone else (or a retried DELETE) already removed it.
                    if (error is ApiError.Client && error.code == 404) {
                        _uiState.update { state ->
                            state.copy(
                                contactSubscriptions = state.contactSubscriptions.filterNot {
                                    it.id == id
                                }
                            )
                        }
                    } else {
                        _uiState.update { state -> state.copy(error = error) }
                    }
                }
            deletingContactIds -= id
        }
    }

    fun syncContact(subscription: ContactSubscription) {
        val id = subscription.id
        if (id in _uiState.value.syncingContactIds) return
        // Mark synchronously so a repeated tap before the coroutine starts sends one request.
        _uiState.update {
            it.copy(
                syncingContactIds = it.syncingContactIds + id,
                error = null,
                lastContactSyncResult = null
            )
        }
        viewModelScope.launch {
            contactSubscriptionRepository.sync(id)
                .onSuccess { result ->
                    _uiState.update { it.copy(lastContactSyncResult = result) }
                }
                .onFailure { e -> _uiState.update { it.copy(error = e.toApiError()) } }
            _uiState.update { it.copy(syncingContactIds = it.syncingContactIds - id) }
            // Health fields live on the subscription; refresh to pick them up (and drop a row
            // deleted elsewhere), but never clobber the sync error or counts if that read fails.
            contactSubscriptionRepository.list().onSuccess { list ->
                _uiState.update { it.copy(contactSubscriptions = list) }
            }
        }
    }

    fun onErrorShown() {
        _uiState.update { it.copy(error = null) }
    }

    fun onSyncResultShown() {
        _uiState.update { it.copy(lastSyncResult = null) }
    }

    /**
     * Turns what was typed into the request. Trims name, URL and username but never the password.
     * Never sends a password alongside `clear_password`: clearing wins. Clearing the username of a
     * stored-password subscription also clears the password (web and the calendar form do too).
     */
    private fun ContactSubscriptionForm.toInput(
        editing: ContactSubscription?
    ): ContactSubscriptionInput {
        val trimmedUsername = username.trim()
        val clearsByUsername = editing != null &&
            editing.hasPassword &&
            editing.username.isNotEmpty() &&
            trimmedUsername.isEmpty() &&
            password.isEmpty()
        val clears = editing != null && (clearPassword || clearsByUsername)
        return ContactSubscriptionInput(
            name = name.trim(),
            url = url.trim(),
            username = trimmedUsername,
            password = if (clears) null else password.takeIf { it.isNotEmpty() },
            clearPassword = if (clears) true else null,
            syncEnabled = syncEnabled
        )
    }
}
