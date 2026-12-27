package com.mycorrhizal.crm.feature.timelineentities

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.ActivityRepository
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.ConversationAgendaRepository
import com.mycorrhizal.crm.domain.repository.GiftRepository
import com.mycorrhizal.crm.domain.repository.LifeEventRepository
import com.mycorrhizal.crm.domain.repository.PreferenceRepository
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.model.network.ConversationAgenda
import com.mycorrhizal.crm.model.network.ConversationAgendaInput
import com.mycorrhizal.crm.model.network.Gift
import com.mycorrhizal.crm.model.network.GiftInput
import com.mycorrhizal.crm.model.network.GiftStatuses
import com.mycorrhizal.crm.model.network.LifeEvent
import com.mycorrhizal.crm.model.network.LifeEventInput
import com.mycorrhizal.crm.model.network.PartialDate
import com.mycorrhizal.crm.model.network.Preference
import com.mycorrhizal.crm.model.network.PreferenceInput
import com.mycorrhizal.crm.model.network.PreferenceSensitivities
import com.mycorrhizal.crm.model.registry.PreferenceCategory
import com.mycorrhizal.crm.model.registry.PreferenceSection
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.foldApiError
import com.mycorrhizal.crm.network.toApiError
import com.mycorrhizal.crm.ui.R
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Resolves a contact's numeric id to its VCardUID (the graph/entity_id
 * invariant), shared by the four timeline-entity ViewModels.
 */
class ContactUidResolver(private val contactRepository: ContactRepository) {
    /**
     * The contact's VCardUID: `success(null)` when the contact loaded without one, and a
     * `failure` when the fetch itself failed (offline, 404, server error), which says nothing
     * about the UID and must not be reported as "no VCard UID".
     */
    suspend fun resolve(contactId: Int): Result<String?> =
        contactRepository.getContact(contactId).map { it.vcardUid }
}

data class EntityItem(
    val id: String,
    val label: String,
    val url: String? = null,
    /** Optional list-grouping key (e.g. "open"/"discussed", "food_drink"/"media"/"other"). */
    val sectionKey: String? = null,
    /**
     * Issue #1755: when set, the UI renders [labelToken] through the localized label for
     * [labelFamily] (plus [labelDetail]) instead of the raw-English [label], which stays as
     * the non-localized fallback.
     */
    val labelFamily: EntityLabelFamily? = null,
    val labelToken: String? = null,
    val labelDetail: String? = null,
    /** #2942: a preference's disposition key; the UI localizes it and joins it with " · ". */
    val labelKey: String? = null
)

enum class EntityLabelFamily { LIFE_EVENT, PREFERENCE }

data class EntityListUiState(
    val entityId: String = "",
    val items: List<EntityItem> = emptyList(),
    val isLoading: Boolean = false,
    val error: ApiError? = null,
    @StringRes val errorRes: Int? = null,
    /** Issue #2629: a failed contact fetch (nothing to list): ErrorState + Retry. */
    val loadError: ApiError? = null,
    val deletingId: String? = null,
    /** ADR 0008 (issue #1665): a life-event write was rejected with 412 (changed elsewhere). */
    val conflict: EntityConflict? = null,
    /** ADR 0048: the list came from the offline mirror (gifts today); shows SavedDataBanner. */
    val showingSavedData: Boolean = false,
    val lastSyncedAt: String? = null
)

/**
 * Issue #4206: a successful delete clears the in-flight flag and drops the row in one update,
 * so it cannot be deleted again while the list reloads.
 */
private fun EntityListUiState.withoutDeleted(id: String): EntityListUiState =
    copy(deletingId = null, items = items.filterNot { it.id == id })

/** Which write a 412 rejected — picks the conflict dialog's wording. */
enum class EntityConflict { EDIT, DELETE }

// --- M18 form-data carriers. Each mirrors the fields its dialog now models;
// update() builds the full-overwrite input from these, so every field the form
// DOESN'T show is still carried forward from the loaded entity. ---

data class LifeEventFormData(
    val type: String = "",
    /** null = uncategorized (the legacy sentinel); never the sentinel string itself. */
    val category: String? = null,
    val description: String = "",
    val date: PartialDate? = null,
    val relatedEntityIds: List<String> = emptyList(),
    val remind: Boolean = false
)

data class GiftFormData(
    val status: String = GiftStatuses.IDEA,
    val description: String = "",
    val url: String? = null,
    val notes: String? = null,
    val occasion: String? = null,
    /** Local `YYYY-MM-DD`; converted to a UTC ISO instant on save. */
    val date: String? = null,
    val valueCents: Long? = null,
    val currency: String? = null,
    val lifeEventId: String? = null,
    val activityId: Int? = null
)

data class PreferenceFormData(
    val category: String,
    val key: String? = null,
    val value: String,
    /** Proficiency level for hobby/skill categories (issue #246); null when
     * none is recorded or the category doesn't support one. */
    val level: String? = null,
    val notes: String? = null,
    val sensitivity: String = PreferenceSensitivities.NORMAL
)

/**
 * Gift `YYYY-MM-DD` -> the wire value: that calendar day at `00:00:00Z`. A gift
 * date is a calendar day (ADR 0015's 2026-10-23 amendment), stored exactly
 * like an activity date, so the picked day survives every time zone. It used
 * to be the day's local midnight, which the server's calendar-day reading
 * shifted to the previous day east of UTC.
 */
fun giftDateToIso(date: String): String? {
    val normalized = date.trim()
    if (normalized.isBlank()) return null
    return runCatching { LocalDate.parse(normalized) }
        .getOrNull()
        ?.let { "${it}T00:00:00Z" }
}

/**
 * Stored gift date -> the `YYYY-MM-DD` it denotes. A UTC-midnight value is a
 * calendar day and its UTC date is the day (converting it into the device zone
 * would show the previous day west of UTC). Any other instant is a legacy
 * value written before the server normalized gift dates, which was the picked
 * day's local midnight, so it is read in [zone].
 */
fun giftDateFromIso(iso: String?, zone: ZoneId = ZoneId.systemDefault()): String {
    if (iso.isNullOrBlank()) return ""
    return runCatching {
        val utc = Instant.parse(iso).atOffset(ZoneOffset.UTC)
        if (utc.toLocalTime() == LocalTime.MIDNIGHT) {
            utc.toLocalDate().toString()
        } else {
            Instant.parse(iso).atZone(zone).toLocalDate().toString()
        }
    }.getOrDefault("")
}

/**
 * "Mark given" with no date: the device's local today as a gift date (that day
 * at `00:00:00Z`). The UTC date of now would be tomorrow on a west-of-UTC
 * evening. [now] and [zone] are parameters for tests.
 */
fun giftTodayIso(now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String =
    "${now.atZone(zone).toLocalDate()}T00:00:00Z"

// ---------------------------------------------------------------------------
// Life events
// ---------------------------------------------------------------------------

@HiltViewModel
class LifeEventsViewModel @Inject constructor(
    private val lifeEventRepository: LifeEventRepository,
    private val contactRepository: ContactRepository,
    savedStateHandle: SavedStateHandle
) : ViewModel() {
    private val resolver = ContactUidResolver(contactRepository)
    private val contactId: Int = (savedStateHandle["contactId"] as? Int) ?: 0
    private val _uiState = MutableStateFlow(EntityListUiState())
    val uiState: StateFlow<EntityListUiState> = _uiState.asStateFlow()

    private var loaded: List<LifeEvent> = emptyList()

    // M18: related-contact search + selection for the life-event form.
    private val _relatedSearchQuery = MutableStateFlow("")
    val relatedSearchQuery: StateFlow<String> = _relatedSearchQuery.asStateFlow()
    private val _relatedSearchResults = MutableStateFlow<List<ContactSummary>>(emptyList())
    val relatedSearchResults: StateFlow<List<ContactSummary>> = _relatedSearchResults.asStateFlow()
    private val _relatedSearchLoading = MutableStateFlow(false)
    val relatedSearchLoading: StateFlow<Boolean> = _relatedSearchLoading.asStateFlow()

    /** The currently selected related contacts (the form's multi-select value). */
    private val _relatedContacts = MutableStateFlow<List<ContactSummary>>(emptyList())
    val relatedContacts: StateFlow<List<ContactSummary>> = _relatedContacts.asStateFlow()

    private var relatedSearchJob: Job? = null

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    error = null,
                    errorRes = null,
                    loadError = null
                )
            }
            val resolved = resolver.resolve(contactId)
            resolved.exceptionOrNull()?.let { failure ->
                _uiState.update { it.copy(isLoading = false, loadError = failure.toApiError()) }
                return@launch
            }
            val uid = resolved.getOrNull()
            if (uid.isNullOrBlank()) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorRes = R.string.entities_error_no_vcard_uid,
                        error = null
                    )
                }
                return@launch
            }
            _uiState.update { it.copy(entityId = uid) }
            lifeEventRepository.listForContact(uid).foldApiError(
                onSuccess = { items ->
                    loaded = items
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            items = items.map { e ->
                                EntityItem(
                                    e.id,
                                    lifeEventLabel(e),
                                    labelFamily = EntityLabelFamily.LIFE_EVENT,
                                    labelToken = e.type?.takeIf { it.isNotBlank() },
                                    labelDetail = e.description?.takeIf { it.isNotBlank() }
                                )
                            }
                        )
                    }
                },
                onError = { error ->
                    // #2938: nothing loaded yet = ErrorState + Retry; with a list already on
                    // screen keep it and report the failed refresh as a snackbar.
                    _uiState.update {
                        if (it.items.isEmpty()) {
                            it.copy(isLoading = false, loadError = error, error = null)
                        } else {
                            it.copy(isLoading = false, error = error)
                        }
                    }
                }
            )
        }
    }

    fun findById(id: String): LifeEvent? = loaded.find { it.id == id }

    // Which form the related-contact selection belongs to (an item id, or NEW_FORM_KEY).
    // The full-screen form (issue #1773) survives rotation, and its LaunchedEffect runs
    // again on the recreated composition; without this the second call would reset the
    // contacts the user had already added. A new ViewModel (process death) starts at
    // null, so a restored edit form re-resolves the item's saved contacts.
    private var relatedOpenedFor: String? = null

    /** Resolves the edit form's initial related contacts for display. */
    fun onDialogOpened(initial: LifeEvent?) {
        val key = initial?.id ?: NEW_FORM_KEY
        if (key == relatedOpenedFor) return
        relatedOpenedFor = key
        val uids = initial?.relatedEntityIds.orEmpty().filter { it.isNotBlank() }
        if (uids.isEmpty()) {
            _relatedContacts.value = emptyList()
            return
        }
        viewModelScope.launch {
            contactRepository.resolveByUid(uids).onSuccess { resolved ->
                _relatedContacts.value = uids.mapNotNull { resolved[it] }
            }
        }
    }

    fun searchRelated(query: String) {
        _relatedSearchQuery.value = query
        relatedSearchJob?.cancel()
        if (query.isBlank()) {
            _relatedSearchResults.value = emptyList()
            _relatedSearchLoading.value = false
            return
        }
        relatedSearchJob = viewModelScope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            _relatedSearchLoading.value = true
            contactRepository.listContacts(search = query, limit = 25).fold(
                onSuccess = { page ->
                    val selected = _relatedContacts.value.map { it.uid }.toSet()
                    _relatedSearchResults.value =
                        page.contacts.filter { c -> c.uid != null && c.uid !in selected }
                    _relatedSearchLoading.value = false
                },
                onFailure = {
                    _relatedSearchResults.value = emptyList()
                    _relatedSearchLoading.value = false
                }
            )
        }
    }

    fun addRelated(contact: ContactSummary) {
        if (contact.uid == null) return
        _relatedContacts.value = _relatedContacts.value + contact
        _relatedSearchQuery.value = ""
        _relatedSearchResults.value = emptyList()
    }

    fun removeRelated(uid: String) {
        _relatedContacts.value = _relatedContacts.value.filterNot { it.uid == uid }
    }

    fun clearRelatedSearch() {
        relatedSearchJob?.cancel()
        _relatedSearchQuery.value = ""
        _relatedSearchResults.value = emptyList()
        _relatedSearchLoading.value = false
    }

    /** The form was saved or left: the next one starts its related contacts afresh. */
    fun onFormClosed() {
        clearRelatedSearch()
        relatedOpenedFor = null
    }

    fun create(form: LifeEventFormData) {
        val uid = _uiState.value.entityId
        if (uid.isBlank() || form.type.isBlank()) return
        viewModelScope.launch {
            lifeEventRepository.create(form.toInput(uid)).foldApiError(
                onSuccess = { load() },
                onError = { e -> _uiState.update { it.copy(error = e) } }
            )
        }
    }

    // UpdateLifeEvent (life_event_controller.go) is a full overwrite of every
    // field from the input — so source (which the form never edits) must be
    // carried forward from `original`, while the now-editable fields come
    // straight from the form (an emptied optional persists as cleared).
    fun update(original: LifeEvent, form: LifeEventFormData) {
        if (form.type.isBlank()) return
        viewModelScope.launch {
            lifeEventRepository.update(
                original.id,
                form.toInput(original.entityId).copy(source = original.source),
                original.revision
            ).foldApiError(
                onSuccess = { load() },
                onError = { e ->
                    _uiState.update {
                        if (e is ApiError.PreconditionFailed) {
                            it.copy(conflict = EntityConflict.EDIT)
                        } else {
                            it.copy(error = e)
                        }
                    }
                }
            )
        }
    }

    /** Conflict dialog "Not now": nothing was written; leave the list as it is. */
    fun onConflictDismissed() {
        _uiState.update { it.copy(conflict = null) }
    }

    /** Conflict dialog "Load latest version": refetch so the row shows the server's copy. */
    fun onConflictLoadLatest() {
        _uiState.update { it.copy(conflict = null) }
        load()
    }

    fun delete(id: String) {
        if (_uiState.value.deletingId != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(deletingId = id) }
            lifeEventRepository.delete(id, findById(id)?.revision).foldApiError(
                onSuccess = {
                    _uiState.update { it.withoutDeleted(id) }
                    load()
                },
                onError = { e ->
                    _uiState.update {
                        if (e is ApiError.PreconditionFailed) {
                            it.copy(deletingId = null, conflict = EntityConflict.DELETE)
                        } else {
                            it.copy(deletingId = null, error = e)
                        }
                    }
                }
            )
        }
    }

    fun onErrorShown() {
        _uiState.update { it.copy(error = null, errorRes = null) }
    }

    private companion object {
        const val SEARCH_DEBOUNCE_MS = 300L

        /** [relatedOpenedFor] key of the add form (item ids are UUIDs, so never equal). */
        const val NEW_FORM_KEY = "\u0000new"
    }
}

private fun LifeEventFormData.toInput(entityId: String): LifeEventInput = LifeEventInput(
    entityId = entityId,
    type = type.takeIf { it.isNotBlank() },
    category = category,
    date = date,
    description = description,
    relatedEntityIds = relatedEntityIds.ifEmpty { null },
    remind = remind
)

// ---------------------------------------------------------------------------
// Gifts
// ---------------------------------------------------------------------------

@HiltViewModel
class GiftsViewModel @Inject constructor(
    private val giftRepository: GiftRepository,
    private val lifeEventRepository: LifeEventRepository,
    private val activityRepository: ActivityRepository,
    private val preferenceRepository: PreferenceRepository,
    contactRepository: ContactRepository,
    savedStateHandle: SavedStateHandle
) : ViewModel() {
    private val resolver = ContactUidResolver(contactRepository)
    private val contactId: Int = (savedStateHandle["contactId"] as? Int) ?: 0
    private val _uiState = MutableStateFlow(EntityListUiState())
    val uiState: StateFlow<EntityListUiState> = _uiState.asStateFlow()

    private var loaded: List<Gift> = emptyList()

    // M18: picker data for the gift form (life-event + activity links).
    private val _lifeEvents = MutableStateFlow<List<LifeEvent>>(emptyList())
    val lifeEvents: StateFlow<List<LifeEvent>> = _lifeEvents.asStateFlow()
    private val _activities = MutableStateFlow<List<Activity>>(emptyList())
    val activities: StateFlow<List<Activity>> = _activities.asStateFlow()

    // Clothing-size preferences (category = PreferenceCategory.CLOTHING_SIZE),
    // for the dedicated panel above the gift list (web's ClothingSizesPanel
    // equivalent). Gift preferences (jewelry/flowers/color/fragrance/cause/
    // gift-avoid — web's GIFTS_TAB_SECTIONS) get their own panel alongside it.
    // Both are derived from the same fetch (loadGiftsTabPreferences) rather
    // than two separate network calls.
    private val _clothingSizes = MutableStateFlow<List<Preference>>(emptyList())
    val clothingSizes: StateFlow<List<Preference>> = _clothingSizes.asStateFlow()
    private val _giftPreferences = MutableStateFlow<List<Preference>>(emptyList())
    val giftPreferences: StateFlow<List<Preference>> = _giftPreferences.asStateFlow()

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    error = null,
                    errorRes = null,
                    loadError = null
                )
            }
            val resolved = resolver.resolve(contactId)
            resolved.exceptionOrNull()?.let { failure ->
                _uiState.update { it.copy(isLoading = false, loadError = failure.toApiError()) }
                return@launch
            }
            val uid = resolved.getOrNull()
            if (uid.isNullOrBlank()) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorRes = R.string.entities_error_no_vcard_uid,
                        error = null
                    )
                }
                return@launch
            }
            _uiState.update { it.copy(entityId = uid) }
            giftRepository.listForContact(uid).foldApiError(
                onSuccess = { items ->
                    loaded = items
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            items = items.map { g -> EntityItem(g.id, giftLabel(g), url = g.url) },
                            showingSavedData = items.any { gift -> gift.servedFromCache },
                            lastSyncedAt = items.firstOrNull { gift -> gift.servedFromCache }
                                ?.lastSyncedAt
                        )
                    }
                },
                onError = { error ->
                    // #2938: nothing loaded yet = ErrorState + Retry; with a list already on
                    // screen keep it and report the failed refresh as a snackbar.
                    _uiState.update {
                        if (it.items.isEmpty()) {
                            it.copy(isLoading = false, loadError = error, error = null)
                        } else {
                            it.copy(isLoading = false, error = error)
                        }
                    }
                }
            )
            loadPickers(uid)
            loadGiftsTabPreferences(uid)
        }
    }

    /** Best-effort: the gift form's life-event/activity pickers degrade to hidden when empty. */
    private suspend fun loadPickers(uid: String) {
        lifeEventRepository.listForContact(uid).onSuccess { _lifeEvents.value = it }
        activityRepository.listForContact(contactId).onSuccess { _activities.value = it.activities }
    }

    fun findById(id: String): Gift? = loaded.find { it.id == id }

    fun create(form: GiftFormData) {
        val uid = _uiState.value.entityId
        if (uid.isBlank() || form.description.isBlank()) return
        viewModelScope.launch {
            giftRepository.create(form.toInput(uid)).foldApiError(
                onSuccess = { load() },
                onError = { e -> _uiState.update { it.copy(error = e) } }
            )
        }
    }

    // UpdateGift is a full overwrite (gift_controller.go) -- every field the
    // form now shows comes from the form (a cleared optional persists as
    // cleared); nothing is left to carry forward.
    fun update(original: Gift, form: GiftFormData) {
        if (form.description.isBlank()) return
        viewModelScope.launch {
            giftRepository.update(original.id, form.toInput(original.entityId)).foldApiError(
                onSuccess = { load() },
                onError = { e -> _uiState.update { it.copy(error = e) } }
            )
        }
    }

    /**
     * Mark-given one-click transition (web's GiftList mark-given): a full
     * overwrite flipping status to "given" and defaulting the date to now when
     * the gift had none. Only meaningful for idea/purchased gifts — given and
     * received are left alone (review-pass fix: the guard must match the UI's
     * hidden-button rule).
     */
    fun markGiven(id: String) {
        val gift = loaded.find { it.id == id } ?: return
        if (gift.status == GiftStatuses.GIVEN || gift.status == GiftStatuses.RECEIVED) return
        viewModelScope.launch {
            giftRepository.update(
                id,
                GiftInput(
                    entityId = gift.entityId,
                    status = GiftStatuses.GIVEN,
                    occasion = gift.occasion,
                    description = gift.description,
                    url = gift.url,
                    notes = gift.notes,
                    date = gift.date ?: giftTodayIso(),
                    valueCents = gift.valueCents,
                    currency = gift.currency,
                    lifeEventId = gift.lifeEventId,
                    activityId = gift.activityId
                )
            ).foldApiError(
                onSuccess = { load() },
                onError = { e -> _uiState.update { it.copy(error = e) } }
            )
        }
    }

    fun delete(id: String) {
        if (_uiState.value.deletingId != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(deletingId = id) }
            giftRepository.delete(id).foldApiError(
                onSuccess = {
                    _uiState.update { it.withoutDeleted(id) }
                    load()
                },
                onError = { e ->
                    _uiState.update {
                        it.copy(
                            deletingId = null,
                            error = e
                        )
                    }
                }
            )
        }
    }

    fun onErrorShown() {
        _uiState.update { it.copy(error = null, errorRes = null) }
    }

    // --- Clothing sizes + Gift Preferences (web's ClothingSizesPanel and its
    // Gifts-tab jewelry/flowers/color/fragrance/cause/gift-avoid panel,
    // surfaced here rather than PreferencesScreen — see PreferenceSection's
    // GIFTS_TAB/OVERVIEW_TAB doc comment, which must stay in sync with
    // PreferencesViewModel.load's exclusion filter so nothing shows twice). ---

    private suspend fun loadGiftsTabPreferences(uid: String) {
        preferenceRepository.listForContact(uid).onSuccess { items ->
            _clothingSizes.value = items.filter { it.category == PreferenceCategory.CLOTHING_SIZE }
            _giftPreferences.value = items.filter {
                PreferenceCategory.isGiftsTabCategory(
                    it.category
                )
            }
        }
    }

    /** `key` holds a free-solo clothing *type* (shirt, ring, ...), not a
     * disposition — sizing is a fact, not a taste. Blank clears it. */
    fun createClothingSize(key: String, value: String) {
        val uid = _uiState.value.entityId
        if (uid.isBlank() || value.isBlank()) return
        viewModelScope.launch {
            preferenceRepository.create(
                // source/confidence match PreferenceFormData.toInput's "user"-authored
                // tagging, since this bypasses that form.
                PreferenceInput(
                    entityId = uid,
                    category = PreferenceCategory.CLOTHING_SIZE,
                    key = key.trim().takeIf { it.isNotBlank() },
                    value = value,
                    source = "user",
                    confidence = 1.0
                )
            ).foldApiError(
                onSuccess = { viewModelScope.launch { loadGiftsTabPreferences(uid) } },
                onError = { e -> _uiState.update { it.copy(error = e) } }
            )
        }
    }

    fun updateClothingSize(original: Preference, key: String, value: String) {
        if (value.isBlank()) return
        viewModelScope.launch {
            preferenceRepository.update(
                original.id,
                PreferenceInput(
                    entityId = original.entityId,
                    category = original.category,
                    key = key.trim().takeIf { it.isNotBlank() },
                    value = value,
                    notes = original.notes,
                    source = original.source,
                    confidence = original.confidence,
                    lastConfirmed = original.lastConfirmed,
                    sensitivity = original.sensitivity
                )
            ).foldApiError(
                onSuccess = {
                    viewModelScope.launch {
                        loadGiftsTabPreferences(
                            original.entityId
                        )
                    }
                },
                onError = { e -> _uiState.update { it.copy(error = e) } }
            )
        }
    }

    fun deleteClothingSize(id: String) {
        val uid = _uiState.value.entityId
        viewModelScope.launch {
            preferenceRepository.delete(id).foldApiError(
                onSuccess = { viewModelScope.launch { loadGiftsTabPreferences(uid) } },
                onError = { e -> _uiState.update { it.copy(error = e) } }
            )
        }
    }

    fun createGiftPreference(form: PreferenceFormData) {
        val uid = _uiState.value.entityId
        if (uid.isBlank() || form.category.isBlank() || form.value.isBlank()) return
        viewModelScope.launch {
            preferenceRepository.create(form.toInput(uid)).foldApiError(
                onSuccess = { viewModelScope.launch { loadGiftsTabPreferences(uid) } },
                onError = { e -> _uiState.update { it.copy(error = e) } }
            )
        }
    }

    // Full-overwrite PUT (preference_controller.go) -- source/confidence/
    // lastConfirmed are never shown by the form, so they carry forward; see
    // PreferencesViewModel.update's identical comment.
    fun updateGiftPreference(original: Preference, form: PreferenceFormData) {
        if (form.category.isBlank() || form.value.isBlank()) return
        viewModelScope.launch {
            preferenceRepository.update(
                original.id,
                form.toInput(original.entityId).copy(
                    source = original.source,
                    confidence = original.confidence,
                    lastConfirmed = original.lastConfirmed
                )
            ).foldApiError(
                onSuccess = {
                    viewModelScope.launch {
                        loadGiftsTabPreferences(
                            original.entityId
                        )
                    }
                },
                onError = { e -> _uiState.update { it.copy(error = e) } }
            )
        }
    }

    fun deleteGiftPreference(id: String) {
        val uid = _uiState.value.entityId
        viewModelScope.launch {
            preferenceRepository.delete(id).foldApiError(
                onSuccess = { viewModelScope.launch { loadGiftsTabPreferences(uid) } },
                onError = { e -> _uiState.update { it.copy(error = e) } }
            )
        }
    }
}

private fun GiftFormData.toInput(entityId: String): GiftInput = GiftInput(
    entityId = entityId,
    status = status,
    occasion = occasion?.trim()?.takeIf { it.isNotBlank() },
    description = description,
    url = url?.trim()?.takeIf { it.isNotBlank() },
    notes = notes?.trim()?.takeIf { it.isNotBlank() },
    date = giftDateToIso(date.orEmpty()),
    valueCents = valueCents,
    currency = currency?.trim()?.uppercase()?.takeIf { it.isNotBlank() },
    lifeEventId = lifeEventId,
    activityId = activityId
)

// ---------------------------------------------------------------------------
// Preferences
// ---------------------------------------------------------------------------

@HiltViewModel
class PreferencesViewModel @Inject constructor(
    private val preferenceRepository: PreferenceRepository,
    contactRepository: ContactRepository,
    savedStateHandle: SavedStateHandle
) : ViewModel() {
    private val resolver = ContactUidResolver(contactRepository)
    private val contactId: Int = (savedStateHandle["contactId"] as? Int) ?: 0
    private val _uiState = MutableStateFlow(EntityListUiState())
    val uiState: StateFlow<EntityListUiState> = _uiState.asStateFlow()

    private var loaded: List<Preference> = emptyList()

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    error = null,
                    errorRes = null,
                    loadError = null
                )
            }
            val resolved = resolver.resolve(contactId)
            resolved.exceptionOrNull()?.let { failure ->
                _uiState.update { it.copy(isLoading = false, loadError = failure.toApiError()) }
                return@launch
            }
            val uid = resolved.getOrNull()
            if (uid.isNullOrBlank()) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorRes = R.string.entities_error_no_vcard_uid,
                        error = null
                    )
                }
                return@launch
            }
            _uiState.update { it.copy(entityId = uid) }
            preferenceRepository.listForContact(uid).foldApiError(
                onSuccess = { items ->
                    loaded = items
                    // M18: group by section (Food & Drink / Media / Activities &
                    // Hobbies / Other), mirroring web's PreferenceList. The server
                    // returns items in updated_at order, which is NOT grouped —
                    // sort into contiguous sections so the scaffold's change-
                    // detecting headers can't interleave/repeat (review-pass fix).
                    // Clothing sizes and the gift-shopping-relevant categories
                    // (jewelry/flowers/color/fragrance/cause/gift-avoid) are NOT
                    // part of the grouped list — they render in GiftsScreen's
                    // panels instead (PreferenceSection.GIFTS_TAB).
                    val sectionOrder = mapOf(
                        PreferenceSection.FOOD_DRINK to 0,
                        PreferenceSection.MEDIA to 1,
                        PreferenceSection.HOBBY to 2,
                        // Issue #1738: Dislikes is its own overview section, ordered
                        // before the catch-all Other bucket.
                        PreferenceSection.DISLIKES to 3,
                        PreferenceSection.OTHER to 4
                    )
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            items = items
                                .filter {
                                    it.category != PreferenceCategory.CLOTHING_SIZE &&
                                        !PreferenceCategory.isGiftsTabCategory(it.category)
                                }
                                .sortedBy { sectionOrder[preferenceSection(it.category)] ?: 3 }
                                .map { p ->
                                    EntityItem(
                                        p.id,
                                        preferenceLabel(p),
                                        sectionKey = preferenceSection(p.category),
                                        labelFamily = EntityLabelFamily.PREFERENCE,
                                        labelToken = p.category,
                                        labelDetail = preferenceDetail(p),
                                        labelKey = p.key?.takeIf { it.isNotBlank() }
                                    )
                                }
                        )
                    }
                },
                onError = { error ->
                    // #2938: nothing loaded yet = ErrorState + Retry; with a list already on
                    // screen keep it and report the failed refresh as a snackbar.
                    _uiState.update {
                        if (it.items.isEmpty()) {
                            it.copy(isLoading = false, loadError = error, error = null)
                        } else {
                            it.copy(isLoading = false, error = error)
                        }
                    }
                }
            )
        }
    }

    fun findById(id: String): Preference? = loaded.find { it.id == id }

    fun create(form: PreferenceFormData) {
        val uid = _uiState.value.entityId
        if (uid.isBlank() || form.category.isBlank() || form.value.isBlank()) return
        viewModelScope.launch {
            preferenceRepository.create(form.toInput(uid)).foldApiError(
                onSuccess = { load() },
                onError = { e -> _uiState.update { it.copy(error = e) } }
            )
        }
    }

    // UpdatePreference is a full overwrite (preference_controller.go) -- source/
    // confidence/lastConfirmed are never shown by the form, so they carry
    // forward; everything shown comes from the form (a cleared key persists as
    // cleared, not as the old key).
    fun update(original: Preference, form: PreferenceFormData) {
        if (form.category.isBlank() || form.value.isBlank()) return
        viewModelScope.launch {
            preferenceRepository.update(
                original.id,
                form.toInput(original.entityId).copy(
                    source = original.source,
                    confidence = original.confidence,
                    lastConfirmed = original.lastConfirmed
                )
            ).foldApiError(
                onSuccess = { load() },
                onError = { e -> _uiState.update { it.copy(error = e) } }
            )
        }
    }

    fun delete(id: String) {
        if (_uiState.value.deletingId != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(deletingId = id) }
            preferenceRepository.delete(id).foldApiError(
                onSuccess = {
                    _uiState.update { it.withoutDeleted(id) }
                    load()
                },
                onError = { e ->
                    _uiState.update {
                        it.copy(
                            deletingId = null,
                            error = e
                        )
                    }
                }
            )
        }
    }

    fun onErrorShown() {
        _uiState.update { it.copy(error = null, errorRes = null) }
    }
}

private fun PreferenceFormData.toInput(entityId: String): PreferenceInput = PreferenceInput(
    entityId = entityId,
    category = category,
    key = key?.trim()?.takeIf { it.isNotBlank() },
    value = value,
    // Guard the category gate here too (the backend rejects a level on any
    // non-hobby category): a level only travels for hobby/skill categories,
    // and switching away clears it rather than stranding it.
    level = level?.takeIf { it.isNotBlank() }?.takeIf {
        PreferenceCategory.supportsLevelFor(
            category
        )
    },
    notes = notes?.trim()?.takeIf { it.isNotBlank() },
    source = "user",
    confidence = 1.0,
    sensitivity = sensitivity
)

/** Web's PreferenceList grouping, delegating to the shared registry
 * (PreferenceCategory.sectionOf) so the taxonomy lives in exactly one place;
 * an unrecognized category falls to PreferenceSection.OTHER. */
fun preferenceSection(category: String): String = PreferenceCategory.sectionOf(
    category
) ?: PreferenceSection.OTHER

// ---------------------------------------------------------------------------
// Conversation agenda
// ---------------------------------------------------------------------------

/** SavedStateHandle key for the open mark-discussed dialog's item id (issue #1723). */
private const val PENDING_DISCUSS_KEY = "agenda_pending_discuss_id"

@HiltViewModel
class ConversationAgendaViewModel @Inject constructor(
    private val agendaRepository: ConversationAgendaRepository,
    private val activityRepository: ActivityRepository,
    contactRepository: ContactRepository,
    savedStateHandle: SavedStateHandle
) : ViewModel() {
    private val resolver = ContactUidResolver(contactRepository)
    private val contactId: Int = (savedStateHandle["contactId"] as? Int) ?: 0
    private val _uiState = MutableStateFlow(EntityListUiState())
    val uiState: StateFlow<EntityListUiState> = _uiState.asStateFlow()

    private var loaded: List<ConversationAgenda> = emptyList()

    // M18: the mark-discussed dialog's activity picker.
    private val _activities = MutableStateFlow<List<Activity>>(emptyList())
    val activities: StateFlow<List<Activity>> = _activities.asStateFlow()

    private val _discussingId = MutableStateFlow<String?>(null)
    val discussingId: StateFlow<String?> = _discussingId.asStateFlow()

    // The item whose mark-discussed dialog is open (issue #1723). It is state,
    // not a one-shot event: a success-only SharedFlow with no replay drops the
    // close signal if it lands while the screen is not collecting (rotation
    // mid-request). Held in the SavedStateHandle, so the open dialog survives
    // rotation and process death. Closed only by a successful PATCH or a dismiss,
    // so a failed PATCH leaves the dialog open next to the error snackbar.
    private val savedState = savedStateHandle
    val pendingDiscussId: StateFlow<String?> = savedStateHandle.getStateFlow(
        PENDING_DISCUSS_KEY,
        null
    )

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    error = null,
                    errorRes = null,
                    loadError = null
                )
            }
            val resolved = resolver.resolve(contactId)
            resolved.exceptionOrNull()?.let { failure ->
                _uiState.update { it.copy(isLoading = false, loadError = failure.toApiError()) }
                return@launch
            }
            val uid = resolved.getOrNull()
            if (uid.isNullOrBlank()) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorRes = R.string.entities_error_no_vcard_uid,
                        error = null
                    )
                }
                return@launch
            }
            _uiState.update { it.copy(entityId = uid) }
            agendaRepository.listForContact(uid).foldApiError(
                onSuccess = { items ->
                    loaded = items
                    // A dialog restored after process death whose item is gone or
                    // already discussed (the PATCH landed before the process died)
                    // has nothing left to confirm.
                    savedState.get<String>(PENDING_DISCUSS_KEY)?.let { pending ->
                        if (items.none { it.id == pending && it.discussedAt == null }) {
                            savedState[PENDING_DISCUSS_KEY] = null
                        }
                    }
                    // M18: open/discussed section split (discussed_at == null),
                    // sorted so open items come first regardless of the
                    // server's updated_at order — the scaffold's section
                    // headers require contiguous groups (review-pass fix).
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            items = items
                                .sortedBy { if (it.discussedAt == null) 0 else 1 }
                                .map { a ->
                                    EntityItem(
                                        a.id,
                                        agendaLabel(a),
                                        url = a.referenceUrl,
                                        sectionKey = if (a.discussedAt ==
                                            null
                                        ) {
                                            "open"
                                        } else {
                                            "discussed"
                                        }
                                    )
                                }
                        )
                    }
                },
                onError = { error ->
                    // #2938: nothing loaded yet = ErrorState + Retry; with a list already on
                    // screen keep it and report the failed refresh as a snackbar.
                    _uiState.update {
                        if (it.items.isEmpty()) {
                            it.copy(isLoading = false, loadError = error, error = null)
                        } else {
                            it.copy(isLoading = false, error = error)
                        }
                    }
                }
            )
            activityRepository.listForContact(
                contactId
            ).onSuccess { _activities.value = it.activities }
        }
    }

    fun findById(id: String): ConversationAgenda? = loaded.find { it.id == id }

    fun create(content: String, referenceUrl: String?) {
        val uid = _uiState.value.entityId
        if (uid.isBlank() || content.isBlank()) return
        viewModelScope.launch {
            agendaRepository.create(
                ConversationAgendaInput(
                    entityId = uid,
                    content = content,
                    referenceUrl = referenceUrl?.trim()?.takeIf { it.isNotBlank() }
                )
            ).foldApiError(
                onSuccess = { load() },
                onError = { e -> _uiState.update { it.copy(error = e) } }
            )
        }
    }

    // UpdateConversationAgenda is a full overwrite (conversation_agenda_
    // controller.go) -- referenceUrl is now editable, so the form is
    // authoritative; a cleared URL persists as cleared.
    fun update(original: ConversationAgenda, content: String, referenceUrl: String?) {
        if (content.isBlank()) return
        viewModelScope.launch {
            agendaRepository.update(
                original.id,
                ConversationAgendaInput(
                    entityId = original.entityId,
                    content = content,
                    referenceUrl = referenceUrl?.trim()?.takeIf { it.isNotBlank() }
                )
            ).foldApiError(
                onSuccess = { load() },
                onError = { e -> _uiState.update { it.copy(error = e) } }
            )
        }
    }

    /**
     * Mark-discussed, optionally linked to an activity (web's MarkDiscussedDialog):
     * PATCH discuss with `{ activity_id }` (or an empty body when unlinked).
     */
    fun markDiscussed(id: String, activityId: Int?) {
        // Issue #4213: one request at a time, flagged before launching so a second call in the
        // same frame is rejected too. Only the running request clears the flag.
        if (_discussingId.value != null) return
        _discussingId.value = id
        viewModelScope.launch {
            agendaRepository.discuss(id, activityId).foldApiError(
                onSuccess = {
                    _discussingId.value = null
                    if (savedState.get<String>(
                            PENDING_DISCUSS_KEY
                        ) == id
                    ) {
                        savedState[PENDING_DISCUSS_KEY] = null
                    }
                    load()
                },
                onError = { e ->
                    _discussingId.value = null
                    _uiState.update { it.copy(error = e) }
                }
            )
        }
    }

    /** Opens the mark-discussed dialog for [id]. */
    fun openDiscuss(id: String) {
        savedState[PENDING_DISCUSS_KEY] = id
    }

    /** Closes the mark-discussed dialog (Cancel / outside tap). */
    fun dismissDiscuss() {
        savedState[PENDING_DISCUSS_KEY] = null
    }

    fun delete(id: String) {
        if (_uiState.value.deletingId != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(deletingId = id) }
            agendaRepository.delete(id).foldApiError(
                onSuccess = {
                    _uiState.update { it.withoutDeleted(id) }
                    load()
                },
                onError = { e ->
                    _uiState.update {
                        it.copy(
                            deletingId = null,
                            error = e
                        )
                    }
                }
            )
        }
    }

    fun onErrorShown() {
        _uiState.update { it.copy(error = null, errorRes = null) }
    }
}

// --- display helpers ---

private fun lifeEventLabel(e: LifeEvent): String {
    val t = e.type?.replace('_', ' ')?.takeIf { it.isNotBlank() } ?: return e.description ?: e.id
    return e.description?.let { "$t — $it" } ?: t
}

private fun giftLabel(g: Gift): String =
    g.occasion?.let { "$it — ${g.description}" } ?: g.description

/**
 * The part of a preference after its category and key: the value, plus notes when present.
 * The key travels separately (`EntityItem.labelKey`, #2942) so the UI can show its translated
 * label with the same " · " separator the Gifts panel uses (#2606), never `key = value`.
 */
internal fun preferenceDetail(p: Preference): String =
    p.notes?.takeIf { it.isNotBlank() }?.let { "${p.value}\n$it" } ?: p.value

/** Non-localized fallback row text (the UI renders the localized form via `displayLabel`). */
internal fun preferenceLabel(p: Preference): String {
    val key = p.key?.takeIf { it.isNotBlank() }?.let { "$it · " }.orEmpty()
    return "${p.category}: $key${preferenceDetail(p)}"
}

private fun agendaLabel(a: ConversationAgenda): String = a.content
