package com.mycorrhizal.crm.feature.timeline

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.NoteRepository
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.domain.repository.UnsentKind
import com.mycorrhizal.crm.domain.repository.UnsentRepository
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.model.network.NoteImage
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.foldApiError
import com.mycorrhizal.crm.ui.R
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class NotesUiState(
    val contactId: Int = 0,
    val notes: List<Note> = emptyList(),
    /** ADR 0040: each row's image thumbnails, loaded after the page lands. */
    val imagesByNote: Map<Int, List<NoteImage>> = emptyMap(),
    /** M19: T17 cursor-pagination state — null/empty means no more pages. */
    val nextCursor: String? = null,
    val searchQuery: String = "",
    /** `YYYY-MM-DD` bounds sent to the server's fromDate/toDate filters. */
    val fromDate: String = "",
    val toDate: String = "",
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    /** Id of the note currently being deleted, so the row can show a spinner. */
    val deletingId: Int? = null,
    @StringRes val errorRes: Int? = null,
    val error: ApiError? = null,
    /** ADR 0008: a delete was rejected with 412 — the record changed elsewhere since the list loaded. */
    val conflict: Boolean = false,
    /** ADR 0048: rows came from the offline mirror; shows SavedDataBanner. */
    val showingSavedData: Boolean = false,
    val lastSyncedAt: String? = null,
    /** ADR 0052: the queued items for this screen, before its filters. */
    val unsent: List<UnsentItem> = emptyList()
) {
    /** The server filters its rows, so a filtered list cannot include queued ones. */
    val visibleUnsent: List<UnsentItem>
        get() = if (searchQuery.isBlank() && fromDate.isBlank() && toDate.isBlank()) {
            unsent
        } else {
            emptyList()
        }
}

@HiltViewModel
class NotesViewModel @Inject constructor(
    private val noteRepository: NoteRepository,
    private val unsentRepository: UnsentRepository,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    private val contactId: Int = run {
        val raw: Any? = savedStateHandle["contactId"]
        (raw as? Int) ?: (raw as? String)?.toIntOrNull() ?: 0
    }

    private val _uiState = MutableStateFlow(NotesUiState(contactId = contactId))
    val uiState: StateFlow<NotesUiState> = _uiState.asStateFlow()

    private var reloadJob: Job? = null
    private var loadJob: Job? = null

    /** True once a load has settled; keeps [onResumed] from doubling the init fetch. */
    private var hasLoaded = false

    init {
        load()
        observeUnsent(
            unsentRepository,
            keep = { item ->
                item.kind == UnsentKind.NOTE && item.contacts.any { it.id == contactId }
            },
            onChange = { items -> _uiState.update { it.copy(unsent = items) } },
            onItemLeft = ::load
        )
    }

    /**
     * ON_RESUME: this list stays on the back stack beneath the create/edit form, so reload on the
     * way back or it keeps showing what it had before the save.
     */
    fun onResumed() {
        if (hasLoaded && !_uiState.value.isLoading) load()
    }

    /**
     * Debounced filter change (search text or a date bound): updates the
     * query state, then reloads the first page once the user stops typing.
     * Mirrors ContactListViewModel's search debounce.
     */
    fun onSearchChange(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        scheduleReload()
    }

    fun onFromDateChange(value: String) {
        _uiState.update { it.copy(fromDate = value) }
        scheduleReload()
    }

    fun onToDateChange(value: String) {
        _uiState.update { it.copy(toDate = value) }
        scheduleReload()
    }

    fun load() {
        if (contactId == 0) {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorRes = R.string.note_error_missing_id,
                    error = null
                )
            }
            return
        }
        // A superseding load cancels the previous one so an older, slower
        // request can never land last and overwrite a newer filter's results.
        loadJob?.cancel()
        // Set outside the coroutine, together with clearing isLoadingMore: the cancelled
        // load-more never reaches its own success/error update (#4199).
        _uiState.update { it.copy(isLoading = true, isLoadingMore = false, error = null) }
        val filters = _uiState.value
        loadJob = viewModelScope.launch {
            noteRepository.listForContact(
                contactId,
                search = filters.searchQuery.ifBlank { null },
                fromDate = filters.fromDate.ifBlank { null },
                toDate = filters.toDate.ifBlank { null }
            ).foldApiError(
                onSuccess = { page ->
                    hasLoaded = true
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            notes = page.notes.sortedByNoteDate(),
                            nextCursor = page.nextCursor,
                            showingSavedData = page.servedFromCache,
                            lastSyncedAt = page.lastSyncedAt
                        )
                    }
                    loadImagesFor(page.notes)
                },
                onError = { error ->
                    hasLoaded = true
                    _uiState.update { it.copy(isLoading = false, error = error) }
                }
            )
        }
    }

    fun loadMore() {
        val state = _uiState.value
        if (state.nextCursor.isNullOrEmpty() || state.isLoadingMore || state.isLoading) return
        loadJob?.cancel()
        // Outside the coroutine: a request cancelled before it starts must not set this later.
        _uiState.update { it.copy(isLoadingMore = true, error = null) }
        loadJob = viewModelScope.launch {
            noteRepository.listForContact(
                contactId,
                cursor = state.nextCursor,
                search = state.searchQuery.ifBlank { null },
                fromDate = state.fromDate.ifBlank { null },
                toDate = state.toDate.ifBlank { null }
            ).foldApiError(
                onSuccess = { page ->
                    _uiState.update {
                        it.copy(
                            isLoadingMore = false,
                            notes = (it.notes + page.notes).sortedByNoteDate(),
                            nextCursor = page.nextCursor
                        )
                    }
                    loadImagesFor(page.notes)
                },
                onError = { error ->
                    _uiState.update { it.copy(isLoadingMore = false, error = error) }
                }
            )
        }
    }

    /* Delete a note (M19). Confirmation is the screen's job — see M17's rule. */

    /** Conflict dialog "Not now": nothing was deleted; the list stays as it is. */
    fun onConflictDismissed() {
        _uiState.update { it.copy(conflict = false) }
    }

    /** Conflict dialog "Load latest version": refetch the list so the row shows the server's copy. */
    fun onConflictLoadLatest() {
        _uiState.update { it.copy(conflict = false) }
        load()
    }

    private fun revisionOf(id: Int): Int? = _uiState.value.notes.firstOrNull {
        it.id == id
    }?.revision

    fun delete(id: Int) {
        if (_uiState.value.deletingId != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(deletingId = id, error = null) }
            noteRepository.delete(id, revisionOf(id)).foldApiError(
                onSuccess = {
                    _uiState.update { state ->
                        state.copy(
                            deletingId = null,
                            notes = state.notes.filterNot { it.id == id },
                            imagesByNote = state.imagesByNote - id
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

    private fun loadImagesFor(notes: List<Note>) {
        // Image bytes are never cached (ADR 0048), so a saved note's request can only fail.
        val live = notes.filterNot { it.servedFromCache }
        if (live.isEmpty()) return
        viewModelScope.launch {
            val loaded = buildMap {
                for (note in live) {
                    // A failed thumbnail fetch must not fail the list; the row just
                    // renders without images.
                    runCatching { noteRepository.listImages(note.id) }
                        .getOrNull()
                        ?.onSuccess { put(note.id, it) }
                }
            }
            if (loaded.isNotEmpty()) {
                _uiState.update { it.copy(imagesByNote = it.imagesByNote + loaded) }
            }
        }
    }

    fun onErrorShown() {
        _uiState.update { it.copy(errorRes = null, error = null) }
    }

    private fun scheduleReload() {
        reloadJob?.cancel()
        reloadJob = viewModelScope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            load()
        }
    }

    private companion object {
        const val SEARCH_DEBOUNCE_MS = 300L
    }
}
