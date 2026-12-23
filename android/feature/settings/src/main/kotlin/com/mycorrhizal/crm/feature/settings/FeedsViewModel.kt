package com.mycorrhizal.crm.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.FeedRepository
import com.mycorrhizal.crm.model.network.Feed
import com.mycorrhizal.crm.model.network.FeedInput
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
 * Issue #3902: Settings > Integrations > Feeds. [revealedUrl] is the only place an
 * address (a credential) may be kept; dismissing it clears it permanently, and
 * neither a refresh nor a new screen brings it back.
 */
data class FeedsUiState(
    val feeds: List<Feed> = emptyList(),
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    /** The last list load failed (cleared when a load starts or succeeds). */
    val loadError: ApiError? = null,
    /** A transient create/rotate/revoke/revoke-all error, shown and then cleared. */
    val error: ApiError? = null,
    /** The one-time subscription address currently in the reveal dialog; never persisted. */
    val revealedUrl: String? = null,
    /** Whether [revealedUrl] came from a rotation, selecting the rotated-dialog title. */
    val revealedRotated: Boolean = false,
    /** The server's count from the last successful revoke-all. */
    val revokedAllCount: Int? = null
)

/**
 * Private Atom feed management (issue #3902; ADR 0030), mirroring web's
 * `FeedsSettings.tsx`: list, create (aggregate feeds only), rotate, revoke and
 * revoke all. Create and rotate answers carry a one-time subscription URL; a
 * dialog reveal is the only place it is kept, and a lost answer re-reads the
 * list so the server-side result is still actionable. Revoking a feed that is
 * already gone (404) counts as done.
 */
@HiltViewModel
class FeedsViewModel @Inject constructor(private val repository: FeedRepository) : ViewModel() {

    private val _uiState = MutableStateFlow(FeedsUiState())
    val uiState: StateFlow<FeedsUiState> = _uiState.asStateFlow()

    /** A newer list request (or a mutation's follow-up) supersedes an older one. */
    private var loadToken = 0L

    init {
        load()
    }

    fun load() {
        val token = ++loadToken
        _uiState.update { it.copy(isLoading = true, loadError = null) }
        viewModelScope.launch {
            repository.list()
                .onSuccess { list ->
                    if (token != loadToken) return@onSuccess
                    _uiState.update { it.copy(isLoading = false, feeds = list, loadError = null) }
                }
                .onFailure { e ->
                    if (token != loadToken) return@onFailure
                    _uiState.update {
                        it.copy(isLoading = false, loadError = e.toApiError())
                    }
                }
        }
    }

    /**
     * Creates an aggregate feed. Sends once; a repeat tap before the answer is
     * ignored. The typed name is trimmed; over-100-character names are refused.
     */
    fun create(name: String, detail: String) {
        if (_uiState.value.isSaving) return
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_FEED_NAME_CHARS) return
        beginSaving()
        val input = FeedInput(
            name = trimmed,
            kind = KIND_AGGREGATE,
            detail = detail
        )
        viewModelScope.launch {
            repository.create(input)
                .onSuccess { created ->
                    _uiState.update { state ->
                        state.copy(
                            isSaving = false,
                            error = null,
                            feeds = listOf(created.feed) + state.feeds.filterNot {
                                it.id == created.feed.id
                            },
                            revealedUrl = created.url,
                            revealedRotated = false
                        )
                    }
                    refreshAfterChange()
                }
                .onFailure { e ->
                    _uiState.update { it.copy(isSaving = false, error = e.toApiError()) }
                    // The server may have created the feed even though the answer was lost.
                    refreshAfterChange()
                }
        }
    }

    /** Rotates a feed: the old URL stops working and a new one is shown once. */
    fun rotate(feed: Feed) {
        if (_uiState.value.isSaving) return
        beginSaving()
        viewModelScope.launch {
            repository.rotate(feed.id)
                .onSuccess { rotated ->
                    _uiState.update { state ->
                        state.copy(
                            isSaving = false,
                            error = null,
                            feeds = listOf(rotated.feed) + state.feeds.filterNot {
                                it.id == feed.id || it.id == rotated.feed.id
                            },
                            revealedUrl = rotated.url,
                            revealedRotated = true
                        )
                    }
                    refreshAfterChange()
                }
                .onFailure { e ->
                    _uiState.update { it.copy(isSaving = false, error = e.toApiError()) }
                    // The old URL may already be dead and the new one lost.
                    refreshAfterChange()
                }
        }
    }

    /** Revokes one feed. A 404 means it is already gone (e.g. revoked elsewhere), so it is done. */
    fun revoke(feed: Feed) {
        if (_uiState.value.isSaving) return
        beginSaving()
        viewModelScope.launch {
            repository.revoke(feed.id)
                .onSuccess { removeRevoked(feed) }
                .onFailure { e ->
                    val error = e.toApiError()
                    if (error is ApiError.Client && error.code == HTTP_NOT_FOUND) {
                        removeRevoked(feed)
                    } else {
                        _uiState.update { it.copy(isSaving = false, error = error) }
                    }
                }
        }
    }

    /** Revokes every active feed and reports the server's count. */
    fun revokeAll() {
        if (_uiState.value.isSaving) return
        beginSaving()
        viewModelScope.launch {
            repository.revokeAll()
                .onSuccess { count ->
                    _uiState.update {
                        it.copy(
                            isSaving = false,
                            error = null,
                            feeds = emptyList(),
                            revokedAllCount = count
                        )
                    }
                    refreshAfterChange()
                }
                .onFailure { e ->
                    _uiState.update { it.copy(isSaving = false, error = e.toApiError()) }
                }
        }
    }

    /** Closes the one-time address dialog; the address cannot be shown again. */
    fun dismissRevealedUrl() {
        _uiState.update { it.copy(revealedUrl = null, revealedRotated = false) }
    }

    /** Clears a transient action error when the create form is opened or cancelled. */
    fun clearError() {
        _uiState.update { it.copy(error = null) }
    }

    private fun beginSaving() {
        _uiState.update {
            it.copy(isSaving = true, error = null, revokedAllCount = null)
        }
    }

    private fun removeRevoked(feed: Feed) {
        _uiState.update {
            it.copy(
                isSaving = false,
                error = null,
                feeds = it.feeds.filterNot { row -> row.id == feed.id }
            )
        }
        refreshAfterChange()
    }

    /**
     * Re-reads the server list after a change. The caller has already applied the
     * response locally, so a failed reload keeps the change visible; a newer list
     * answer never brings back a row a rotation or revoke has replaced.
     */
    private fun refreshAfterChange() {
        load()
    }

    private companion object {
        const val MAX_FEED_NAME_CHARS = 100
        const val HTTP_NOT_FOUND = 404
        const val KIND_AGGREGATE = "aggregate"
    }
}
