package com.mycorrhizal.crm.feature.settings

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mycorrhizal.crm.domain.repository.CalendarSubscriptionRepository
import com.mycorrhizal.crm.model.network.CalendarSubscription
import com.mycorrhizal.crm.model.network.CalendarSubscriptionInput
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.toApiError
import java.net.SocketTimeoutException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What the open calendar form holds, apart from the password, which lives only in the form's
 * composition. It belongs to one [CalendarEditorState], so it survives rotation.
 */
@Stable
class CalendarDraft(subscription: CalendarSubscription?) {
    var name by mutableStateOf(subscription?.name.orEmpty())
    var url by mutableStateOf(subscription?.url.orEmpty())
    var username by mutableStateOf(subscription?.username.orEmpty())
    var syncEnabled by mutableStateOf(subscription?.syncEnabled ?: true)
    var pastDays by mutableStateOf((subscription?.pastDays ?: DEFAULT_PAST_DAYS).toString())
    var futureDays by mutableStateOf((subscription?.futureDays ?: DEFAULT_FUTURE_DAYS).toString())

    /** Only that a password was typed, never what, so the form can say when it was lost. */
    var passwordTyped by mutableStateOf(false)
}

private const val HTTP_NOT_FOUND = 404
internal const val DEFAULT_PAST_DAYS = 5
internal const val DEFAULT_FUTURE_DAYS = 10

/**
 * The open calendar editor. [subscription] is null when adding a new one. [id] is new for each
 * opened form, so a save that finishes late changes only the form that started it.
 */
data class CalendarEditorState(
    val subscription: CalendarSubscription? = null,
    val isSaving: Boolean = false,
    val error: ApiError? = null,
    val draft: CalendarDraft = CalendarDraft(subscription),
    val id: Int = 0
) {
    /** As [ContactEditorState.canClose]. */
    val canClose: Boolean get() = !isSaving || error != null
}

/**
 * The calendar half of [CalendarSyncViewModel] (issue #4036), behaving like its contact half: a
 * create or sync is sent once, the list is read again after an unanswered write, and a read that a
 * write overtook is thrown away.
 */
internal class CalendarSubscriptionActions(
    private val repository: CalendarSubscriptionRepository,
    private val uiState: MutableStateFlow<CalendarSyncUiState>,
    private val scope: CoroutineScope
) {

    private var formCount = 0

    /** Bumped by every write, so a list read that started before it is not applied. */
    private var revision = 0

    /** An add that got no answer: the server may have stored it. */
    private var unconfirmedAdd: UnconfirmedAdd? = null

    /** Until a read succeeds, the rows in state are not the rows the server has. */
    private var listRead = false

    /** The fields that tell whether a row is what was sent. */
    private data class Sent(val name: String, val url: String, val username: String?) {
        constructor(input: CalendarSubscriptionInput) : this(input.name, input.url, input.username)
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
        fun findIn(calendars: List<CalendarSubscription>) = calendars.firstOrNull {
            val holds = Sent(it.name, it.url, it.username)
            it.id !in knownIds && (holds == added || holds in corrections)
        }
    }

    fun openEditor(subscription: CalendarSubscription?) {
        unconfirmedAdd = unconfirmedAdd?.copy(corrections = emptySet(), fromThisForm = false)
        uiState.update {
            it.copy(
                calendarEditor =
                    CalendarEditorState(subscription = subscription, id = ++formCount)
            )
        }
    }

    fun closeEditor() {
        uiState.update { state ->
            val editor = state.calendarEditor ?: return@update state
            if (editor.canClose) state.copy(calendarEditor = null) else state
        }
    }

    fun save(input: CalendarSubscriptionInput) {
        val editor = uiState.value.calendarEditor ?: return
        if (editor.isSaving) return
        val editing = editor.subscription
        // Mark synchronously so a double tap before the coroutine starts still sends one request.
        uiState.update {
            it.copy(calendarEditor = it.calendarEditor?.copy(isSaving = true, error = null))
        }
        scope.launch {
            if (editing == null) {
                add(editor.id, input)
            } else {
                change(editor.id, editing.id, input)
            }
        }
    }

    private suspend fun add(formId: Int, input: CalendarSubscriptionInput) {
        // Adding is not idempotent: after a lost answer, look before sending it again.
        val earlier = unconfirmedAdd?.takeIf { it.fromThisForm || it.added == Sent(input) }
        if (earlier != null || !listRead || uiState.value.calendarListFailed) {
            val calendars = readForForm().getOrElse {
                showEditorError(formId, it.toApiError())
                return
            }
            val row = earlier?.findIn(calendars)
            if (earlier != null && row != null) {
                unconfirmedAdd = earlier.copy(fromThisForm = true)
                completeAdd(formId, row, input)
                return
            }
        }
        val attempt = UnconfirmedAdd(
            added = Sent(input),
            knownIds = uiState.value.calendars.map { it.id }.toSet()
        )
        repository.create(input)
            .onSuccess { onAdded(formId, it) }
            .onFailure { e ->
                val error = e.toApiError()
                if (error !is ApiError.Client) {
                    unconfirmedAdd = attempt
                    revision++
                    showWriteError(formId, error)
                    val landed = readForForm().getOrNull()?.let(attempt::findIn)
                    if (landed != null) {
                        onAdded(formId, landed)
                        return
                    }
                }
                showEditorError(formId, error)
            }
    }

    /** Sends what the form holds now to the row an unanswered add left on the server. */
    private suspend fun completeAdd(
        formId: Int,
        row: CalendarSubscription,
        input: CalendarSubscriptionInput
    ) {
        // An empty password would keep the stored one, and the form shows none.
        val clears = input.password.isNullOrEmpty() && row.hasPassword
        repository.update(row.id, input.copy(clearPassword = if (clears) true else null))
            .onSuccess { onAdded(formId, it) }
            .onFailure { e ->
                val error = e.toApiError()
                if (error !is ApiError.Client) {
                    unconfirmedAdd = unconfirmedAdd?.let {
                        it.copy(corrections = it.corrections + Sent(input))
                    }
                }
                revision++
                showWriteError(formId, error)
                readForForm()
                showEditorError(formId, error)
            }
    }

    private fun onAdded(formId: Int, saved: CalendarSubscription) {
        // A form closed before its add was found showed a failure, so the same calendar may be
        // entered again: keep the note, so that save finds this row instead of adding another.
        if (uiState.value.calendarEditor?.id == formId) unconfirmedAdd = null
        revision++
        uiState.update { current ->
            current.copy(
                calendars = current.calendars.filterNot { it.id == saved.id } + saved,
                calendarEditor = current.calendarEditor?.takeIf { it.id != formId }
            )
        }
        // Web: trigger the first sync right away so the user gets feedback.
        sync(saved)
    }

    private suspend fun change(formId: Int, id: Int, input: CalendarSubscriptionInput) {
        repository.update(id, input)
            .onSuccess { saved ->
                revision++
                uiState.update { current ->
                    current.copy(
                        calendars = current.calendars.map { if (it.id == id) saved else it },
                        calendarEditor = current.calendarEditor?.takeIf { it.id != formId },
                        lastSyncResult = null,
                        unconfirmedCalendarSyncName = null
                    )
                }
            }
            .onFailure { e ->
                val error = e.toApiError()
                // Without an answer the edit may be stored; a 404 means the row is gone.
                if (error !is ApiError.Client || error.code == HTTP_NOT_FOUND) {
                    revision++
                    showWriteError(formId, error)
                    readForForm().onSuccess { calendars ->
                        val now = calendars.firstOrNull { it.id == id } ?: return@onSuccess
                        updateEditor(formId) { it.copy(subscription = now) }
                    }
                }
                showEditorError(formId, error)
            }
    }

    /** Changes the open form, but only if it is still [formId]. */
    private fun updateEditor(formId: Int, change: (CalendarEditorState) -> CalendarEditorState) {
        uiState.update { current ->
            val editor = current.calendarEditor?.takeIf { it.id == formId }
                ?: return@update current
            current.copy(calendarEditor = change(editor))
        }
    }

    /** The write failed: say so and let the form close, while the list is still being read. */
    private fun showWriteError(formId: Int, error: ApiError) {
        updateEditor(formId) { it.copy(error = error) }
    }

    private fun showEditorError(formId: Int, error: ApiError) {
        updateEditor(formId) { it.copy(isSaving = false, error = error) }
    }

    /** [read] for a form that is waiting on it: given up after a while. */
    private suspend fun readForForm(): Result<List<CalendarSubscription>> =
        withTimeoutOrNull(FORM_READ_TIMEOUT_MILLIS) { read() }
            ?: run {
                uiState.update { it.copy(calendarListFailed = true) }
                Result.failure(ApiError.Timeout(SocketTimeoutException("List read timed out")))
            }

    /**
     * Reads the calendars into the state. An answer that a write overtook is stale, so it is read
     * again instead of being applied.
     */
    suspend fun read(): Result<List<CalendarSubscription>> {
        while (true) {
            val before = revision
            val result = repository.list()
            if (before != revision) continue
            uiState.update { state ->
                result.fold(
                    onSuccess = {
                        listRead = true
                        state.copy(calendars = it, calendarListFailed = false)
                    },
                    onFailure = { state.copy(calendarListFailed = true) }
                )
            }
            return result
        }
    }

    fun delete(calendar: CalendarSubscription) {
        val id = calendar.id
        if (id in uiState.value.deletingIds) return
        if (uiState.value.calendars.none { it.id == id }) return
        uiState.update { it.copy(deletingIds = it.deletingIds + id, error = null) }
        scope.launch {
            repository.delete(id)
                .onSuccess { onDeleted(calendar) }
                .onFailure { e ->
                    val error = e.toApiError()
                    // A 404 means someone else (or a retried DELETE) already removed it.
                    if (error is ApiError.Client && error.code == HTTP_NOT_FOUND) {
                        onDeleted(calendar)
                    } else if (error is ApiError.Client) {
                        uiState.update { it.copy(error = error) }
                    } else {
                        revision++
                        val calendars = read().getOrNull()
                        if (calendars != null && calendars.none { it.id == id }) {
                            onDeleted(calendar)
                        } else {
                            uiState.update { it.copy(error = error) }
                        }
                    }
                }
            uiState.update { it.copy(deletingIds = it.deletingIds - id) }
        }
    }

    private fun onDeleted(calendar: CalendarSubscription) {
        revision++
        uiState.update { state ->
            state.copy(
                calendars = state.calendars.filterNot { it.id == calendar.id },
                lastSyncResult = state.lastSyncResult
                    .takeIf { state.lastSyncName != calendar.name },
                unconfirmedCalendarSyncName = state.unconfirmedCalendarSyncName
                    .takeIf { it != calendar.name }
            )
        }
    }

    fun sync(calendar: CalendarSubscription) {
        val id = calendar.id
        if (id in uiState.value.syncingIds) return
        // Mark synchronously so a repeated tap before the coroutine starts sends one request.
        uiState.update {
            it.copy(
                syncingIds = it.syncingIds + id,
                error = null,
                lastSyncResult = null,
                unconfirmedCalendarSyncName = null
            )
        }
        scope.launch {
            repository.sync(id)
                .onSuccess { result ->
                    uiState.update {
                        it.copy(lastSyncResult = result, lastSyncName = calendar.name)
                    }
                }
                .onFailure { e ->
                    val error = e.toApiError()
                    uiState.update {
                        it.copy(
                            error = error,
                            unconfirmedCalendarSyncName = calendar.name
                                .takeIf { error.mayStillBeRunning() }
                        )
                    }
                }
            uiState.update { it.copy(syncingIds = it.syncingIds - id) }
            // Health fields (consecutive_failures, last_run_stats, ...) live on the
            // subscription, not the sync response -- refresh to pick them up.
            revision++
            read()
        }
    }
}
