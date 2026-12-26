package com.mycorrhizal.crm.feature.settings

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import java.net.SocketTimeoutException
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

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

/**
 * What the open form holds, apart from the password. It belongs to one [ContactEditorState], so it
 * survives rotation and can never reach another form, or outlive the process.
 */
@Stable
class ContactDraft(subscription: ContactSubscription?) {
    var name by mutableStateOf(subscription?.name.orEmpty())
    var url by mutableStateOf(subscription?.url.orEmpty())
    var username by mutableStateOf(subscription?.username.orEmpty())
    var syncEnabled by mutableStateOf(subscription?.syncEnabled ?: true)
    var clearPassword by mutableStateOf(false)

    /** Only that a password was typed, never what, so the form can say when it was lost. */
    var passwordTyped by mutableStateOf(false)
}

/**
 * The open contact-subscription editor. [subscription] is null when adding a new one. [id] is new
 * for each opened form, so a save that finishes late changes only the form that started it.
 */
data class ContactEditorState(
    val subscription: ContactSubscription? = null,
    val isSaving: Boolean = false,
    val error: ApiError? = null,
    val draft: ContactDraft = ContactDraft(subscription),
    val id: Int = 0
) {
    /**
     * Not while the write is unanswered, so a late refusal is not hidden. Once it has failed
     * ([error] is set) the form may close, though Save stays blocked until the list is read.
     */
    val canClose: Boolean get() = !isSaving || error != null
}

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
    /** The address book [lastContactSyncResult] belongs to. */
    val lastContactSyncName: String? = null,
    /** Set when a sync got no answer: the server may still be running it. */
    val unconfirmedSyncName: String? = null,
    /** Ids of contact subscriptions whose delete is in flight. */
    val deletingContactIds: Set<Int> = emptySet(),
    /** The last read of the contact subscriptions failed, so an empty list means unknown. */
    val contactListFailed: Boolean = false,
    /** A transient action error (load/save/delete/sync), shown and then cleared. */
    val error: ApiError? = null
) {
    val isEmpty: Boolean get() = calendars.isEmpty() && contactSubscriptions.isEmpty()
}

private const val HTTP_NOT_FOUND = 404

/** Each try of the read may take 30 s and is repeated, which would hold the form for minutes. */
private const val FORM_READ_TIMEOUT_MILLIS = 30_000L
private val GATEWAY_CODES = 502..504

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

    private var formCount = 0

    /** Bumped by every contact write, so a list read that started before it is not applied. */
    private var contactRevision = 0

    /** An add that got no answer: the server may have stored it. */
    private var unconfirmedAdd: UnconfirmedAdd? = null

    /** Until a read succeeds, the rows in state are not the rows the server has. */
    private var contactsRead = false

    /** The fields that tell whether a row is what was sent. */
    private data class Sent(val name: String, val url: String, val username: String?) {
        constructor(input: ContactSubscriptionInput) : this(input.name, input.url, input.username)
    }

    private data class UnconfirmedAdd(
        val added: Sent,
        val knownIds: Set<Int>,
        /** What the same form has since sent to that row, also without an answer. */
        val corrections: Set<Sent> = emptySet(),
        /** False once another form was opened. */
        val fromThisForm: Boolean = true
    ) {
        /** The row is matched by what it holds now, so one that was changed since is left alone. */
        fun findIn(books: List<ContactSubscription>) = books.firstOrNull {
            val holds = Sent(it.name, it.url, it.username)
            it.id !in knownIds && (holds == added || holds in corrections)
        }
    }

    init {
        load()
    }

    fun load() {
        if (_uiState.value.isLoading) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    error = null,
                    lastContactSyncResult = null,
                    unconfirmedSyncName = null
                )
            }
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
            readContacts()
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
        unconfirmedAdd = unconfirmedAdd?.copy(corrections = emptySet(), fromThisForm = false)
        _uiState.update {
            it.copy(
                contactEditor =
                    ContactEditorState(subscription = subscription, id = ++formCount)
            )
        }
    }

    fun closeContactEditor() {
        _uiState.update { state ->
            val editor = state.contactEditor ?: return@update state
            if (editor.canClose) state.copy(contactEditor = null) else state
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
            if (editing == null) {
                addContact(editor.id, input)
            } else {
                updateContact(editor.id, editing.id, input)
            }
        }
    }

    private suspend fun addContact(formId: Int, input: ContactSubscriptionInput) {
        // Adding is not idempotent: after a lost answer, look before sending it again. In the
        // same form, whatever was changed since belongs to the row that add left behind.
        val earlier = unconfirmedAdd?.takeIf { it.fromThisForm || it.added == Sent(input) }
        if (earlier != null || !contactsRead || _uiState.value.contactListFailed) {
            val books = readContactsForForm().getOrElse {
                showEditorError(formId, it.toApiError())
                return
            }
            val row = earlier?.findIn(books)
            if (earlier != null && row != null) {
                unconfirmedAdd = earlier.copy(fromThisForm = true)
                completeAdd(formId, row, input)
                return
            }
        }
        val attempt = UnconfirmedAdd(
            added = Sent(input),
            knownIds = _uiState.value.contactSubscriptions.map { it.id }.toSet()
        )
        contactSubscriptionRepository.create(input)
            .onSuccess { onContactAdded(formId, it) }
            .onFailure { e ->
                val error = e.toApiError()
                if (error !is ApiError.Client) {
                    unconfirmedAdd = attempt
                    contactRevision++
                    showWriteError(formId, error)
                    val landed = readContactsForForm().getOrNull()?.let(attempt::findIn)
                    if (landed != null) {
                        onContactAdded(formId, landed)
                        return
                    }
                }
                showEditorError(formId, error)
            }
    }

    /** Sends what the form holds now to the row an unanswered add left on the server. */
    private suspend fun completeAdd(
        formId: Int,
        row: ContactSubscription,
        input: ContactSubscriptionInput
    ) {
        // An empty password would keep the stored one, and the form shows none.
        val clears = input.password == null && row.hasPassword
        contactSubscriptionRepository.update(
            row.id,
            input.copy(clearPassword = if (clears) true else null)
        )
            .onSuccess { onContactAdded(formId, it) }
            .onFailure { e ->
                val error = e.toApiError()
                if (error !is ApiError.Client) {
                    unconfirmedAdd = unconfirmedAdd?.let {
                        it.copy(corrections = it.corrections + Sent(input))
                    }
                }
                contactRevision++
                showWriteError(formId, error)
                readContactsForForm()
                showEditorError(formId, error)
            }
    }

    private fun onContactAdded(formId: Int, saved: ContactSubscription) {
        // A form closed before its add was found showed a failure, so the same book may be
        // entered again: keep the note, so that save finds this row instead of adding another.
        if (_uiState.value.contactEditor?.id == formId) unconfirmedAdd = null
        contactRevision++
        _uiState.update { current ->
            current.copy(
                contactSubscriptions =
                    current.contactSubscriptions.filterNot { it.id == saved.id } + saved,
                contactEditor = current.contactEditor?.takeIf { it.id != formId }
            )
        }
        // Web: start the first sync at once so the user learns whether the address works.
        syncContact(saved)
    }

    private suspend fun updateContact(formId: Int, id: Int, input: ContactSubscriptionInput) {
        contactSubscriptionRepository.update(id, input)
            .onSuccess { saved ->
                contactRevision++
                _uiState.update { current ->
                    current.copy(
                        contactSubscriptions = current.contactSubscriptions.map { book ->
                            if (book.id == id) saved else book
                        },
                        contactEditor = current.contactEditor?.takeIf { it.id != formId },
                        lastContactSyncResult = null,
                        unconfirmedSyncName = null
                    )
                }
            }
            .onFailure { e ->
                val error = e.toApiError()
                // Without an answer the edit may be stored; a 404 means the row is gone.
                if (error !is ApiError.Client || error.code == HTTP_NOT_FOUND) {
                    contactRevision++
                    showWriteError(formId, error)
                    readContactsForForm().onSuccess { books ->
                        val now = books.firstOrNull { it.id == id } ?: return@onSuccess
                        updateEditor(formId) {
                            // Its switch goes with the stored password, so it must not stay on.
                            if (!now.hasPassword) it.draft.clearPassword = false
                            it.copy(subscription = now)
                        }
                    }
                }
                showEditorError(formId, error)
            }
    }

    /** Changes the open form, but only if it is still [formId]. */
    private fun updateEditor(formId: Int, change: (ContactEditorState) -> ContactEditorState) {
        _uiState.update { current ->
            val editor = current.contactEditor?.takeIf { it.id == formId }
                ?: return@update current
            current.copy(contactEditor = change(editor))
        }
    }

    /** The write failed: say so and let the form close, while the list is still being read. */
    private fun showWriteError(formId: Int, error: ApiError) {
        updateEditor(formId) { it.copy(error = error) }
    }

    private fun showEditorError(formId: Int, error: ApiError) {
        updateEditor(formId) { it.copy(isSaving = false, error = error) }
    }

    /** [readContacts] for a form that is waiting on it: given up after a while. */
    private suspend fun readContactsForForm(): Result<List<ContactSubscription>> =
        withTimeoutOrNull(FORM_READ_TIMEOUT_MILLIS) { readContacts() }
            ?: run {
                _uiState.update { it.copy(contactListFailed = true) }
                Result.failure(ApiError.Timeout(SocketTimeoutException("List read timed out")))
            }

    /**
     * Reads the contact subscriptions into the state. An answer that a write overtook is stale,
     * so it is read again instead of being applied.
     */
    private suspend fun readContacts(): Result<List<ContactSubscription>> {
        while (true) {
            val revision = contactRevision
            val result = contactSubscriptionRepository.list()
            if (revision != contactRevision) continue
            _uiState.update { state ->
                result.fold(
                    onSuccess = {
                        contactsRead = true
                        state.copy(contactSubscriptions = it, contactListFailed = false)
                    },
                    onFailure = { state.copy(contactListFailed = true) }
                )
            }
            return result
        }
    }

    fun deleteContact(subscription: ContactSubscription) {
        val id = subscription.id
        if (id in _uiState.value.deletingContactIds) return
        if (_uiState.value.contactSubscriptions.none { it.id == id }) return
        _uiState.update {
            it.copy(deletingContactIds = it.deletingContactIds + id, error = null)
        }
        viewModelScope.launch {
            contactSubscriptionRepository.delete(id)
                .onSuccess { onContactDeleted(subscription) }
                .onFailure { e ->
                    val error = e.toApiError()
                    // A 404 means someone else (or a retried DELETE) already removed it.
                    if (error is ApiError.Client && error.code == HTTP_NOT_FOUND) {
                        onContactDeleted(subscription)
                    } else if (error is ApiError.Client) {
                        _uiState.update { it.copy(error = error) }
                    } else {
                        contactRevision++
                        val books = readContacts().getOrNull()
                        if (books != null && books.none { it.id == id }) {
                            onContactDeleted(subscription)
                        } else {
                            _uiState.update { it.copy(error = error) }
                        }
                    }
                }
            _uiState.update { it.copy(deletingContactIds = it.deletingContactIds - id) }
        }
    }

    private fun onContactDeleted(subscription: ContactSubscription) {
        contactRevision++
        _uiState.update { state ->
            state.copy(
                contactSubscriptions =
                    state.contactSubscriptions.filterNot { it.id == subscription.id },
                lastContactSyncResult = state.lastContactSyncResult
                    .takeIf { state.lastContactSyncName != subscription.name },
                unconfirmedSyncName = state.unconfirmedSyncName
                    .takeIf { it != subscription.name }
            )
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
                lastContactSyncResult = null,
                unconfirmedSyncName = null
            )
        }
        viewModelScope.launch {
            contactSubscriptionRepository.sync(id)
                .onSuccess { result ->
                    _uiState.update {
                        it.copy(
                            lastContactSyncResult = result,
                            lastContactSyncName = subscription.name
                        )
                    }
                }
                .onFailure { e ->
                    val error = e.toApiError()
                    _uiState.update {
                        it.copy(
                            error = error,
                            unconfirmedSyncName = subscription.name
                                .takeIf { error.mayStillBeRunning() }
                        )
                    }
                }
            _uiState.update { it.copy(syncingContactIds = it.syncingContactIds - id) }
            // Health fields live on the subscription; refresh to pick them up (and drop a row
            // deleted elsewhere). A failed read leaves the sync error or counts as they are.
            contactRevision++
            readContacts()
        }
    }

    /** No answer from the server itself: nothing, or only a gateway, replied. */
    private fun ApiError.mayStillBeRunning(): Boolean = when (this) {
        is ApiError.Timeout, is ApiError.Network -> true
        is ApiError.Server -> code in GATEWAY_CODES && errorCode == null && reason == null
        else -> false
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
