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
import java.net.ConnectException
import java.net.UnknownHostException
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
    /** Every create or rotation whose address the user may never have received. */
    val unconfirmed: List<UnconfirmedFeed> = emptyList(),
    /** The one-time subscription address currently in the reveal dialog; never persisted. */
    val revealedUrl: String? = null,
    /** Whether [revealedUrl] came from a rotation, selecting the rotated-dialog title. */
    val revealedRotated: Boolean = false,
    /** The server's count from the last successful revoke-all. */
    val revokedAllCount: Int? = null
) {
    /** Whether [feeds] is the server's list as last asked, rather than possibly outdated. */
    val listIsCurrent: Boolean get() = hasLoaded && !isLoading && loadError == null

    /**
     * The warnings to show. One that no feed in a current list can mean is held back, not
     * dropped: the server may still finish the request, and the feed turns up later.
     */
    val warnings: List<UnconfirmedFeed>
        get() = if (listIsCurrent) unconfirmed.filter { feeds.any(it::couldBe) } else unconfirmed

    /** The address is a credential: logging the state must not print it. */
    override fun toString(): String = "FeedsUiState(feeds=$feeds, isLoading=$isLoading, " +
        "hasLoaded=$hasLoaded, isSaving=$isSaving, isIssuing=$isIssuing, loadError=$loadError, " +
        "error=$error, editor=$editor, unconfirmed=$unconfirmed, " +
        "revealedUrl=${revealedUrl?.let { "<redacted>" }}, revealedRotated=$revealedRotated, " +
        "revokedAllCount=$revokedAllCount)"
}

/** What is typed into the create form. */
data class FeedDraft(val name: String, val detail: String)

/**
 * A create or rotation without a definite answer. The feed it left behind is the one rotated
 * ([targetId], if the server never got the request) or a new one of the same name, not among
 * [knownIds].
 */
data class UnconfirmedFeed(
    val name: String,
    val rotated: Boolean,
    val targetId: String? = null,
    val knownIds: Set<String> = emptySet()
) {
    fun couldBe(feed: Feed): Boolean =
        feed.id == targetId || (feed.name == name && feed.id !in knownIds)
}

/**
 * The warnings that a successful rotation or revocation of the feed [id] deals with: a lost
 * rotation of that very feed, which the success shows never happened, and, while the list is
 * current, those that can only mean that feed.
 */
private fun FeedsUiState.settledBy(id: String): List<UnconfirmedFeed> {
    val only = listOf(id)
    return unconfirmed.filter { warning ->
        warning.targetId == id ||
            (listIsCurrent && feeds.filter(warning::couldBe).map { it.id } == only)
    }
}

private fun List<UnconfirmedFeed>.without(settled: List<UnconfirmedFeed>) =
    filterNot { warning -> settled.any { it === warning } }

/**
 * Private Atom feed management (issue #3902; ADR 0030), mirroring web's
 * `FeedsSettings.tsx`: list, create (aggregate feeds only), rotate, revoke and
 * revoke all. Create and rotate answers carry a one-time subscription URL; a
 * dialog reveal is the only place it is kept, and a lost answer re-reads the
 * list so the server-side result is still actionable. Revoking a feed that is
 * already gone (404) counts as done.
 *
 * A warning about a lost address stays until the one feed it can mean is rotated or
 * revoked, or all are revoked; a refused or unrelated action never drops it. A feed
 * whose address the app was given can never be the one a warning means.
 * [savedState] holds the warnings, and the request whose address is not yet saved
 * (names and ids, never an address), so they survive the process dying.
 */
@HiltViewModel
class FeedsViewModel @Inject constructor(
    private val repository: FeedRepository,
    private val savedState: SavedStateHandle
) : ViewModel() {

    private val _uiState = MutableStateFlow(FeedsUiState(unconfirmed = restored()))
    val uiState: StateFlow<FeedsUiState> = _uiState.asStateFlow()

    /** The create or rotation that is running, or whose address is still on screen. */
    private var pending: UnconfirmedFeed? = null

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
        val before = _uiState.value
        val settled = replaces?.let { before.settledBy(it) }.orEmpty()
        val attempt = UnconfirmedFeed(name, rotated, replaces, before.feeds.map { it.id }.toSet())
        beginSaving()
        _uiState.update { it.copy(isIssuing = true) }
        pending = attempt
        persist()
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
                            unconfirmed = state.unconfirmed.without(settled).map {
                                it.copy(knownIds = it.knownIds + answer.feed.id)
                            },
                            revealedUrl = answer.url,
                            revealedRotated = rotated
                        )
                    }
                    persist()
                    refreshAfterChange()
                }
                .onFailure { e ->
                    val error = e.toApiError()
                    // A refusal, or no connection at all, proves that this call changed
                    // nothing. Otherwise the feed may exist, or the old address may be
                    // dead, and nobody has the new one. A lost rotation replaces the
                    // warnings about the same feed.
                    val unchanged = error is ApiError.Client ||
                        error is ApiError.ArchivedProfile ||
                        error.neverSent()
                    pending = null
                    _uiState.update {
                        it.copy(
                            isSaving = false,
                            isIssuing = false,
                            error = error,
                            unconfirmed = if (unchanged) {
                                it.unconfirmed
                            } else {
                                it.unconfirmed.without(settled) + attempt
                            }
                        )
                    }
                    persist()
                    refreshAfterChange()
                }
        }
    }

    /** Revokes one feed. A 404 means it is already gone (e.g. revoked elsewhere), so it is done. */
    fun revoke(feed: Feed) {
        if (_uiState.value.isSaving) return
        val settled = _uiState.value.settledBy(feed.id)
        beginSaving()
        viewModelScope.launch {
            repository.revoke(feed.id)
                .onSuccess { removeRevoked(feed, settled) }
                .onFailure { e ->
                    val error = e.toApiError()
                    if (error is ApiError.Client && error.code == HTTP_NOT_FOUND) {
                        // Gone before this call, so an outdated row proves nothing.
                        removeRevoked(feed, settled = emptyList())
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
                    pending = null
                    _uiState.update {
                        it.copy(
                            isSaving = false,
                            error = null,
                            feeds = emptyList(),
                            unconfirmed = emptyList(),
                            revokedAllCount = count
                        )
                    }
                    persist()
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
        pending = null
        _uiState.update { it.copy(revealedUrl = null, revealedRotated = false) }
        persist()
    }

    /** Clears a transient action error when the create form is opened or cancelled. */
    fun clearError() {
        _uiState.update { it.copy(error = null) }
    }

    private fun beginSaving() {
        _uiState.update { it.copy(isSaving = true, error = null, revokedAllCount = null) }
    }

    private fun persist() {
        val open = _uiState.value.unconfirmed + listOfNotNull(pending)
        savedState[KEY_UNCONFIRMED] = ArrayList(
            open.map {
                ArrayList(
                    listOf(it.name, it.rotated.toString(), it.targetId.orEmpty()) + it.knownIds
                )
            }
        )
    }

    private fun restored(): List<UnconfirmedFeed> =
        savedState.get<ArrayList<ArrayList<String>>>(KEY_UNCONFIRMED).orEmpty().map { entry ->
            UnconfirmedFeed(
                name = entry[0],
                rotated = entry[1].toBoolean(),
                targetId = entry[2].ifEmpty { null },
                knownIds = entry.drop(ENTRY_FIELDS).toSet()
            )
        }

    /** The host was not found or refused the connection, so nothing was sent. */
    private fun ApiError.neverSent(): Boolean =
        this is ApiError.Network && (cause is UnknownHostException || cause is ConnectException)

    private fun removeRevoked(feed: Feed, settled: List<UnconfirmedFeed>) {
        _uiState.update {
            it.copy(
                isSaving = false,
                error = null,
                feeds = it.feeds.filterNot { row -> row.id == feed.id },
                unconfirmed = it.unconfirmed.without(settled)
            )
        }
        persist()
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
        const val KEY_UNCONFIRMED = "unconfirmedFeeds"

        /** Name, rotated and target id; the known ids follow. */
        const val ENTRY_FIELDS = 3
    }
}
