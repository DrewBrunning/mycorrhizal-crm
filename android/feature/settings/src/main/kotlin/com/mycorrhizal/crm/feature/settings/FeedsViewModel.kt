package com.mycorrhizal.crm.feature.settings

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.FeedRepository
import com.mycorrhizal.crm.model.network.Feed
import com.mycorrhizal.crm.model.network.FeedCreateResponse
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
    /** The list was read at least once; until then nothing may be changed. */
    val hasLoaded: Boolean = false,
    val isSaving: Boolean = false,
    /** A create or rotation is on its way; leaving now would lose the new address. */
    val isIssuing: Boolean = false,
    /** The last list load failed (cleared when a load starts or succeeds). */
    val loadError: ApiError? = null,
    /** A transient create/rotate/revoke/revoke-all error, shown and then cleared. */
    val error: ApiError? = null,
    /** The open create form; null while it is closed, so nothing typed outlives it. */
    val editor: FeedDraft? = null,
    /** A create or rotation whose address the user may never have received. */
    val unconfirmed: UnconfirmedFeed? = null,
    /** The one-time subscription address currently in the reveal dialog; never persisted. */
    val revealedUrl: String? = null,
    /** Whether [revealedUrl] came from a rotation, selecting the rotated-dialog title. */
    val revealedRotated: Boolean = false,
    /** The server's count from the last successful revoke-all. */
    val revokedAllCount: Int? = null
) {
    /** The address is a credential: logging the state must not print it. */
    override fun toString(): String = "FeedsUiState(feeds=$feeds, isLoading=$isLoading, " +
        "hasLoaded=$hasLoaded, isSaving=$isSaving, isIssuing=$isIssuing, loadError=$loadError, " +
        "error=$error, editor=$editor, unconfirmed=$unconfirmed, " +
        "revealedUrl=${revealedUrl?.let { "<redacted>" }}, revealedRotated=$revealedRotated, " +
        "revokedAllCount=$revokedAllCount)"
}

/** What is typed into the create form. */
data class FeedDraft(val name: String, val detail: String)

data class UnconfirmedFeed(val name: String, val rotated: Boolean)

/**
 * Private Atom feed management (issue #3902; ADR 0030), mirroring web's
 * `FeedsSettings.tsx`: list, create (aggregate feeds only), rotate, revoke and
 * revoke all. Create and rotate answers carry a one-time subscription URL; a
 * dialog reveal is the only place it is kept, and a lost answer re-reads the
 * list so the server-side result is still actionable. Revoking a feed that is
 * already gone (404) counts as done.
 *
 * While an address has not been confirmed as received, [savedState] holds the
 * feed's name (never the address), so a screen restored after the process died
 * can say which feed needs a new one.
 */
@HiltViewModel
class FeedsViewModel @Inject constructor(
    private val repository: FeedRepository,
    private val savedState: SavedStateHandle
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        FeedsUiState(
            unconfirmed = savedState.get<String>(KEY_NAME)?.let {
                UnconfirmedFeed(it, savedState.get<Boolean>(KEY_ROTATED) == true)
            }
        )
    )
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
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            hasLoaded = true,
                            feeds = list,
                            loadError = null
                        )
                    }
                }
                .onFailure { e ->
                    if (token != loadToken) return@onFailure
                    _uiState.update {
                        it.copy(isLoading = false, loadError = e.toApiError())
                    }
                }
        }
    }

    /** Opens the create form, prefilled with [defaultName] as on web. */
    fun openCreate(defaultName: String) {
        _uiState.update {
            it.copy(
                editor = FeedDraft(defaultName, DETAIL_HEADLINES),
                error = null,
                revokedAllCount = null
            )
        }
    }

    fun editDraft(draft: FeedDraft) {
        _uiState.update { state -> state.copy(editor = state.editor?.let { draft }) }
    }

    /** Closes the form and forgets what was typed; refused while its create is running. */
    fun closeCreate() {
        _uiState.update {
            if (it.isSaving) it else it.copy(editor = null, error = null)
        }
    }

    /**
     * Creates an aggregate feed. Sends once; a repeat tap before the answer is
     * ignored. The typed name is trimmed; over-100-character names are refused.
     */
    fun create(name: String, detail: String) {
        val state = _uiState.value
        if (state.isSaving || !state.hasLoaded) return
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_FEED_NAME_CHARS) return
        val input = FeedInput(name = trimmed, kind = KIND_AGGREGATE, detail = detail)
        issue(trimmed, rotated = false, replaces = null) { repository.create(input) }
    }

    /** Rotates a feed: the old URL stops working and a new one is shown once. */
    fun rotate(feed: Feed) {
        if (_uiState.value.isSaving) return
        issue(feed.name, rotated = true, replaces = feed.id) { repository.rotate(feed.id) }
    }

    /** Create and rotate: the two calls whose answer is the only copy of an address. */
    private fun issue(
        name: String,
        rotated: Boolean,
        replaces: String?,
        call: suspend () -> Result<FeedCreateResponse>
    ) {
        beginSaving()
        _uiState.update { it.copy(isIssuing = true) }
        savedState[KEY_NAME] = name
        savedState[KEY_ROTATED] = rotated
        viewModelScope.launch {
            call()
                .onSuccess { answer ->
                    _uiState.update { state ->
                        state.copy(
                            isSaving = false,
                            isIssuing = false,
                            error = null,
                            editor = null,
                            feeds = listOf(answer.feed) + state.feeds.filterNot {
                                it.id == replaces || it.id == answer.feed.id
                            },
                            revealedUrl = answer.url,
                            revealedRotated = rotated
                        )
                    }
                    refreshAfterChange()
                }
                .onFailure { e ->
                    val error = e.toApiError()
                    // Only a refusal proves that nothing changed. Otherwise the feed may
                    // exist, or the old address may be dead, and nobody has the new one.
                    val refused = error is ApiError.Client || error is ApiError.ArchivedProfile
                    if (refused) forgetIssued()
                    _uiState.update {
                        it.copy(
                            isSaving = false,
                            isIssuing = false,
                            error = error,
                            unconfirmed = if (refused) null else UnconfirmedFeed(name, rotated)
                        )
                    }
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
                        refreshAfterChange()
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
                    refreshAfterChange()
                }
        }
    }

    /** Closes the one-time address dialog; the address cannot be shown again. */
    fun dismissRevealedUrl() {
        forgetIssued()
        _uiState.update { it.copy(revealedUrl = null, revealedRotated = false) }
    }

    /** Clears a transient action error when the create form is opened or cancelled. */
    fun clearError() {
        _uiState.update { it.copy(error = null) }
    }

    private fun beginSaving() {
        forgetIssued()
        _uiState.update {
            it.copy(isSaving = true, error = null, unconfirmed = null, revokedAllCount = null)
        }
    }

    private fun forgetIssued() {
        savedState.remove<String>(KEY_NAME)
        savedState.remove<Boolean>(KEY_ROTATED)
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
        const val DETAIL_HEADLINES = "headlines"
        const val KEY_NAME = "unconfirmedFeedName"
        const val KEY_ROTATED = "unconfirmedFeedRotated"
    }
}
