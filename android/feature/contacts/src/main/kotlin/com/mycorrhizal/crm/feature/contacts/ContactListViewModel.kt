package com.mycorrhizal.crm.feature.contacts

import android.annotation.SuppressLint
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.AppSettingsRepository
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.BulkOperationRepository
import com.mycorrhizal.crm.domain.repository.CircleRepository
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.TagRepository
import com.mycorrhizal.crm.model.network.BulkActions
import com.mycorrhizal.crm.model.network.BulkContactOperationInput
import com.mycorrhizal.crm.model.network.BulkOperationResult
import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.model.network.ContactCounts
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.model.network.CustomFieldMatch
import com.mycorrhizal.crm.model.network.SearchContactHit
import com.mycorrhizal.crm.model.network.SearchResult
import com.mycorrhizal.crm.model.network.Tag
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.foldApiError
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Issue #1762: the list's sort control. [apiSort]/[apiOrder] are the server's
 * cursor-order keys; [preferenceValue] is what survives a restart. */
enum class ContactSort(val preferenceValue: String, val apiSort: String, val apiOrder: String) {
    NAME(
        AppSettingsRepository.CONTACT_SORT_NAME,
        apiSort = "name",
        apiOrder = "asc"
    ),

    // The list contract has no last-interaction key; its most-recent-change
    // order (updated_at) is the closest available "recently contacted" order.
    RECENTLY_CONTACTED(
        AppSettingsRepository.CONTACT_SORT_RECENTLY_CONTACTED,
        apiSort = "updated_at",
        apiOrder = "desc"
    ),
    RECENTLY_ADDED(
        AppSettingsRepository.CONTACT_SORT_RECENTLY_ADDED,
        apiSort = "created_at",
        apiOrder = "desc"
    )
    ;

    companion object {
        fun fromPreference(value: String?): ContactSort =
            entries.firstOrNull { it.preferenceValue == value } ?: NAME
    }
}

data class PaginationState(
    val nextCursor: String? = null,
    val limit: Int = 50,
    val isLoadingMore: Boolean = false,
    val hasMore: Boolean = true
)

data class ContactListUiState(
    val contacts: List<ContactSummary> = emptyList(),
    val isLoading: Boolean = false,
    val error: ApiError? = null,
    /**
     * Issue #2629: the rows on screen are the offline mirror, served after the refresh failed
     * (cleared by the next successful load). Drives the shared "Showing saved data" banner.
     */
    val showingSavedData: Boolean = false,
    val searchQuery: String = "",
    val pagination: PaginationState = PaginationState(),
    /**
     * T87: cross-entity (notes/activities) matches for [searchQuery], from `GET /search`. Null
     * means "nothing to show" — no query, a query below the two-character gate, or the request
     * failed (offline: hide the section, don't error; see [loadCrossEntitySearch]'s doc comment).
     * Never routed through the local FTS4 cache — that mirror only covers cached contact rows.
     */
    val searchResult: SearchResult? = null,
    // M23: list-breadth state. Circle filter + archived toggle both narrow the same row set
    // the list already queries; the selection set is inline bulk-selection (web parity) so a
    // bulk action runs against exactly the contacts the user can see.
    val circles: List<Circle> = emptyList(),
    /** The circle NAME the list is filtered by (the backend's `?circle=` matches names), or null for all. */
    val circleFilter: String? = null,
    val includeArchived: Boolean = false,
    // Issue #212: the favorites-only lens, mirroring web's showFavorites
    // switch next to the archived one. Both are transient list filters that
    // narrow the same row set the list already queries.
    val includeFavorites: Boolean = false,
    // T103/#3258: "Has contact info" mirrors web's has_contact_info filter.
    val hasContactInfo: Boolean = false,
    /**
     * Issue #3258 (web #3255): All / Favorites / Has contact info totals for
     * the current search/circle/archive scope. Null means "show no numbers" —
     * offline, in flight, or after an error. Counts are online-only; there is
     * deliberately no local-mirror approximation.
     */
    val counts: ContactCounts? = null,
    val tags: List<Tag> = emptyList(),
    /**
     * The signed-in user's "Me" contact pointer (T90, `SessionState.selfContactVCardUid`) —
     * web parity for issue #831. Compared against each row's uid to render the "You" badge;
     * null until the session emits it or when no contact is currently marked.
     */
    val selfContactVCardUid: String? = null,
    /** Selected contact ids for inline bulk actions. Cleared whenever the visible set changes. */
    val selected: Set<Int> = emptySet(),
    val isBulkRunning: Boolean = false,
    val bulkResult: BulkOperationResult? = null,
    /** Issue #1762: name (default), recently contacted, or recently added. */
    val sort: ContactSort = ContactSort.NAME
) {
    /**
     * #2630: why each row matched the search (contact id -> reported fields), from the same
     * `GET /search` response as [searchResult]. Empty unless that response answers the query now
     * in the box: while a new query is debouncing the previous result is still held, and its
     * reasons would be wrong for the rows the new query returns.
     */
    fun matchedOnByContact(): Map<Int, List<String>> {
        val result = searchResult ?: return emptyMap()
        if (result.query?.trim() != searchQuery.trim()) return emptyMap()
        return result.matchedOnByContactId()
    }

    /**
     * The rows to render: the loaded [contacts], plus (#3647) contacts whose only match for the
     * current query is a custom-field value. `GET /contacts?search=` does not search those, so
     * without this a contact found that way — which `GET /search` reports with its match
     * label — was missing from the list entirely.
     *
     * Only displayable custom-field hits qualify (a secret match is never reported, a private
     * one is label-only), and only when the `/search` answer is for the query now in the box.
     * Each active filter must still hold for the hit; a circle filter cannot be checked against
     * a search hit, so it suppresses the extra rows. Under the name sort they are placed by
     * name; under the other sorts the server's order cannot be reproduced, so they follow the
     * loaded rows.
     */
    fun visibleContacts(): List<ContactSummary> {
        val extras = customFieldOnlyHits()
            .filter { hit ->
                (!includeFavorites || hit.isFavorite) &&
                    (
                        !hasContactInfo || !hit.primaryEmail.isNullOrBlank() ||
                            !hit.primaryPhone.isNullOrBlank()
                        )
            }
            .map { it.toSummary() }
        if (extras.isEmpty()) return contacts
        if (sort != ContactSort.NAME) return contacts + extras
        val merged = contacts.toMutableList()
        for (extra in extras.sortedBy { it.displayName.lowercase() }) {
            val at = merged.indexOfFirst {
                it.displayName.lowercase() >
                    extra.displayName.lowercase()
            }
            if (at < 0) merged.add(extra) else merged.add(at, extra)
        }
        return merged
    }

    /**
     * Issue #3734: the quick-filter totals for the chips. `GET /contacts/counts` searches the
     * same fields as `GET /contacts`, so it misses the custom-field-only hits [visibleContacts]
     * merges in and the chips would read 0 and disable while those rows are on screen. Add the
     * scope's custom-field-only hits to each total. The totals stay scope-wide regardless of the
     * active Favorites / Has-contact-info lens, matching the server's counts.
     */
    fun effectiveCounts(): ContactCounts? {
        val base = counts ?: return null
        val extras = customFieldOnlyHits()
        if (extras.isEmpty()) return base
        return ContactCounts(
            all = base.all + extras.size,
            favorites = base.favorites + extras.count { it.isFavorite },
            hasContactInfo = base.hasContactInfo + extras.count {
                !it.primaryEmail.isNullOrBlank() || !it.primaryPhone.isNullOrBlank()
            }
        )
    }

    /**
     * Displayable custom-field-only hits from the current `/search` answer that belong in the
     * list's scope (current query, circle, archive) and are not already loaded rows. The
     * quick-filter lens is applied by [visibleContacts]; [effectiveCounts] needs the scope-wide
     * set instead.
     */
    private fun customFieldOnlyHits(): List<SearchContactHit> {
        val result = searchResult ?: return emptyList()
        if (searchQuery.isBlank() || result.query?.trim() != searchQuery.trim()) return emptyList()
        if (circleFilter != null) return emptyList()
        val loaded = contacts.mapTo(HashSet()) { it.id }
        return result.contacts
            .filter { hit ->
                hit.id != 0 &&
                    hit.id !in loaded &&
                    hit.customFieldMatch() != null &&
                    (includeArchived || !hit.archived)
            }
            .distinctBy { it.id }
    }

    /** #3360: the custom field each row matched; same stale-query guard as [matchedOnByContact]. */
    fun customFieldMatchByContact(): Map<Int, CustomFieldMatch> {
        val result = searchResult ?: return emptyMap()
        if (result.query?.trim() != searchQuery.trim()) return emptyMap()
        return result.customFieldMatchByContactId()
    }
}

sealed interface ContactListEvent {
    data class NavigateToContact(val contactId: Int) : ContactListEvent
    data object ForceLogout : ContactListEvent
}

// The default `SavedStateHandle()` is for callers/tests without a deep link; Hilt always supplies one.
@HiltViewModel
@SuppressLint("VisibleForTests")
class ContactListViewModel @Inject constructor(
    private val contactRepository: ContactRepository,
    // T87: /search is cross-entity (notes + activities), not owned by any one repository —
    // DashboardViewModel injects ApiClient directly for the same reason (a composite endpoint
    // with no single-entity home).
    private val apiClient: ApiClient,
    // M23: circles feed the list's filter dropdown; the bulk-operation repository runs the
    // inline bulk actions (the same surface web's BulkActionsBar drives).
    private val circleRepository: CircleRepository,
    private val bulkOperationRepository: BulkOperationRepository,
    private val tagRepository: TagRepository,
    // T90 / issue #831: web parity for the "You" badge on the marked contact's row.
    private val authRepository: AuthRepository,
    // Issue #1762: the sort choice persists across launches.
    private val appSettingsRepository: AppSettingsRepository,
    // ADR 0029 §4 / issue #1269: `mycorrhizal://search?q=…` navigates to `contacts?search=…`.
    // Default so callers/tests that don't deep-link need not supply one.
    savedStateHandle: SavedStateHandle = SavedStateHandle()
) : ViewModel() {

    private val _uiState = MutableStateFlow(ContactListUiState())
    val uiState: StateFlow<ContactListUiState> = _uiState.asStateFlow()

    private val _events = Channel<ContactListEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    // The star bookkeeping is declared above init: its first load can reach it synchronously.

    /** A star the user set here; [settledAt] is [PENDING] until the server has answered. */
    private data class StarWrite(val isFavorite: Boolean, val settledAt: Int = PENDING)

    /** Advances each time a star toggle settles. */
    private var favoriteEpoch = 0
    private val starWrites = mutableMapOf<Int, StarWrite>()

    init {
        // Keep the list populated from the local cache even when the network
        // is unreachable (online-first with graceful offline degradation).
        viewModelScope.launch {
            contactRepository.observeContacts().collect { cached ->
                // Only surface cached rows when the live list is empty (i.e.
                // the fetch has not populated it yet) — never override fresh
                // network results with stale cache.
                //
                // M23: the Room mirror is the unfiltered whole table, so under
                // an active circle/archived/search filter it must not be
                // offered as the answer — showing an unfiltered page against a
                // circle filter would be silently wrong data.
                _uiState.update {
                    if (it.contacts.isEmpty() && !hasActiveFilter(
                            it
                        )
                    ) {
                        it.copy(contacts = cached)
                    } else {
                        it
                    }
                }
            }
        }
        viewModelScope.launch {
            authRepository.observeSession().collect { session ->
                _uiState.update { it.copy(selfContactVCardUid = session.selfContactVCardUid) }
            }
        }
        viewModelScope.launch {
            appSettingsRepository.contactSortPreference().collect { saved ->
                val next = ContactSort.fromPreference(saved)
                if (next != _uiState.value.sort) {
                    _uiState.update { it.copy(sort = next, selected = emptySet()) }
                    loadContacts()
                }
            }
        }
        loadCircles()
        loadTags()
        // A deep-link search prefills the field through the same path typing does (scoped
        // GET /search + FTS mirror run); it never auto-opens a result.
        val deepLinkSearch = savedStateHandle.get<String>(SEARCH_ARG)?.takeIf { it.isNotBlank() }
        if (deepLinkSearch != null) onSearchQueryChange(deepLinkSearch) else loadContacts()
        // Issue #959: reconcile the offline mirror with the T17 change feed so a
        // contact deleted on another client (a tombstone no browse page carries)
        // stops being served from the cache. Best-effort and non-blocking: the
        // live list above renders from the network response, and an offline
        // failure just leaves the last-known mirror in place.
        viewModelScope.launch { contactRepository.syncContacts() }
    }

    /**
     * Mirrors the server's list filters over a cached row (issue #2067): archived rows are
     * hidden unless requested, favorites narrows to starred rows, and a circle keeps only
     * members. The search text is applied by `searchLocal` itself.
     */
    private fun ContactSummary.matchesOfflineFilters(f: ContactListUiState): Boolean {
        val hasContactInfo = !primaryEmail.isNullOrBlank() || !primaryPhone.isNullOrBlank()
        return (f.includeArchived || !archived) &&
            (!f.includeFavorites || isFavorite) &&
            (!f.hasContactInfo || hasContactInfo) &&
            (f.circleFilter == null || circles.orEmpty().contains(f.circleFilter))
    }

    private fun hasActiveFilter(state: ContactListUiState): Boolean =
        state.circleFilter != null || state.includeArchived || state.includeFavorites ||
            state.hasContactInfo || state.searchQuery.isNotBlank()

    private var loadJob: Job? = null
    private var nextPageJob: Job? = null
    private var countsJob: Job? = null

    /**
     * Cancel-and-restart, not a reentrancy guard that drops the new call: this method has
     * several independent triggers that can legitimately land close together (ViewModel init,
     * ContactListScreen's ON_RESUME hook, a filter toggle, and the debounced search below), and
     * an in-flight fetch from an earlier trigger being superseded by a newer one (e.g. a search
     * query arriving) is the common case, not a bug to swallow.
     *
     * A prior `if (state.isLoading) return` guard here silently dropped the newer call whenever
     * it landed while an older one was still in flight, leaving the list showing whatever the
     * older (now stale) request's filters produced — with nothing left to ever retry the newer
     * one. That is the root cause behind the intermittent Android E2E flake in
     * ArchiveDeleteAuditTest: `searchFor()` right after `navigateViaDrawer("Contacts")` can race
     * the screen's own initial/ON_RESUME load, and on a slow CI emulator the debounced search's
     * `loadContacts()` call would occasionally lose that race and get dropped, leaving the
     * unfiltered (and possibly not-containing-the-new-contact) page on screen instead — the
     * same `waitForText` that flaked, always polling for a state that no code was ever going to
     * produce. Cancelling the older job and always running the latest request (the same
     * last-write-wins idiom [onSearchQueryChange] already uses for `searchJob`) means the UI
     * always converges to the most recently requested filters instead of silently stalling.
     */
    fun loadContacts(keepItems: Boolean = false) {
        loadJob?.cancel()
        // A page-2 request for the previous filters must not land on top of this
        // load's results: it would append rows of the old query (and, where they
        // overlap the new results, duplicate ids — a LazyColumn crash, "Key … was
        // already used", seen in CrossTaskIntentE2eTest). Cancel it and clear its
        // in-flight flag so the new list can paginate.
        nextPageJob?.cancel()
        loadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    error = null,
                    contacts = if (keepItems) it.contacts else emptyList(),
                    pagination = it.pagination.copy(isLoadingMore = false)
                )
            }
            val request = _uiState.value
            val epochAtStart = favoriteEpoch
            loadCounts()
            val page = contactRepository.listContacts(
                cursor = null,
                limit = request.pagination.limit,
                search = request.searchQuery.takeIf { it.isNotBlank() },
                circle = request.circleFilter,
                includeArchived = request.includeArchived.takeIf { it },
                favorites = request.includeFavorites.takeIf { it },
                hasContactInfo = request.hasContactInfo.takeIf { it },
                sort = request.sort.apiSort,
                order = request.sort.apiOrder
            )
            var failed = false
            page.foldApiError(
                onSuccess = { result ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            showingSavedData = false,
                            contacts = result.contacts.withRecentStars(epochAtStart, request),
                            pagination = it.pagination.copy(
                                nextCursor = result.nextCursor,
                                isLoadingMore = false,
                                hasMore = !result.nextCursor.isNullOrEmpty()
                            )
                        )
                    }
                },
                onError = { error ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            contacts = if (it.contacts.isEmpty()) {
                                // Fall back to the Room cache so offline list view still works.
                                // A search query matches locally via the FTS mirror (Phase 2 item 13).
                                emptyList()
                            } else {
                                it.contacts
                            },
                            error = error
                        )
                    }
                    handleAuthError(error)
                    failed = true
                }
            )
            if (failed) {
                // Surface cached rows for the request's own filters so the offline list isn't
                // blank. Runs inside this load's coroutine (not a detached launch), so a newer
                // load cancels it and a stale fallback can never overwrite a newer result.
                val cached = contactRepository.searchLocal(request.searchQuery)
                    .filter { it.matchesOfflineFilters(request) }
                _uiState.update {
                    if (cached.isNotEmpty()) {
                        it.copy(contacts = cached, showingSavedData = true)
                    } else {
                        it.copy(showingSavedData = false)
                    }
                }
            }
        }
    }

    /**
     * Issue #3258: fetch the three quick-filter totals for the current
     * search/circle/archive scope. Cancelling the previous job is the
     * stale-response guard — a slow response for an older query can never
     * overwrite the newer scope. A failure clears the counts (no numbers),
     * matching web's loading/error behaviour; it never surfaces as a list
     * error of its own.
     */
    private fun loadCounts() {
        countsJob?.cancel()
        val scope = _uiState.value
        countsJob = viewModelScope.launch {
            _uiState.update { it.copy(counts = null) }
            contactRepository.getContactCounts(
                search = scope.searchQuery.takeIf { it.isNotBlank() },
                circle = scope.circleFilter,
                includeArchived = scope.includeArchived.takeIf { it }
            ).foldApiError(
                onSuccess = { counts -> _uiState.update { it.copy(counts = counts) } },
                onError = { _uiState.update { it.copy(counts = null) } }
            )
        }
    }

    /** Pull-to-refresh: reloads the first page while keeping the current rows visible. */
    fun refresh() = loadContacts(keepItems = true)

    fun loadNextPage() {
        val state = _uiState.value
        if (state.isLoading || state.pagination.isLoadingMore || !state.pagination.hasMore) return
        _uiState.update { it.copy(pagination = it.pagination.copy(isLoadingMore = true)) }
        nextPageJob = viewModelScope.launch {
            val epochAtStart = favoriteEpoch
            val page = contactRepository.listContacts(
                cursor = state.pagination.nextCursor,
                limit = state.pagination.limit,
                search = state.searchQuery.takeIf { it.isNotBlank() },
                circle = state.circleFilter,
                includeArchived = state.includeArchived.takeIf { it },
                favorites = state.includeFavorites.takeIf { it },
                hasContactInfo = state.hasContactInfo.takeIf { it },
                sort = state.sort.apiSort,
                order = state.sort.apiOrder
            )
            page.foldApiError(
                onSuccess = { result ->
                    _uiState.update {
                        // Keyset pagination can re-serve a row whose sort key changed
                        // between the two page fetches; the list is keyed by id, so a
                        // repeat must be dropped rather than rendered twice.
                        val seen = it.contacts.mapTo(HashSet()) { c -> c.id }
                        val fresh = result.contacts.withRecentStars(epochAtStart, state)
                        it.copy(
                            contacts = it.contacts + fresh.filter { c -> seen.add(c.id) },
                            pagination = it.pagination.copy(
                                nextCursor = result.nextCursor,
                                isLoadingMore = false,
                                hasMore = !result.nextCursor.isNullOrEmpty()
                            )
                        )
                    }
                },
                onError = { error ->
                    _uiState.update {
                        it.copy(
                            pagination = it.pagination.copy(isLoadingMore = false),
                            error = error
                        )
                    }
                    handleAuthError(error)
                }
            )
        }
    }

    private fun loadCircles() {
        viewModelScope.launch {
            circleRepository.list().foldApiError(
                onSuccess = { circles -> _uiState.update { it.copy(circles = circles) } },
                onError = {
                    /* The dropdown just shows "All circles"; the list's own error already surfaces. */
                }
            )
        }
    }

    private fun loadTags() {
        viewModelScope.launch {
            tagRepository.list().foldApiError(
                onSuccess = { tags -> _uiState.update { it.copy(tags = tags) } },
                onError = {
                    /* The picker just shows empty; the list's own error already surfaces. */
                }
            )
        }
    }

    // --- Issue #1762: sort ---------------------------------------------------

    /** Changes the sort, clears the current selection (the visible set changes), and persists it. */
    fun onSortChange(sort: ContactSort) {
        if (sort == _uiState.value.sort) return
        _uiState.update { it.copy(sort = sort, selected = emptySet()) }
        viewModelScope.launch {
            appSettingsRepository.setContactSortPreference(sort.preferenceValue)
        }
        loadContacts()
    }

    // --- M23: filters -------------------------------------------------------

    /** M23: selecting a circle narrows the list; a null/blank choice resets to all. */
    fun onCircleFilterChange(circleName: String?) {
        val next = circleName?.takeIf { it.isNotBlank() }
        if (next == _uiState.value.circleFilter) return
        // A stale selection lets a bulk action (including delete) run against
        // contacts the user can no longer see — web clears it deliberately
        // (ContactsPage.tsx) and so must we (M23 test case 3).
        _uiState.update { it.copy(circleFilter = next, selected = emptySet()) }
        loadContacts()
    }

    /** M23: toggling the archived switch widens/narrows the row set; same selection-clearing rule. */
    fun onIncludeArchivedChange(include: Boolean) {
        if (include == _uiState.value.includeArchived) return
        _uiState.update { it.copy(includeArchived = include, selected = emptySet()) }
        loadContacts()
    }

    /** Issue #212: the favorites-only lens, mirroring [onIncludeArchivedChange] — selection-clearing included. */
    fun onIncludeFavoritesChange(include: Boolean) {
        if (include == _uiState.value.includeFavorites) return
        _uiState.update { it.copy(includeFavorites = include, selected = emptySet()) }
        loadContacts()
    }

    /** T103/#3258: the "Has contact info" lens (web #1788 parity). */
    fun onHasContactInfoChange(include: Boolean) {
        if (include == _uiState.value.hasContactInfo) return
        _uiState.update { it.copy(hasContactInfo = include, selected = emptySet()) }
        loadContacts()
    }

    // --- Issue #212: favorite toggle ----------------------------------------

    /**
     * Issue #4166: a page requested before a star toggle settled (under way, or
     * answered before the server committed it) carries the old flag and must not
     * undo the star. A page requested afterwards is the server's truth. The same
     * rule as [ContactDetailViewModel]'s favorite epoch (issue #1567), per row.
     */
    private fun List<ContactSummary>.withRecentStars(
        epochAtStart: Int,
        request: ContactListUiState
    ): List<ContactSummary> = mapNotNull { row ->
        val write = starWrites[row.id]?.takeIf { it.settledAt > epochAtStart }
        when {
            write == null -> row

            // Unfavorited and confirmed: it no longer belongs on a favorites page.
            request.includeFavorites && !write.isFavorite && write.settledAt != PENDING -> null

            else -> row.copy(isFavorite = write.isFavorite)
        }
    }

    /** Records how [pending] turned out, unless a later toggle of the same row replaced it. */
    private fun settleStar(id: Int, pending: StarWrite, isFavorite: Boolean) {
        if (starWrites[id] === pending) starWrites[id] = StarWrite(isFavorite, ++favoriteEpoch)
    }

    /**
     * Toggles a single row's favorite flag, mirroring web's
     * ContactsPage.handleToggleFavorite. The optimistic flip keeps the star
     * responsive; on failure it rolls back and surfaces the error so the icon
     * can never silently disagree with the database. Under the
     * favorites-only lens, unfavoriting removes the row from the view (it no
     * longer matches the filter) rather than leaving an empty star behind.
     */
    fun toggleFavorite(contact: ContactSummary) {
        val wasFavorite = contact.isFavorite
        val pending = StarWrite(!wasFavorite)
        starWrites[contact.id] = pending
        viewModelScope.launch {
            _uiState.update { state ->
                state.copy(
                    contacts = state.contacts.map {
                        if (it.id == contact.id) it.copy(isFavorite = !wasFavorite) else it
                    }
                )
            }
            val result = if (wasFavorite) {
                contactRepository.unfavoriteContact(contact.id)
            } else {
                contactRepository.favoriteContact(contact.id)
            }
            result.foldApiError(
                onSuccess = {
                    settleStar(contact.id, pending, !wasFavorite)
                    if (_uiState.value.includeFavorites && wasFavorite) {
                        _uiState.update { state ->
                            state.copy(contacts = state.contacts.filterNot { it.id == contact.id })
                        }
                    }
                    // The All/Favorites totals change with the star.
                    loadCounts()
                },
                onError = { error ->
                    settleStar(contact.id, pending, wasFavorite)
                    _uiState.update { state ->
                        state.copy(
                            contacts = state.contacts.map {
                                if (it.id == contact.id) it.copy(isFavorite = wasFavorite) else it
                            },
                            error = error
                        )
                    }
                    handleAuthError(error)
                }
            )
        }
    }

    // --- M23: inline bulk selection ------------------------------------------

    fun toggleSelection(id: Int) {
        _uiState.update { state ->
            val next = state.selected.toMutableSet()
            if (!next.add(id)) next.remove(id)
            state.copy(selected = next)
        }
    }

    /** Select all currently-loaded rows (web's BulkActionsBar "select all" is page-scoped too). */
    fun toggleSelectAll() {
        _uiState.update { state ->
            val loaded = state.contacts.map { it.id }
            if (state.contacts.isNotEmpty() && state.selected.containsAll(loaded)) {
                state.copy(selected = emptySet())
            } else {
                state.copy(selected = state.selected + loaded)
            }
        }
    }

    /** Runs a bulk action over the current selection; clears it on success and reloads. */
    fun runBulkAction(action: String, circleId: String? = null, tagId: String? = null) {
        runBulk { uids ->
            BulkContactOperationInput(
                action = action,
                vcardUids = uids,
                circleId = circleId,
                tagId = tagId
            )
        }
    }

    /**
     * Issue #2140: `update_fields` over the selection. Only non-blank [values] (trimmed) and
     * [clear] keys are sent; a key in both is a clear (the server rejects overlap with a 400).
     */
    fun runBulkFieldEdit(values: Map<String, String>, clear: Set<String>) {
        val set = values
            .mapValues { it.value.trim() }
            .filter { (key, value) -> value.isNotEmpty() && key !in clear }
        if (set.isEmpty() && clear.isEmpty()) return
        runBulk { uids ->
            BulkContactOperationInput(
                action = BulkActions.UPDATE_FIELDS,
                vcardUids = uids,
                set = set.ifEmpty { null },
                clear = clear.toList().ifEmpty { null }
            )
        }
    }

    private fun runBulk(buildInput: (List<String>) -> BulkContactOperationInput) {
        val uids = selectedUids()
        if (uids.isEmpty() || _uiState.value.isBulkRunning) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBulkRunning = true, error = null, bulkResult = null) }
            bulkOperationRepository.run(buildInput(uids)).foldApiError(
                onSuccess = { result ->
                    _uiState.update {
                        it.copy(isBulkRunning = false, bulkResult = result, selected = emptySet())
                    }
                    loadContacts()
                    loadCircles()
                    loadTags()
                },
                onError = { error ->
                    _uiState.update { it.copy(isBulkRunning = false, error = error) }
                    handleAuthError(error)
                }
            )
        }
    }

    private fun selectedUids(): List<String> {
        val selectedIds = _uiState.value.selected
        return _uiState.value.contacts.filter { it.id in selectedIds }.mapNotNull { it.uid }
    }

    private var searchJob: Job? = null

    fun onSearchQueryChange(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        // Debounce keystrokes so a fast typist doesn't fire one request per
        // character; also reload immediately when cleared.
        //
        // T87: the cross-entity search shares this same debounce/cancellation rather than
        // running its own timer — a second independent debounce is the specific way this trap
        // was flagged to break (rapid typing firing two out-of-order request streams).
        //
        // M23: a search change swaps the visible set, so it clears selection just like the
        // circle/archived filters (web's selection-clearing effect lists searchQuery first).
        _uiState.update { it.copy(selected = emptySet()) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            if (query.isBlank()) {
                _uiState.update { it.copy(searchResult = null) }
                loadContacts()
            } else {
                delay(SEARCH_DEBOUNCE_MS)
                loadContacts()
                loadCrossEntitySearch(query)
            }
        }
    }

    /**
     * T87: notes/activities matches for [query] from `GET /search`, rendered as a collapsed
     * section below the contact list. Two deliberate decisions:
     * - **Client-side two-character gate**, matching the backend's own rather than relying on
     *   it alone — a one-character query fires no request at all.
     * - **Offline hides the section, never errors.** `/search` has no local mirror (unlike the
     *   contact list, which falls back to the Room FTS4 cache) — any failure, not just a
     *   connectivity one, just clears [ContactListUiState.searchResult]. This is a structural
     *   guarantee, not a tested one: this function never writes [ContactListUiState.error] at
     *   all, on either branch, so it cannot show its own error surface by construction. (A
     *   runtime assertion that it stays null after a failure here is not reliable — `loadContacts`
     *   unconditionally resets `error` at the very start of its own next run, in the same tick,
     *   which would mask a regression here regardless of assertion placement.)
     */
    private suspend fun loadCrossEntitySearch(query: String) {
        if (query.trim().length < 2) {
            _uiState.update { it.copy(searchResult = null) }
            return
        }
        val result = apiClient.search(query)
        result.foldApiError(
            onSuccess = { search -> _uiState.update { it.copy(searchResult = search) } },
            onError = { _uiState.update { it.copy(searchResult = null) } }
        )
    }

    fun onContactClick(contactId: Int) {
        viewModelScope.launch { _events.send(ContactListEvent.NavigateToContact(contactId)) }
    }

    fun onErrorShown() {
        _uiState.update { it.copy(error = null) }
    }

    fun onBulkResultShown() {
        _uiState.update { it.copy(bulkResult = null) }
    }

    private fun handleAuthError(error: ApiError) {
        if (error is ApiError.Client && error.code == 401) {
            viewModelScope.launch { _events.send(ContactListEvent.ForceLogout) }
        }
    }

    companion object {
        private const val SEARCH_DEBOUNCE_MS = 300L

        /** [StarWrite.settledAt] while the toggle is still unanswered. */
        private const val PENDING = Int.MAX_VALUE

        /** Nav-argument name of the `contacts?search={search}` route (issue #1269). */
        const val SEARCH_ARG = "search"
    }
}
