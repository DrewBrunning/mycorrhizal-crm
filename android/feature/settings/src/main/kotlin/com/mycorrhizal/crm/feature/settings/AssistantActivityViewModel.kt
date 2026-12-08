package com.mycorrhizal.crm.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.McpCallRepository
import com.mycorrhizal.crm.model.network.McpCallDetail
import com.mycorrhizal.crm.model.network.McpCallFilters
import com.mycorrhizal.crm.model.network.McpCallItem
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.toApiError
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import java.time.format.DateTimeParseException
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The detail dialog's state: nothing open, loading, loaded, or failed. */
sealed interface AssistantCallDetailState {
    data object Closed : AssistantCallDetailState
    data class Loading(val id: Int) : AssistantCallDetailState
    data class Loaded(val detail: McpCallDetail) : AssistantCallDetailState
    data class Failed(val id: Int, val error: ApiError) : AssistantCallDetailState
}

data class AssistantActivityUiState(
    val items: List<McpCallItem> = emptyList(),
    val nextCursor: String = "",
    val isLoading: Boolean = true,
    val isLoadingMore: Boolean = false,
    /** The first page failed (offline, server error, older server); shown with Retry. */
    val loadError: ApiError? = null,
    /** A later page failed; the rows already shown stay, with a Retry on Load more. */
    val loadMoreError: ApiError? = null,
    // Draft filter fields (what the user typed) vs. the applied filters the list reflects.
    val toolDraft: String = "",
    val resultDraft: String = "",
    val sinceDraft: String = "",
    val untilDraft: String = "",
    val dateInvalid: Boolean = false,
    val applied: McpCallFilters = McpCallFilters(),
    val detail: AssistantCallDetailState = AssistantCallDetailState.Closed
) {
    val hasAppliedFilters: Boolean
        get() = applied.tool.isNotBlank() || applied.result.isNotBlank() ||
            applied.since.isNotBlank() || applied.until.isNotBlank()
    val canLoadMore: Boolean get() = nextCursor.isNotEmpty()
}

/**
 * Settings > Account > Assistant activity (#3354): the signed-in user's own MCP call history,
 * read-only, mirroring the web card (#3351). The server only stores masked summaries, so this
 * layer never sees a sensitive value; it still never logs or persists what it receives.
 */
@HiltViewModel
class AssistantActivityViewModel @Inject constructor(private val repository: McpCallRepository) :
    ViewModel() {

    private val _uiState = MutableStateFlow(AssistantActivityUiState())
    val uiState: StateFlow<AssistantActivityUiState> = _uiState.asStateFlow()

    /** Bumped by every fresh load so a slow, superseded response cannot overwrite a newer one. */
    private var generation = 0

    init {
        load()
    }

    fun onToolChange(value: String) = _uiState.update { it.copy(toolDraft = value) }

    fun onResultChange(value: String) = _uiState.update { it.copy(resultDraft = value) }

    fun onSinceChange(value: String) = _uiState.update {
        it.copy(
            sinceDraft = value,
            dateInvalid = false
        )
    }

    fun onUntilChange(value: String) = _uiState.update {
        it.copy(
            untilDraft = value,
            dateInvalid = false
        )
    }

    fun applyFilters() {
        val s = _uiState.value
        val since = s.sinceDraft.trim()
        val until = s.untilDraft.trim()
        if (!isValidDay(since) || !isValidDay(until)) {
            _uiState.update { it.copy(dateInvalid = true) }
            return
        }
        _uiState.update {
            it.copy(
                dateInvalid = false,
                applied = McpCallFilters(
                    tool = s.toolDraft.trim(),
                    result = s.resultDraft,
                    since = since,
                    until = until
                )
            )
        }
        load()
    }

    fun clearFilters() {
        _uiState.update {
            it.copy(
                toolDraft = "",
                resultDraft = "",
                sinceDraft = "",
                untilDraft = "",
                dateInvalid = false,
                applied = McpCallFilters()
            )
        }
        load()
    }

    fun load() {
        val mine = ++generation
        val filters = _uiState.value.applied
        _uiState.update {
            it.copy(isLoading = true, isLoadingMore = false, loadError = null, loadMoreError = null)
        }
        viewModelScope.launch {
            repository.list(filters)
                .onSuccess { page ->
                    if (mine != generation) return@onSuccess
                    _uiState.update {
                        it.copy(isLoading = false, items = page.items, nextCursor = page.nextCursor)
                    }
                }
                .onFailure { e ->
                    if (mine != generation) return@onFailure
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            items = emptyList(),
                            nextCursor = "",
                            loadError = e.toApiError()
                        )
                    }
                }
        }
    }

    fun loadMore() {
        val s = _uiState.value
        if (s.isLoading || s.isLoadingMore || !s.canLoadMore) return
        val mine = generation
        _uiState.update { it.copy(isLoadingMore = true, loadMoreError = null) }
        viewModelScope.launch {
            repository.list(s.applied.copy(cursor = s.nextCursor))
                .onSuccess { page ->
                    if (mine != generation) return@onSuccess
                    _uiState.update {
                        it.copy(
                            isLoadingMore = false,
                            items = it.items + page.items,
                            nextCursor = page.nextCursor
                        )
                    }
                }
                .onFailure { e ->
                    if (mine != generation) return@onFailure
                    _uiState.update {
                        it.copy(
                            isLoadingMore = false,
                            loadMoreError = e.toApiError()
                        )
                    }
                }
        }
    }

    fun openDetail(id: Int) {
        _uiState.update { it.copy(detail = AssistantCallDetailState.Loading(id)) }
        viewModelScope.launch {
            repository.get(id)
                .onSuccess { detail ->
                    _uiState.update { s ->
                        if (s.detail.isOpenFor(
                                id
                            )
                        ) {
                            s.copy(detail = AssistantCallDetailState.Loaded(detail))
                        } else {
                            s
                        }
                    }
                }
                .onFailure { e ->
                    _uiState.update { s ->
                        if (s.detail.isOpenFor(id)) {
                            s.copy(detail = AssistantCallDetailState.Failed(id, e.toApiError()))
                        } else {
                            s
                        }
                    }
                }
        }
    }

    fun closeDetail() = _uiState.update { it.copy(detail = AssistantCallDetailState.Closed) }

    private fun AssistantCallDetailState.isOpenFor(id: Int): Boolean = when (this) {
        is AssistantCallDetailState.Loading -> this.id == id
        else -> false
    }

    private fun isValidDay(value: String): Boolean = value.isEmpty() || try {
        LocalDate.parse(value)
        true
    } catch (_: DateTimeParseException) {
        false
    }
}
