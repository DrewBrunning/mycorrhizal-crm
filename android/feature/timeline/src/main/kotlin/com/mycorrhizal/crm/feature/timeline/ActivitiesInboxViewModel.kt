package com.mycorrhizal.crm.feature.timeline

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.ActivityRepository
import com.mycorrhizal.crm.domain.repository.GeoPulseRepository
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.domain.repository.UnsentKind
import com.mycorrhizal.crm.domain.repository.UnsentRepository
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.ActivityImage
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.foldApiError
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * M9: the "Activities" drawer entry — every activity across every contact (`GET
 * /activities?include=contacts`), matching web's `ActivitiesPage.tsx`. Distinct from
 * [ActivitiesViewModel], which is the per-contact activities list.
 */
data class ActivitiesInboxUiState(
    val activities: List<Activity> = emptyList(),
    /** Each row's photos, loaded after its page (web `ActivitiesPage` parity); absent = none shown. */
    val imagesByActivity: Map<Int, List<ActivityImage>> = emptyMap(),
    val nextCursor: String? = null,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    /** Id of the activity currently being deleted, so the row can show a spinner. */
    val deletingId: Int? = null,
    val error: ApiError? = null,
    /** ADR 0008: a delete was rejected with 412 — the record changed elsewhere since the list loaded. */
    val conflict: Boolean = false,
    /**
     * Issue #2205 (web #2179): whether the user has a GeoPulse connection stored (`has_api_key`
     * on `GET /geopulse/config`). Gates the "Log from location history" action. Safe default
     * `false`, kept on any fetch failure (same treatment as the contact detail's
     * `immichConfigured`) so the action never appears for a user who cannot use it.
     */
    val geoPulseConfigured: Boolean = false,
    /** ADR 0052: the queued items for this screen, before its filters. */
    val unsent: List<UnsentItem> = emptyList(),
)

@HiltViewModel
class ActivitiesInboxViewModel @Inject constructor(
    private val activityRepository: ActivityRepository,
    private val geoPulseRepository: GeoPulseRepository,
    private val unsentRepository: UnsentRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(ActivitiesInboxUiState())
    val uiState: StateFlow<ActivitiesInboxUiState> = _uiState.asStateFlow()

    private var listJob: Job? = null

    init {
        load()
        observeUnsent(
            unsentRepository,
            keep = { it.kind == UnsentKind.ACTIVITY },
            onChange = { items -> _uiState.update { it.copy(unsent = items) } },
            onItemLeft = ::load
        )
    }

    fun load() {
        loadGeoPulseConfigured()
        // A superseding load cancels the previous one, so an older page fetched before an item
        // was sent cannot land last.
        listJob?.cancel()
        _uiState.update { it.copy(isLoading = true, isLoadingMore = false, error = null) }
        listJob = viewModelScope.launch {
            activityRepository.listAll().foldApiError(
                onSuccess = { page ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            activities = page.activities,
                            nextCursor = page.nextCursor
                        )
                    }
                    loadImagesFor(page.activities)
                },
                onError = { error ->
                    _uiState.update { it.copy(isLoading = false, error = error) }
                }
            )
        }
    }

    private fun loadGeoPulseConfigured() {
        viewModelScope.launch {
            geoPulseRepository.getConfig().foldApiError(
                onSuccess = { config ->
                    _uiState.update { it.copy(geoPulseConfigured = config.hasApiKey) }
                },
                onError = { _uiState.update { it.copy(geoPulseConfigured = false) } }
            )
        }
    }

    fun loadMore() {
        val cursor = _uiState.value.nextCursor
        val busy = _uiState.value.isLoading || _uiState.value.isLoadingMore
        if (cursor.isNullOrEmpty() || busy) return
        _uiState.update { it.copy(isLoadingMore = true, error = null) }
        listJob = viewModelScope.launch {
            activityRepository.listAll(cursor = cursor).foldApiError(
                onSuccess = { page ->
                    _uiState.update {
                        it.copy(
                            isLoadingMore = false,
                            activities = it.activities + page.activities,
                            nextCursor = page.nextCursor
                        )
                    }
                    loadImagesFor(page.activities)
                },
                onError = { error ->
                    _uiState.update { it.copy(isLoadingMore = false, error = error) }
                }
            )
        }
    }

    private fun loadImagesFor(activities: List<Activity>) {
        if (activities.isEmpty()) return
        viewModelScope.launch {
            val loaded = buildMap {
                for (activity in activities) {
                    // A failed thumbnail fetch must not fail the list; the row just
                    // renders without images.
                    runCatching { activityRepository.listImages(activity.id) }
                        .getOrNull()
                        ?.onSuccess { put(activity.id, it) }
                }
            }
            if (loaded.isNotEmpty()) {
                _uiState.update { it.copy(imagesByActivity = it.imagesByActivity + loaded) }
            }
        }
    }

    fun onErrorShown() {
        _uiState.update { it.copy(error = null) }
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
                            activities = state.activities.filterNot { it.id == id },
                            imagesByActivity = state.imagesByActivity - id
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
