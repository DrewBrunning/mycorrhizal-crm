package com.mycorrhizal.crm.feature.timeline

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.ActivityRepository
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.domain.repository.UnsentKind
import com.mycorrhizal.crm.domain.repository.UnsentRepository
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.ActivityImage
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.foldApiError
import com.mycorrhizal.crm.ui.R
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ActivitiesUiState(
    val contactId: Int = 0,
    val activities: List<Activity> = emptyList(),
    /** ADR 0040: each row's image thumbnails, loaded after the page lands. */
    val imagesByActivity: Map<Int, List<ActivityImage>> = emptyMap(),
    /** M19: T17 cursor-pagination state — null/empty means no more pages. */
    val nextCursor: String? = null,
    val searchQuery: String = "",
    /** `YYYY-MM-DD` bounds sent to the server's fromDate/toDate filters. */
    val fromDate: String = "",
    val toDate: String = "",
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    /** Id of the activity currently being deleted, so the row can show a spinner. */
    val deletingId: Int? = null,
    @StringRes val errorRes: Int? = null,
    val error: ApiError? = null,
    /** ADR 0008: a delete was rejected with 412 — the record changed elsewhere since the list loaded. */
    val conflict: Boolean = false,
    /** ADR 0052: the queued items for this screen, before its filters. */
    val unsent: List<UnsentItem> = emptyList(),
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
class ActivitiesViewModel @Inject constructor(
    private val activityRepository: ActivityRepository,
    private val unsentRepository: UnsentRepository,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    private val contactId: Int = run {
        val raw: Any? = savedStateHandle["contactId"]
        (raw as? Int) ?: (raw as? String)?.toIntOrNull() ?: 0
    }

    private val _uiState = MutableStateFlow(ActivitiesUiState(contactId = contactId))
    val uiState: StateFlow<ActivitiesUiState> = _uiState.asStateFlow()

    private var reloadJob: Job? = null
    private var loadJob: Job? = null

    /** True once a load has settled; keeps [onResumed] from doubling the init fetch. */
    private var hasLoaded = false

    init {
        load()
        observeUnsent(
            unsentRepository,
            keep = { item ->
                item.kind == UnsentKind.ACTIVITY && item.contacts.any { it.id == contactId }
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
                    errorRes = R.string.activity_error_missing_id,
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
            activityRepository.listForContact(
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
                            activities = page.activities,
                            nextCursor = page.nextCursor
                        )
                    }
                    viewModelScope.launch { loadImagesFor(page.activities) }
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
            activityRepository.listForContact(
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
                            activities = it.activities + page.activities,
                            nextCursor = page.nextCursor
                        )
                    }
                    viewModelScope.launch { loadImagesFor(page.activities) }
                },
                onError = { error ->
                    _uiState.update { it.copy(isLoadingMore = false, error = error) }
                }
            )
        }
    }

    private suspend fun loadImagesFor(activities: List<Activity>) {
        if (activities.isEmpty()) return
        val loaded = buildMap {
            for (activity in activities) {
                // A failed thumbnail fetch must not fail the list; the row just
                // renders without images (and keeps working in older tests).
                runCatching { activityRepository.listImages(activity.id) }
                    .getOrNull()
                    ?.onSuccess { put(activity.id, it) }
            }
        }
        if (loaded.isNotEmpty()) {
            _uiState.update { it.copy(imagesByActivity = it.imagesByActivity + loaded) }
        }
    }

    /* Delete an activity (M19). Confirmation is the screen's job — see M17's rule. */

    /** Conflict dialog "Not now": nothing was deleted; the list stays as it is. */
    fun onConflictDismissed() {
        _uiState.update { it.copy(conflict = false) }
    }

    /** Conflict dialog "Load latest version": refetch the list so the row shows the server's copy. */
    fun onConflictLoadLatest() {
        _uiState.update { it.copy(conflict = false) }
        load()
    }

    private fun revisionOf(id: Int): Int? = _uiState.value.activities.firstOrNull {
        it.id == id
    }?.revision

    fun delete(id: Int) {
        if (_uiState.value.deletingId != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(deletingId = id, error = null) }
            activityRepository.delete(id, revisionOf(id)).foldApiError(
                onSuccess = {
                    _uiState.update { state ->
                        state.copy(
                            deletingId = null,
                            activities = state.activities.filterNot { it.id == id }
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
