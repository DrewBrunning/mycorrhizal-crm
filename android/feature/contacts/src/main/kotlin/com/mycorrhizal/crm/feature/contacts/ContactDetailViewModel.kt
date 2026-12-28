package com.mycorrhizal.crm.feature.contacts

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.AttachmentRepository
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.CadencePolicyRepository
import com.mycorrhizal.crm.domain.repository.CircleRepository
import com.mycorrhizal.crm.domain.repository.ContactFieldVisibilityRepository
import com.mycorrhizal.crm.domain.repository.ContactImageRepository
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.ContactScoreRepository
import com.mycorrhizal.crm.domain.repository.ConversationAgendaRepository
import com.mycorrhizal.crm.domain.repository.EntityRepository
import com.mycorrhizal.crm.domain.repository.ExternalActivityRepository
import com.mycorrhizal.crm.domain.repository.ExternalIdentityRepository
import com.mycorrhizal.crm.domain.repository.FieldDefinitionRepository
import com.mycorrhizal.crm.domain.repository.GiftRepository
import com.mycorrhizal.crm.domain.repository.HouseholdRepository
import com.mycorrhizal.crm.domain.repository.ImmichRepository
import com.mycorrhizal.crm.domain.repository.LifeEventRepository
import com.mycorrhizal.crm.domain.repository.LinkFieldTypeRepository
import com.mycorrhizal.crm.domain.repository.NextcloudRepository
import com.mycorrhizal.crm.domain.repository.OccasionObligationRepository
import com.mycorrhizal.crm.domain.repository.PaperlessRepository
import com.mycorrhizal.crm.domain.repository.PreferenceRepository
import com.mycorrhizal.crm.domain.repository.RelationshipEdgeRepository
import com.mycorrhizal.crm.domain.repository.ReminderRepository
import com.mycorrhizal.crm.domain.repository.SeafileRepository
import com.mycorrhizal.crm.domain.repository.TagRepository
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.domain.repository.UnsentRepository
import com.mycorrhizal.crm.feature.timeline.observeUnsent
import com.mycorrhizal.crm.model.network.CRMEnvelope
import com.mycorrhizal.crm.model.network.CadencePolicyInput
import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.model.network.ContactFieldKey
import com.mycorrhizal.crm.model.network.ContactFieldValuesInput
import com.mycorrhizal.crm.model.network.ContactFieldVisibility
import com.mycorrhizal.crm.model.network.ContactFieldVisibilityInput
import com.mycorrhizal.crm.model.network.ContactMarkdownDocument
import com.mycorrhizal.crm.model.network.ContactRecordResponse
import com.mycorrhizal.crm.model.network.ContactScoreResponse
import com.mycorrhizal.crm.model.network.DEFAULT_ENABLED_CONTACT_FIELDS
import com.mycorrhizal.crm.model.network.ExternalActivity
import com.mycorrhizal.crm.model.network.ExternalIdentity
import com.mycorrhizal.crm.model.network.FieldDefinition
import com.mycorrhizal.crm.model.network.FieldValueInput
import com.mycorrhizal.crm.model.network.Household
import com.mycorrhizal.crm.model.network.ImmichAssetSummary
import com.mycorrhizal.crm.model.network.ImmichPerson
import com.mycorrhizal.crm.model.network.ImmichPersonSummary
import com.mycorrhizal.crm.model.network.LinkFieldType
import com.mycorrhizal.crm.model.network.PaperlessDocument
import com.mycorrhizal.crm.model.network.ReminderCompletion
import com.mycorrhizal.crm.model.network.SeafileItem
import com.mycorrhizal.crm.model.network.SeafileLibrary
import com.mycorrhizal.crm.model.network.SeafileLinkRequest
import com.mycorrhizal.crm.model.network.Tag
import com.mycorrhizal.crm.model.network.WebDAVItem
import com.mycorrhizal.crm.model.network.activeOnly
import com.mycorrhizal.crm.model.network.isProjectedElementId
import com.mycorrhizal.crm.model.network.resolveEnabledFields
import com.mycorrhizal.crm.model.registry.PreferenceCategory
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.foldApiError
import com.mycorrhizal.crm.ui.R
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One household on the contact page (#3172): its address, this contact's role, the co-members. */
data class ContactHouseholdBlock(
    val household: Household,
    val role: String?,
    val coMembers: List<HouseholdCoMember>
)

/** A co-member; [contactId] is null when the uid did not resolve, [name] null for "unknown". */
data class HouseholdCoMember(val uid: String, val contactId: Int?, val name: String?)

data class ContactDetailUiState(
    val contact: ContactRecordResponse? = null,
    /** Issue #3172: households containing this contact (empty = render nothing). */
    val contactHouseholds: List<ContactHouseholdBlock> = emptyList(),
    val deviceLookupKey: String? = null,
    val isLoading: Boolean = false,
    @StringRes val errorRes: Int? = null,
    val error: ApiError? = null,
    /** ADR 0008: a delete was rejected with 412 — the contact changed elsewhere since it loaded. */
    val conflict: Boolean = false,
    /** The signed-in user's `date_format` preference (see `SessionState`); null until loaded. */
    val dateFormat: String? = null,
    /**
     * The signed-in user's "Me" contact pointer (T90, `SessionState.selfContactVCardUid`) —
     * web parity for issue #831. Compared against [contact]'s uid to drive the header "You"
     * badge and the mark/unmark-as-me menu item; null until the session emits it or when no
     * contact is currently marked.
     */
    val selfContactVCardUid: String? = null,
    /**
     * Issue #832 (web parity): which extended contact fields the settings screen has
     * enabled. Resolved from `SessionState.enabledContactFields` via `resolveEnabledFields`
     * (never read raw — null there means "never configured", which resolves to the default
     * set, not to nothing). Detail sections check `key in enabledFields` before rendering.
     */
    val enabledFields: Set<ContactFieldKey> = DEFAULT_ENABLED_CONTACT_FIELDS,
    /**
     * The user's custom field definitions and this contact's values for them, keyed by
     * `FieldDefinition.id`. Fetched separately from the contact and from each other — a value's
     * definition may no longer exist (deleted since the value was set); such values are silently
     * skipped at render time rather than crashing, since the two lists are never fetched
     * atomically. This is an optional enhancement to the contact record, not core data, so a
     * fetch failure never blocks or errors the screen; a failed values fetch is reported in the
     * custom-fields section only (see [fieldValuesError]).
     * T84 shipped this read-only; issue #830 added [saveFieldValue] as the write path.
     */
    val fieldDefinitions: List<FieldDefinition> = emptyList(),
    val fieldValuesByDefinitionId: Map<String, Any?> = emptyMap(),
    /**
     * Issue #4207: true once one values fetch has answered, so [fieldValuesByDefinitionId] is
     * the full set a full-replace save can be built from. Stays true if a later reload fails.
     */
    val fieldValuesLoaded: Boolean = false,
    /** Why the values are not loaded; null while loading and once [fieldValuesLoaded]. */
    val fieldValuesError: ApiError? = null,
    /** The one `FieldDefinition.id` currently being saved, or null — guards against a second
     *  concurrent [ContactDetailViewModel.saveFieldValue] call racing the first (each save is a
     *  full-replace PUT of the whole value set). */
    val savingFieldDefinitionId: String? = null,
    // M24: inline circle/tag editors. `contactCircles`/`contactTags` are derived from the
    // CircleMember/ContactTag join rows (the contact payload only carries the legacy flat
    // `crm.circles` names and no tags at all); `allCircles`/`allTags` back the add menus. A
    // fetch failure for either leaves the section's chips empty but never errors the screen.
    val allCircles: List<Circle> = emptyList(),
    val contactCircles: List<Circle> = emptyList(),
    val allTags: List<Tag> = emptyList(),
    val contactTags: List<Tag> = emptyList(),
    /** True while a mutating action (delete/archive/unarchive/export) is in flight. */
    val isMutating: Boolean = false,
    /**
     * M20: the contact's reminder completions (web's "Reminder completed"
     * timeline entries). Fetched independently from the contact record — the
     * record payload carries reminders, not completions. A fetch failure
     * silently leaves it empty; the timeline simply lacks completion rows.
     */
    val completions: List<ReminderCompletion> = emptyList(),
    /** ADR 0052: this contact's notes and activities that exist only on this phone. */
    val unsent: List<UnsentItem> = emptyList(),
    // Issue #220: the External Links panel (ExternalIdentity substrate). Loaded
    // once the contact's VCardUID is known; failures silently leave the section
    // empty (like the circle/tag editors) — never errors the screen. The Immich
    // link renders as a rich row (thumbnail, person name, photo count) via
    // [immichSummary]; other systems render generically.
    val externalIdentities: List<ExternalIdentity> = emptyList(),
    val immichSummary: ImmichPersonSummary? = null,
    /**
     * Whether the user's Immich connection is configured (has an API key).
     * Gates the "Choose from Immich" photo entry point, mirroring web (the
     * button only appears when Immich is configured). A fetch failure hides
     * the entry point — a safe default.
     */
    val immichConfigured: Boolean = false,
    /** True while an external-link mutation (delete/unlink) is in flight. */
    val isExternalLinkMutating: Boolean = false,
    // Issue #836: the contact's ExternalActivity events (e.g. Immich
    // photo-appearances), merged into the unified timeline. A fetch failure
    // silently leaves it empty, like [externalIdentities]. [immichSyncing]
    // is deliberately separate from [isExternalLinkMutating] — web keeps
    // sync-now's in-flight state independent of delete/unlink.
    val externalActivities: List<ExternalActivity> = emptyList(),
    val immichSyncing: Boolean = false,
    // The Immich "choose from Immich" photo flow: people for the link step,
    // recent assets for the browse step.
    val immichPeople: List<ImmichPerson> = emptyList(),
    val immichPeopleLoading: Boolean = false,
    val immichAssets: List<ImmichAssetSummary> = emptyList(),
    val immichAssetsLoading: Boolean = false,
    // Issue #236: whether each file/document integration is configured (has a
    // stored token) — gates the "Add link" entry points in the External Links
    // panel, same safe-default-on-failure treatment as [immichConfigured].
    val paperlessConfigured: Boolean = false,
    val seafileConfigured: Boolean = false,
    val nextcloudConfigured: Boolean = false,
    // Paperless document picker: a client-side-filtered full list, like web's.
    val paperlessDocuments: List<PaperlessDocument> = emptyList(),
    val paperlessDocumentsLoading: Boolean = false,
    // Seafile picker: two-level nav (library list, then a directory browse
    // within one). `seafileBrowseRepoId == null` means the library list.
    val seafileLibraries: List<SeafileLibrary> = emptyList(),
    val seafileBrowseRepoId: String? = null,
    val seafileBrowsePath: String = "/",
    val seafileBrowseItems: List<SeafileItem> = emptyList(),
    val seafileBrowseLoading: Boolean = false,
    // Nextcloud picker: single-level directory browse.
    val nextcloudBrowsePath: String = "/",
    val nextcloudBrowseItems: List<WebDAVItem> = emptyList(),
    val nextcloudBrowseLoading: Boolean = false,
    /**
     * Issue #383 (ADR-0023): the server-computed relationship health score
     * (`GET /contacts/:id/score`) — fetched independently of the contact
     * record, like [completions]/[fieldDefinitions]. A fetch failure silently
     * leaves this null; the header badge simply doesn't render rather than
     * erroring the whole screen (same treatment as every other optional
     * panel here).
     */
    val score: ContactScoreResponse? = null,
    /**
     * Issue #1798 (ADR 0023 amendment): the cadence-policy offer returned by a
     * successful target-closeness write, when the contact had no live policy.
     * Non-null drives the offer dialog; accepting creates the policy, dismissing
     * (or a failed/cleared response) leaves the target set with no policy.
     */
    val cadencePolicyOffer: CadencePolicyInput? = null,
    /**
     * Issue #1763: the drill-down rows show a trailing count so the user can
     * tell which sections have content without opening each one. Each is null
     * until its (independent, best-effort) fetch succeeds — a failed fetch
     * simply omits that row's count rather than erroring the screen, matching
     * the optional-panel treatment used by every other independent load here.
     * Activities/notes/reminders come preloaded on the contact record and need
     * no extra field.
     */
    val lifeEventCount: Int? = null,
    val giftCount: Int? = null,
    /**
     * Issue #3201 (web #3165 parity): counts for the Organisations/places/pets, Occasions and
     * Photos rows, each from the call the row's own screen makes and shown only when that list
     * is complete. [photoCount] stays null at the server's 200-photo cap (the list is truncated
     * there, so a count would be wrong); [entityCount] needs a v1.7.0 server.
     */
    val entityCount: Int? = null,
    val occasionCount: Int? = null,
    val photoCount: Int? = null,
    /**
     * Issue #2607: clothing sizes plus the gift-tab preferences (jewelry, flowers, ...,
     * gift-avoid). The Preferences screen hides these and the Gifts screen shows them,
     * so the Gifts row counts them and [preferenceCount] does not.
     */
    val giftShoppingNotesCount: Int = 0,
    val preferenceCount: Int? = null,
    val agendaCount: Int? = null,
    val relationshipCount: Int? = null,
    val attachmentCount: Int? = null,
    /** 0 or 1 — a contact has at most one cadence policy. */
    val cadenceCount: Int? = null,
    /** Link id -> entity name for the projected (`ent-<linkId>`) rows (#2646). */
    val projectedEntityNames: Map<String, String> = emptyMap(),
    /**
     * Issue #1997: the per-contact field visibility resolved by the server.
     * Null until the fetch lands (or if it fails), in which case the detail
     * view falls back to the account default in [enabledFields].
     */
    val fieldVisibility: ContactFieldVisibility? = null,
    /** Issue #4208: why [fieldVisibility] could not be loaded, shown by the dialog. */
    val fieldVisibilityLoadError: ApiError? = null,
    val fieldVisibilitySaving: Boolean = false,
    val fieldVisibilityError: ApiError? = null,
    /** Issue #3875: the link-field-type registry used by the online-service rows. */
    val linkFieldTypes: List<LinkFieldType> = emptyList()
) {
    /** Per-contact overrides > account default: the set the detail view renders. */
    val resolvedEnabledFields: Set<ContactFieldKey>
        get() = fieldVisibility?.resolved?.fields
            ?.filterValues { it }
            ?.keys
            ?.mapNotNull { ContactFieldKey.fromWireKey(it) }
            ?.toSet()
            ?: enabledFields

    /** Gifts row count: gifts plus the shopping notes shown on the Gifts screen (#2607); null until gifts load. */
    val giftRowCount: Int?
        get() = giftCount?.plus(giftShoppingNotesCount)

    /** Whether this contact's detail view suppresses fields with no value. */
    val resolvedHideEmpty: Boolean
        get() = fieldVisibility?.resolved?.hideEmpty ?: false
}

/** Issue #3358: where an exported contact Markdown document goes. */
enum class MarkdownExportMode { Share, Save }

sealed interface ContactDetailEvent {
    /** A successful soft-delete — the screen should navigate back. */
    data object ContactDeleted : ContactDetailEvent

    /**
     * A single-contact vCard export is ready to hand off to the share sheet.
     * [version] is null (vCard 4.0) or 3 (vCard 3.0), for the filename.
     */
    data class ExportReady(val version: Int?, val bytes: ByteArray) : ContactDetailEvent

    /**
     * Issue #3358: a single-contact Markdown export is ready. [mode] says whether the screen
     * hands [document] to the share sheet or writes it through the Storage Access Framework.
     */
    data class MarkdownReady(val mode: MarkdownExportMode, val document: ContactMarkdownDocument) :
        ContactDetailEvent

    /** Issue #1997: a save/reset succeeded — the screen can close the dialog. */
    data object FieldVisibilitySaved : ContactDetailEvent
}

@HiltViewModel
class ContactDetailViewModel @Inject constructor(
    private val contactRepository: ContactRepository,
    private val contactFieldVisibilityRepository: ContactFieldVisibilityRepository,
    private val reminderRepository: ReminderRepository,
    private val authRepository: AuthRepository,
    // T84 shipped read-only custom-field display via a direct ApiClient dependency; issue #830
    // adds the write path (create/edit/delete definitions elsewhere, per-contact value editing
    // here) and moves this onto the shared FieldDefinitionRepository so the Settings management
    // screens and this ViewModel don't duplicate the wire-format handling.
    private val fieldDefinitionRepository: FieldDefinitionRepository,
    // M24: the inline circle/tag editors write through the repositories (so the Room mirrors
    // stay in sync) and read the join-row derivations they expose.
    private val circleRepository: CircleRepository,
    private val tagRepository: TagRepository,
    // Issue #220: the External Links panel (ExternalIdentity substrate) and the
    // Immich "choose from Immich" profile-photo flow. Both are online-only.
    private val externalIdentityRepository: ExternalIdentityRepository,
    private val immichRepository: ImmichRepository,
    // Issue #836: the ExternalActivity substrate feeding the contact timeline
    // (Immich sync-now events, e.g. photo-appearance).
    private val externalActivityRepository: ExternalActivityRepository,
    private val unsentRepository: UnsentRepository,
    // Issue #236: the Paperless/Seafile/Nextcloud create/link pickers.
    private val paperlessRepository: PaperlessRepository,
    private val seafileRepository: SeafileRepository,
    private val nextcloudRepository: NextcloudRepository,
    // Issue #383 (ADR-0023): the relationship health score badge/breakdown.
    private val contactScoreRepository: ContactScoreRepository,
    // Issue #1763: the drill-down counts are derived from these repositories'
    // existing contact-scoped list calls; no new endpoints.
    private val lifeEventRepository: LifeEventRepository,
    private val giftRepository: GiftRepository,
    private val preferenceRepository: PreferenceRepository,
    private val conversationAgendaRepository: ConversationAgendaRepository,
    private val relationshipEdgeRepository: RelationshipEdgeRepository,
    private val attachmentRepository: AttachmentRepository,
    private val cadencePolicyRepository: CadencePolicyRepository,
    private val entityRepository: EntityRepository,
    // Issue #3172 (#3163 parity): the "Lives at" household block.
    private val householdRepository: HouseholdRepository,
    // Issue #3201: counts for the Occasions and Photos drill-down rows.
    private val occasionObligationRepository: OccasionObligationRepository,
    private val contactImageRepository: ContactImageRepository,
    private val linkFieldTypeRepository: LinkFieldTypeRepository,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    private val contactId: Int = run {
        val raw: Any? = savedStateHandle["contactId"]
        (raw as? Int) ?: (raw as? String)?.toIntOrNull() ?: 0
    }

    private val _uiState = MutableStateFlow(ContactDetailUiState())
    val uiState: StateFlow<ContactDetailUiState> = _uiState.asStateFlow()

    /**
     * Issue #3201: whether the server serves `/entities` (ServerFeature.ENTITIES, #2527). The
     * capability lives in a Compose local, so the screen reports it; null until it has.
     */
    private var entitiesSupported: Boolean? = null

    fun setEntitiesSupported(supported: Boolean) {
        if (entitiesSupported == supported) return
        entitiesSupported = supported
        _uiState.value.contact?.let { loadEntityCount(it) }
    }

    private val _events = MutableStateFlow<ContactDetailEvent?>(null)
    val events: StateFlow<ContactDetailEvent?> = _events

    init {
        load()
        loadLinkFieldTypes()
        observeUnsent(
            unsentRepository,
            keep = { item -> item.contacts.any { it.id == contactId } },
            onChange = { items -> _uiState.update { it.copy(unsent = items) } },
            onItemLeft = ::load
        )
        viewModelScope.launch {
            authRepository.observeSession().collect { session ->
                _uiState.update {
                    it.copy(
                        dateFormat = session.dateFormat,
                        selfContactVCardUid = session.selfContactVCardUid,
                        enabledFields = resolveEnabledFields(session.enabledContactFields)
                    )
                }
            }
        }
    }

    fun load() {
        if (contactId == 0) {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    errorRes = R.string.contact_error_missing_id,
                    error = null
                )
            }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            // Issue #1567: a fetch that began before a star toggle or closeness write carries
            // the pre-write value; remember the epoch so it can't undo the write.
            val epochAtStart = writeEpoch
            val lookupKey = contactRepository.getDeviceLookupKey(contactId)
            contactRepository.getContact(contactId).foldApiError(
                onSuccess = { fetched ->
                    val current = _uiState.value.contact
                    // Issue #4186: revisions only go up, so a lower one is an older copy.
                    if (fetched.isOlderThan(current)) {
                        _uiState.update { it.copy(isLoading = false) }
                        return@foldApiError
                    }
                    val contact = fetched.withWritesFrom(current, epochAtStart)
                    _uiState.update {
                        it.copy(isLoading = false, contact = contact, deviceLookupKey = lookupKey)
                    }
                    loadCirclesAndTags(contact)
                    loadExternalLinks(contact)
                    loadCounts(contact)
                    loadProjectedEntityNames(contact)
                    loadHouseholds(contact)
                },
                onError = { error ->
                    _uiState.update { it.copy(isLoading = false, error = error) }
                }
            )
        }
        loadCustomFields()
        loadCompletions()
        loadScore()
        loadFieldVisibility()
    }

    /**
     * Issue #3875: load the link-field-type registry for the online-service rows. Collect the
     * cached registry continuously so a later change reaches an already-open page, and refresh
     * once from the network. A failure keeps the cached types and never errors the contact page.
     */
    private fun loadLinkFieldTypes() {
        viewModelScope.launch {
            linkFieldTypeRepository.observe().collect { types ->
                _uiState.update { it.copy(linkFieldTypes = types) }
            }
        }
        viewModelScope.launch {
            linkFieldTypeRepository.list().foldApiError(
                onSuccess = { types -> _uiState.update { it.copy(linkFieldTypes = types) } },
                onError = {}
            )
        }
    }

    /**
     * Issue #4208: bumped when a visibility save or reset starts and when it succeeds; a load
     * requested before that carries the old overrides and is ignored.
     */
    private var fieldVisibilityEpoch = 0

    /**
     * Issue #1997: fetch the per-contact visibility overrides. Fails soft —
     * the page keeps rendering the account default it already has, so a
     * transient error never blanks a contact's fields. The dialog shows the
     * error with Retry, which calls this again.
     */
    fun loadFieldVisibility() {
        if (contactId == 0) return
        viewModelScope.launch {
            val epochAtStart = fieldVisibilityEpoch
            _uiState.update { it.copy(fieldVisibilityLoadError = null) }
            val result = runCatching { contactFieldVisibilityRepository.get(contactId) }
                .getOrElse { Result.failure(it) }
            if (epochAtStart != fieldVisibilityEpoch) return@launch
            result.foldApiError(
                onSuccess = { visibility ->
                    _uiState.update { it.copy(fieldVisibility = visibility) }
                },
                onError = { error ->
                    _uiState.update { it.copy(fieldVisibilityLoadError = error) }
                }
            )
        }
    }

    /** Replace this contact's overrides and hide-empty choice (full replace). */
    fun saveFieldVisibility(input: ContactFieldVisibilityInput) {
        val state = _uiState.value
        // Issue #4208: a full replace must not be built from overrides that never loaded.
        if (contactId == 0 || state.fieldVisibility == null || state.fieldVisibilitySaving) return
        fieldVisibilityEpoch++
        viewModelScope.launch {
            _uiState.update { it.copy(fieldVisibilitySaving = true, fieldVisibilityError = null) }
            contactFieldVisibilityRepository.put(contactId, input).foldApiError(
                onSuccess = { visibility ->
                    fieldVisibilityEpoch++
                    _uiState.update {
                        it.copy(fieldVisibility = visibility, fieldVisibilitySaving = false)
                    }
                    _events.value = ContactDetailEvent.FieldVisibilitySaved
                },
                onError = { error ->
                    _uiState.update {
                        it.copy(fieldVisibilitySaving = false, fieldVisibilityError = error)
                    }
                }
            )
        }
    }

    /** Remove every override so the contact inherits the account defaults again. */
    fun resetFieldVisibility() {
        val state = _uiState.value
        // Issue #4208: a full replace must not be built from overrides that never loaded.
        if (contactId == 0 || state.fieldVisibility == null || state.fieldVisibilitySaving) return
        fieldVisibilityEpoch++
        viewModelScope.launch {
            _uiState.update { it.copy(fieldVisibilitySaving = true, fieldVisibilityError = null) }
            contactFieldVisibilityRepository.reset(contactId).foldApiError(
                onSuccess = { visibility ->
                    fieldVisibilityEpoch++
                    _uiState.update {
                        it.copy(fieldVisibility = visibility, fieldVisibilitySaving = false)
                    }
                    _events.value = ContactDetailEvent.FieldVisibilitySaved
                },
                onError = { error ->
                    _uiState.update {
                        it.copy(fieldVisibilitySaving = false, fieldVisibilityError = error)
                    }
                }
            )
        }
    }

    fun onFieldVisibilityErrorShown() {
        _uiState.update { it.copy(fieldVisibilityError = null) }
    }

    /**
     * Issue #383 (ADR-0023): fetch the server-computed relationship health
     * score. Independent of the contact record fetch and of every other
     * panel; a failure silently leaves [ContactDetailUiState.score] null (see
     * its doc comment) rather than erroring the screen.
     */
    private fun loadScore() {
        if (contactId == 0) return
        viewModelScope.launch {
            contactScoreRepository.getScore(contactId).foldApiError(
                onSuccess = { score -> _uiState.update { it.copy(score = score) } },
                onError = {}
            )
        }
    }

    /**
     * M20: reminder completions are a separate endpoint from the contact
     * record, so the timeline can show (and undo) "Reminder completed" rows.
     * A failure silently leaves the list empty — never errors the screen.
     */
    private fun loadCompletions() {
        if (contactId == 0) return
        viewModelScope.launch {
            reminderRepository.listCompletions(contactId).foldApiError(
                onSuccess = { completions ->
                    _uiState.update {
                        it.copy(
                            completions = completions
                        )
                    }
                },
                onError = {}
            )
        }
    }

    /**
     * M20: delete a reminder completion (web's undo of a "Reminder completed"
     * timeline entry), then reload so the row disappears.
     */
    fun undoCompletion(id: Int) {
        if (contactId == 0) return
        viewModelScope.launch {
            reminderRepository.deleteCompletion(id).foldApiError(
                onSuccess = { loadCompletions() },
                onError = { error ->
                    _uiState.update { it.copy(error = error) }
                }
            )
        }
    }

    /**
     * Fetched independently of the contact record and of each other, and never surfaces its own
     * error — see [ContactDetailUiState.fieldDefinitions]' doc comment for why a failure here
     * silently leaves the section empty rather than erroring the screen.
     */
    private fun loadCustomFields() {
        viewModelScope.launch {
            fieldDefinitionRepository.list().foldApiError(
                // Issue #2302: entity-targeted definitions (organisation/place/pet) belong on the
                // entity page, never on a contact.
                onSuccess = { defs ->
                    // ADR 0046: a retired definition never reaches a form or the detail view.
                    val contactDefs = defs.activeOnly().filter {
                        it.target.isNullOrBlank() ||
                            it.target == "contact"
                    }
                    _uiState.update { it.copy(fieldDefinitions = contactDefs) }
                },
                onError = {}
            )
        }
        loadFieldValues()
    }

    /**
     * Issue #4207: bumped when [saveFieldValue] starts and when it succeeds; a values answer
     * requested before that is older than the saved set and is ignored.
     */
    private var fieldValuesEpoch = 0

    /** Fetch this contact's custom-field values; also the section's Retry. */
    fun loadFieldValues() {
        viewModelScope.launch {
            val epochAtStart = fieldValuesEpoch
            _uiState.update { it.copy(fieldValuesError = null) }
            val result = fieldDefinitionRepository.contactValues(contactId)
            if (epochAtStart != fieldValuesEpoch) return@launch
            result.foldApiError(
                onSuccess = { values ->
                    val byDefinitionId = values.associate { it.fieldDefinitionId to it.value }
                    _uiState.update {
                        it.copy(
                            fieldValuesByDefinitionId = byDefinitionId,
                            fieldValuesLoaded = true,
                            fieldValuesError = null
                        )
                    }
                },
                onError = { error ->
                    _uiState.update {
                        if (it.fieldValuesLoaded) it else it.copy(fieldValuesError = error)
                    }
                }
            )
        }
    }

    /**
     * Inline per-contact custom-field value edit (issue #830, the write-path follow-up to T84's
     * read-only slice). Reads the current full value set from state, upserts (or, when
     * [newValue] is null, removes) the one changed definition, and resends the **complete** set
     * via the full-replace PUT — see [ContactFieldValuesInput]'s doc comment for why a partial
     * payload would delete every other definition's value on this contact. A null [newValue] is
     * OMITTED from the payload rather than sent as JSON null: `FieldValueInput.value` is
     * `validate:"required"` server-side, so "remove" must mean "absent," matching web's
     * `CustomFieldValueRow`'s own "null signals remove this definition's value" contract.
     * Refused (not queued) until the existing values have loaded (issue #4207).
     */
    fun saveFieldValue(definitionId: String, newValue: Any?) {
        val state = _uiState.value
        if (!state.fieldValuesLoaded || state.savingFieldDefinitionId != null) return
        fieldValuesEpoch++
        viewModelScope.launch {
            _uiState.update { it.copy(savingFieldDefinitionId = definitionId, error = null) }
            val current = _uiState.value.fieldValuesByDefinitionId
            val next = if (newValue ==
                null
            ) {
                current - definitionId
            } else {
                current + (definitionId to newValue)
            }
            val input = ContactFieldValuesInput(
                fieldValues = next.map { (id, value) ->
                    FieldValueInput(
                        fieldDefinitionId = id,
                        value = value
                    )
                }
            )
            fieldDefinitionRepository.replaceContactValues(contactId, input).foldApiError(
                onSuccess = { values ->
                    fieldValuesEpoch++
                    _uiState.update {
                        it.copy(
                            savingFieldDefinitionId = null,
                            fieldValuesByDefinitionId = values.associate { v ->
                                v.fieldDefinitionId to
                                    v.value
                            }
                        )
                    }
                },
                onError = { error ->
                    _uiState.update {
                        it.copy(
                            savingFieldDefinitionId = null,
                            error = error
                        )
                    }
                }
            )
        }
    }

    /**
     * M24: refresh the inline circle/tag editors. Needs the contact's VCard UID (the join-row
     * derivations are keyed on it), so it is only called once the contact has loaded. Failures
     * silently leave the sections empty — see the state fields' doc comment.
     */
    private fun loadCirclesAndTags(contact: ContactRecordResponse) {
        val uid = contact.uid
        if (uid.isNullOrBlank()) return
        viewModelScope.launch {
            circleRepository.circlesForContact(uid).foldApiError(
                onSuccess = { circles -> _uiState.update { it.copy(contactCircles = circles) } },
                onError = {}
            )
        }
        viewModelScope.launch {
            circleRepository.list().foldApiError(
                onSuccess = { circles -> _uiState.update { it.copy(allCircles = circles) } },
                onError = {}
            )
        }
        viewModelScope.launch {
            tagRepository.tagsForContact(uid).foldApiError(
                onSuccess = { tags -> _uiState.update { it.copy(contactTags = tags) } },
                onError = {}
            )
        }
        viewModelScope.launch {
            tagRepository.list().foldApiError(
                onSuccess = { tags -> _uiState.update { it.copy(allTags = tags) } },
                onError = {}
            )
        }
    }

    // --- Issue #220: External Links panel (ExternalIdentity) + Immich ---

    /**
     * Loads the contact's ExternalIdentity links, the Immich connection gate,
     * and the Immich link summary. Needs the VCardUID; a missing one is a
     * no-op. Failures silently leave the sections empty — the panel is
     * display-only and must never fail the screen.
     */
    private fun loadExternalLinks(contact: ContactRecordResponse) {
        val uid = contact.uid
        if (uid.isNullOrBlank()) return
        viewModelScope.launch {
            externalIdentityRepository.listForContact(uid).foldApiError(
                onSuccess = { identities ->
                    _uiState.update { it.copy(externalIdentities = identities) }
                },
                onError = {}
            )
        }
        viewModelScope.launch {
            immichRepository.isConfigured().foldApiError(
                onSuccess = { configured ->
                    _uiState.update {
                        it.copy(
                            immichConfigured = configured
                        )
                    }
                },
                onError = {}
            )
        }
        viewModelScope.launch {
            paperlessRepository.isConfigured().foldApiError(
                onSuccess = { configured ->
                    _uiState.update {
                        it.copy(
                            paperlessConfigured = configured
                        )
                    }
                },
                onError = {}
            )
        }
        viewModelScope.launch {
            seafileRepository.isConfigured().foldApiError(
                onSuccess = { configured ->
                    _uiState.update {
                        it.copy(
                            seafileConfigured = configured
                        )
                    }
                },
                onError = {}
            )
        }
        viewModelScope.launch {
            nextcloudRepository.isConfigured().foldApiError(
                onSuccess = { configured ->
                    _uiState.update {
                        it.copy(
                            nextcloudConfigured = configured
                        )
                    }
                },
                onError = {}
            )
        }
        viewModelScope.launch {
            externalActivityRepository.listForContact(uid).foldApiError(
                onSuccess = { activities ->
                    _uiState.update {
                        it.copy(
                            externalActivities = activities
                        )
                    }
                },
                onError = {}
            )
        }
        loadImmichSummary(uid)
    }

    /**
     * Issue #2646: a projected `ent-<linkId>` address or organization names the linked entity it
     * comes from. The names come from the contact's own links; only asked for when the record
     * actually carries a projected entry, and a failure leaves the generic "from a linked entity"
     * chip (never an error).
     */
    private fun loadProjectedEntityNames(contact: ContactRecordResponse) {
        val card = contact.card
        val hasProjected = card?.addresses.orEmpty().any { isProjectedElementId(it.id) } ||
            card?.organizations.orEmpty().any { isProjectedElementId(it.id) }
        if (!hasProjected || contact.id == 0) return
        viewModelScope.launch {
            entityRepository.linksForContact(contact.id).foldApiError(
                onSuccess = { links ->
                    _uiState.update { state ->
                        state.copy(
                            projectedEntityNames = links.associate { it.id to it.entityName }
                        )
                    }
                },
                onError = {}
            )
        }
    }

    /**
     * Issue #3172: the households this contact belongs to, with the contact's own role and the
     * co-members' names. Supplementary like the panels above: a failed lookup (or no household)
     * leaves the block empty, never an error.
     */
    private fun loadHouseholds(contact: ContactRecordResponse) {
        val uid = contact.vcardUid
        if (uid.isNullOrBlank()) return
        viewModelScope.launch {
            val households = householdRepository.listForMember(uid).getOrNull() ?: return@launch
            val coUids = households
                .flatMap { it.members }
                .map { it.memberVCardUid }
                .filter { it != uid }
                .distinct()
            // Names are best-effort: an unresolved co-member renders as "unknown".
            val resolved = if (coUids.isEmpty()) {
                emptyMap()
            } else {
                contactRepository.resolveByUid(coUids).getOrNull().orEmpty()
            }
            val blocks = households.map { mh ->
                ContactHouseholdBlock(
                    household = mh.household,
                    role = mh.members.firstOrNull { it.memberVCardUid == uid }?.role,
                    coMembers = mh.members
                        .filter { it.memberVCardUid != uid }
                        .map { m ->
                            val summary = resolved[m.memberVCardUid]
                            HouseholdCoMember(
                                uid = m.memberVCardUid,
                                contactId = summary?.id?.takeIf { it != 0 },
                                name = memberDisplayName(summary)
                            )
                        }
                )
            }
            _uiState.update { it.copy(contactHouseholds = blocks) }
        }
    }

    /**
     * Issue #1763: fetch the drill-down row counts. Each load is independent and
     * best-effort, exactly like the optional panels above — a failure leaves its
     * count null (the row still renders, just without a number) rather than
     * surfacing an error. Activities/notes/reminders are already on [contact].
     */

    private fun loadEntityCount(contact: ContactRecordResponse) {
        if (entitiesSupported != true || contact.id == 0) return
        viewModelScope.launch {
            entityRepository.linksForContact(contact.id).foldApiError(
                onSuccess = { links -> _uiState.update { it.copy(entityCount = links.size) } },
                onError = {}
            )
        }
    }

    private fun loadCounts(contact: ContactRecordResponse) {
        val uid = contact.vcardUid
        loadEntityCount(contact)
        if (!uid.isNullOrBlank()) {
            viewModelScope.launch {
                occasionObligationRepository.listForContact(uid).foldApiError(
                    onSuccess = { items ->
                        _uiState.update { it.copy(occasionCount = items.size) }
                    },
                    onError = {}
                )
            }
            viewModelScope.launch {
                lifeEventRepository.listForContact(uid).foldApiError(
                    onSuccess = { items ->
                        _uiState.update {
                            it.copy(
                                lifeEventCount = items.size
                            )
                        }
                    },
                    onError = {}
                )
            }
            viewModelScope.launch {
                giftRepository.listForContact(uid).foldApiError(
                    onSuccess = { items -> _uiState.update { it.copy(giftCount = items.size) } },
                    onError = {}
                )
            }
            viewModelScope.launch {
                preferenceRepository.listForContact(uid).foldApiError(
                    onSuccess = { items ->
                        // Count only what the Preferences screen lists (#2607).
                        val onGiftsScreen = items.count {
                            it.category == PreferenceCategory.CLOTHING_SIZE ||
                                PreferenceCategory.isGiftsTabCategory(it.category)
                        }
                        _uiState.update {
                            it.copy(
                                preferenceCount = items.size - onGiftsScreen,
                                giftShoppingNotesCount = onGiftsScreen
                            )
                        }
                    },
                    onError = {}
                )
            }
            viewModelScope.launch {
                conversationAgendaRepository.listForContact(uid).foldApiError(
                    onSuccess = { items -> _uiState.update { it.copy(agendaCount = items.size) } },
                    onError = {}
                )
            }
            viewModelScope.launch {
                relationshipEdgeRepository.listForContact(uid).foldApiError(
                    onSuccess = { items ->
                        _uiState.update {
                            it.copy(
                                relationshipCount = items.size
                            )
                        }
                    },
                    onError = {}
                )
            }
            viewModelScope.launch {
                cadencePolicyRepository.listForContact(uid).foldApiError(
                    onSuccess = { items -> _uiState.update { it.copy(cadenceCount = items.size) } },
                    onError = {}
                )
            }
        }
        if (contact.id != 0) {
            viewModelScope.launch {
                contactImageRepository.photos(contact.id).foldApiError(
                    onSuccess = { photos ->
                        // The server caps the list at 200 with no has_more flag.
                        val complete = photos.size < PHOTO_LIST_CAP
                        _uiState.update {
                            it.copy(photoCount = if (complete) photos.size else null)
                        }
                    },
                    onError = {}
                )
            }
            viewModelScope.launch {
                attachmentRepository.list(contact.id).foldApiError(
                    onSuccess = { page ->
                        _uiState.update {
                            it.copy(
                                attachmentCount = page.total
                            )
                        }
                    },
                    onError = {}
                )
            }
        }
    }

    private fun loadImmichSummary(uid: String) {
        viewModelScope.launch {
            immichRepository.getContactSummary(uid).foldApiError(
                onSuccess = { summary -> _uiState.update { it.copy(immichSummary = summary) } },
                onError = {}
            )
        }
    }

    /** Delete an ExternalIdentity link (or unlink Immich) — confirms first in the UI. */
    fun deleteExternalIdentity(id: String) {
        if (_uiState.value.isExternalLinkMutating) return
        viewModelScope.launch {
            _uiState.update { it.copy(isExternalLinkMutating = true, error = null) }
            externalIdentityRepository.delete(id).foldApiError(
                onSuccess = {
                    _uiState.update { it.copy(isExternalLinkMutating = false) }
                    _uiState.value.contact?.let { loadExternalLinks(it) }
                },
                onError = { error ->
                    _uiState.update {
                        it.copy(
                            isExternalLinkMutating = false,
                            error = error
                        )
                    }
                }
            )
        }
    }

    /**
     * Unlink a contact's Immich person via the dedicated endpoint (keeps its
     * ExternalActivity history), then refresh the panel.
     */
    fun unlinkImmichPerson() {
        val uid = _uiState.value.contact?.uid ?: return
        if (_uiState.value.isExternalLinkMutating) return
        viewModelScope.launch {
            _uiState.update { it.copy(isExternalLinkMutating = true, error = null) }
            immichRepository.unlinkPerson(uid).foldApiError(
                onSuccess = {
                    _uiState.update {
                        it.copy(
                            isExternalLinkMutating = false,
                            immichSummary = null
                        )
                    }
                    _uiState.value.contact?.let { loadExternalLinks(it) }
                },
                onError = { error ->
                    _uiState.update {
                        it.copy(
                            isExternalLinkMutating = false,
                            error = error
                        )
                    }
                }
            )
        }
    }

    /**
     * Issue #836: the manual "sync now" trigger. Guarded by its own
     * [ContactDetailUiState.immichSyncing] flag, not [isExternalLinkMutating]
     * — web keeps sync's in-flight state independent of delete/unlink. On
     * success, reloads the whole panel (identities, Immich summary, and
     * external activities) like web's post-sync refresh.
     */
    fun syncImmich() {
        val contact = _uiState.value.contact ?: return
        if (_uiState.value.immichSyncing) return
        viewModelScope.launch {
            _uiState.update { it.copy(immichSyncing = true, error = null) }
            immichRepository.syncNow().foldApiError(
                onSuccess = {
                    _uiState.update { it.copy(immichSyncing = false) }
                    loadExternalLinks(contact)
                },
                onError = { error ->
                    _uiState.update { it.copy(immichSyncing = false, error = error) }
                }
            )
        }
    }

    // --- Issue #219: the Immich "choose from Immich" profile-photo flow ---

    /** Fetch the user's Immich people for the link step (called once when the picker opens). */
    fun loadImmichPeople() {
        if (_uiState.value.immichPeopleLoading) return
        viewModelScope.launch {
            _uiState.update { it.copy(immichPeopleLoading = true, error = null) }
            immichRepository.listPeople().foldApiError(
                onSuccess = { people ->
                    _uiState.update { it.copy(immichPeople = people, immichPeopleLoading = false) }
                },
                onError = { error ->
                    _uiState.update {
                        it.copy(
                            immichPeopleLoading = false,
                            error = error
                        )
                    }
                }
            )
        }
    }

    /**
     * Link an Immich person to this contact (writes the ExternalIdentity),
     * then refresh the panel and load the person's recent photos for browsing.
     */
    fun linkImmichPerson(person: ImmichPerson) {
        val contact = _uiState.value.contact
        val uid = contact?.uid ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(error = null) }
            immichRepository.linkPerson(uid, person).foldApiError(
                onSuccess = {
                    loadExternalLinks(contact)
                    loadImmichAssets()
                },
                onError = { error -> _uiState.update { it.copy(error = error) } }
            )
        }
    }

    /** Fetch the linked person's recent photos for the browse step. */
    fun loadImmichAssets() {
        val uid = _uiState.value.contact?.uid ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(immichAssetsLoading = true, error = null) }
            immichRepository.listContactAssets(uid).foldApiError(
                onSuccess = { assets ->
                    _uiState.update { it.copy(immichAssets = assets, immichAssetsLoading = false) }
                },
                onError = { error ->
                    _uiState.update {
                        it.copy(
                            immichAssetsLoading = false,
                            error = error
                        )
                    }
                }
            )
        }
    }

    /**
     * Fetch a chosen photo's bytes for cropping+upload. [assetId] null means
     * the linked person's primary thumbnail; otherwise one of the assets from
     * [loadImmichAssets]. Bytes are handed to [onBytes] (called on the main
     * thread); failures surface via the screen's snackbar.
     */
    fun pickImmichAsset(assetId: String?, onBytes: (ByteArray) -> Unit) {
        val uid = _uiState.value.contact?.uid ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(error = null) }
            val result = if (assetId == null) {
                immichRepository.getThumbnailBytes(uid)
            } else {
                immichRepository.getAssetImageBytes(uid, assetId)
            }
            result.foldApiError(
                onSuccess = { bytes -> onBytes(bytes) },
                onError = { error -> _uiState.update { it.copy(error = error) } }
            )
        }
    }

    // --- Issue #236: Paperless/Seafile/Nextcloud create/link pickers ---
    //
    // Each dialog's open/close visibility is local Compose state in
    // ContactDetailScreen (mirroring immichPickerOpen); this ViewModel only
    // owns the data (lists, loading flags, browse position). Tapping an item
    // fires the link call and the screen closes its dialog immediately —
    // success refreshes the panel, failure surfaces via `state.error`, the
    // same fire-and-refresh shape as `linkImmichPerson`/`deleteExternalIdentity`.

    /** Fetch the full Paperless document list once (client-side filter happens in the dialog). */
    fun loadPaperlessDocuments() {
        if (_uiState.value.paperlessDocumentsLoading) return
        viewModelScope.launch {
            _uiState.update { it.copy(paperlessDocumentsLoading = true, error = null) }
            paperlessRepository.searchDocuments().foldApiError(
                onSuccess = { documents ->
                    _uiState.update {
                        it.copy(
                            paperlessDocuments = documents,
                            paperlessDocumentsLoading = false
                        )
                    }
                },
                onError = { error ->
                    _uiState.update {
                        it.copy(
                            paperlessDocumentsLoading = false,
                            error = error
                        )
                    }
                }
            )
        }
    }

    /** Link a Paperless document to this contact, then refresh the External Links panel. */
    fun linkPaperlessDocument(document: PaperlessDocument) {
        val contact = _uiState.value.contact ?: return
        val uid = contact.uid ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(error = null) }
            paperlessRepository.linkDocument(uid, document.id.toString()).foldApiError(
                onSuccess = { loadExternalLinks(contact) },
                onError = { error -> _uiState.update { it.copy(error = error) } }
            )
        }
    }

    /** Fetch the user's Seafile libraries for the picker's top level. */
    fun loadSeafileLibraries() {
        if (_uiState.value.seafileBrowseLoading) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    seafileBrowseLoading = true,
                    error = null,
                    seafileBrowseRepoId = null,
                    seafileBrowsePath = "/"
                )
            }
            seafileRepository.listLibraries().foldApiError(
                onSuccess = { libraries ->
                    _uiState.update {
                        it.copy(
                            seafileLibraries = libraries,
                            seafileBrowseLoading = false
                        )
                    }
                },
                onError = { error ->
                    _uiState.update {
                        it.copy(
                            seafileBrowseLoading = false,
                            error = error
                        )
                    }
                }
            )
        }
    }

    /** Enter a Seafile library or subdirectory (path defaults to the library root). */
    fun enterSeafileDir(repoId: String, path: String = "/") {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    seafileBrowseLoading = true,
                    error = null,
                    seafileBrowseRepoId = repoId,
                    seafileBrowsePath = path
                )
            }
            seafileRepository.listDir(repoId, path).foldApiError(
                onSuccess = { items ->
                    _uiState.update {
                        it.copy(
                            seafileBrowseItems = items,
                            seafileBrowseLoading = false
                        )
                    }
                },
                onError = { error ->
                    _uiState.update {
                        it.copy(
                            seafileBrowseLoading = false,
                            error = error
                        )
                    }
                }
            )
        }
    }

    /** Step up one Seafile directory level, or back out to the library list from a root. */
    fun backSeafileDir() {
        val repoId = _uiState.value.seafileBrowseRepoId ?: return
        val parent = parentDirPath(_uiState.value.seafileBrowsePath)
        if (parent == null) {
            loadSeafileLibraries()
        } else {
            enterSeafileDir(repoId, parent)
        }
    }

    /** Link a Seafile file to this contact, then refresh the External Links panel. */
    fun linkSeafileItem(item: SeafileItem) {
        val contact = _uiState.value.contact ?: return
        val uid = contact.uid ?: return
        val repoId = _uiState.value.seafileBrowseRepoId ?: return
        val path = joinDirPath(_uiState.value.seafileBrowsePath, item.name)
        viewModelScope.launch {
            _uiState.update { it.copy(error = null) }
            seafileRepository.linkItem(
                uid,
                SeafileLinkRequest(
                    repoId = repoId,
                    path = path,
                    name = item.name,
                    type = item.type,
                    size = item.size.takeIf { it > 0 },
                    mtime = item.mtime.takeIf { it > 0 }
                )
            ).foldApiError(
                onSuccess = { loadExternalLinks(contact) },
                onError = { error -> _uiState.update { it.copy(error = error) } }
            )
        }
    }

    /** Browse a Nextcloud directory (path defaults to the dav root). */
    fun loadNextcloudDir(path: String = "/") {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    nextcloudBrowseLoading = true,
                    error = null,
                    nextcloudBrowsePath = path
                )
            }
            nextcloudRepository.listDir(path).foldApiError(
                onSuccess = { items ->
                    _uiState.update {
                        it.copy(
                            nextcloudBrowseItems = items,
                            nextcloudBrowseLoading = false
                        )
                    }
                },
                onError = { error ->
                    _uiState.update {
                        it.copy(
                            nextcloudBrowseLoading = false,
                            error = error
                        )
                    }
                }
            )
        }
    }

    /** Link a Nextcloud file to this contact, then refresh the External Links panel. */
    fun linkNextcloudItem(item: WebDAVItem) {
        val contact = _uiState.value.contact ?: return
        val uid = contact.uid ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(error = null) }
            nextcloudRepository.linkItem(uid, item).foldApiError(
                onSuccess = { loadExternalLinks(contact) },
                onError = { error -> _uiState.update { it.copy(error = error) } }
            )
        }
    }

    // --- M24: top-level actions (delete / archive / unarchive / export) ---

    /**
     * Soft-delete the contact. On success the screen navigates back (a screen bound to a
     * deleted contact is stale); the list screen refetches on resume and the row disappears.
     */
    fun deleteContact() {
        if (contactId == 0 || _uiState.value.isMutating) return
        viewModelScope.launch {
            _uiState.update { it.copy(isMutating = true, error = null) }
            contactRepository.deleteContact(
                contactId,
                _uiState.value.contact?.revision
            ).foldApiError(
                onSuccess = {
                    _uiState.update { it.copy(isMutating = false) }
                    _events.value = ContactDetailEvent.ContactDeleted
                },
                onError = { error ->
                    _uiState.update {
                        if (error is ApiError.PreconditionFailed) {
                            it.copy(isMutating = false, conflict = true)
                        } else {
                            it.copy(isMutating = false, error = error)
                        }
                    }
                }
            )
        }
    }

    /** Conflict dialog "Not now": nothing was deleted; leave the screen as it is. */
    fun onConflictDismissed() = _uiState.update { it.copy(conflict = false) }

    /** Conflict dialog "Load latest version": refetch the server's copy, then the user may retry. */
    fun onConflictLoadLatest() {
        _uiState.update { it.copy(conflict = false) }
        load()
    }

    /**
     * A successful favorite flip bumps the contact's server revision (the backend's `Update`
     * fires the revision hook) but its response carries no revision, so re-read it — otherwise a
     * later delete would send a stale `If-Match` and 412 against our own write. Best-effort: on
     * failure the next delete just surfaces the conflict dialog.
     */
    private suspend fun refreshRevision() {
        contactRepository.getContact(contactId).getOrNull()?.let { fresh ->
            _uiState.update {
                it.copy(
                    contact = it.contact?.copy(revision = fresh.revision, etag = fresh.etag)
                )
            }
        }
    }

    /**
     * Archive (true) or unarchive (false) the contact, matching web's semantics — archive
     * retires the contact's reminders server-side; the contact stays visible on this screen
     * and the action menu flips. Reloads the contact afterwards so the archived flag (and
     * cache) reflect the change.
     */
    fun setArchived(archived: Boolean) {
        if (contactId == 0 || _uiState.value.isMutating) return
        viewModelScope.launch {
            _uiState.update { it.copy(isMutating = true, error = null) }
            val result = if (archived) {
                contactRepository.archiveContact(contactId)
            } else {
                contactRepository.unarchiveContact(contactId)
            }
            result.foldApiError(
                onSuccess = {
                    _uiState.update { it.copy(isMutating = false) }
                    load()
                },
                onError = { error ->
                    _uiState.update { it.copy(isMutating = false, error = error) }
                }
            )
        }
    }

    /**
     * Export this contact as vCard 4.0 (version == null) or 3.0 (version == 3), emitting
     * [ContactDetailEvent.ExportReady] with the raw file bytes for the share sheet.
     */
    fun exportVcf(version: Int? = null) {
        val uid = _uiState.value.contact?.uid
        if (uid.isNullOrBlank() || _uiState.value.isMutating) return
        viewModelScope.launch {
            _uiState.update { it.copy(isMutating = true, error = null) }
            contactRepository.exportContactVcf(uid, version).foldApiError(
                onSuccess = { bytes ->
                    _uiState.update { it.copy(isMutating = false) }
                    _events.value = ContactDetailEvent.ExportReady(version, bytes)
                },
                onError = { error ->
                    _uiState.update { it.copy(isMutating = false, error = error) }
                }
            )
        }
    }

    /**
     * Issue #3358: fetch this contact's Markdown document (`GET /contacts/{id}/export.md`) and
     * emit [ContactDetailEvent.MarkdownReady] for [mode]. Uses the API's default sensitivity
     * scope, like the single-contact vCard export: private/secret rows stay out. A failure
     * (including a contact that is no longer this account's) emits nothing and surfaces the
     * translated error through the screen's snackbar.
     */
    fun exportMarkdown(mode: MarkdownExportMode) {
        val id = _uiState.value.contact?.id
        if (id == null || _uiState.value.isMutating) return
        viewModelScope.launch {
            _uiState.update { it.copy(isMutating = true, error = null) }
            contactRepository.exportContactMarkdown(id, includeSensitive = false).foldApiError(
                onSuccess = { document ->
                    _uiState.update { it.copy(isMutating = false) }
                    _events.value = ContactDetailEvent.MarkdownReady(mode, document)
                },
                onError = { error ->
                    _uiState.update { it.copy(isMutating = false, error = error) }
                }
            )
        }
    }

    /**
     * Upload a new profile photo (bytes read from the gallery picker, ≤
     * [MAX_PHOTO_SIZE_BYTES] — the screen guards the size before reading, the
     * server re-enforces it). On success the contact is reloaded so the new
     * `photoThumbnail`/`card.photoUri` renders immediately (mirroring web's
     * post-upload refresh); failures (size, demo-mode 403, network) surface
     * through the existing snackbar path.
     */
    fun uploadPhoto(bytes: ByteArray, mimeType: String) {
        if (contactId == 0 || _uiState.value.isMutating) return
        viewModelScope.launch {
            _uiState.update { it.copy(isMutating = true, error = null) }
            contactRepository.uploadPhoto(contactId, bytes, mimeType).foldApiError(
                onSuccess = {
                    _uiState.update { it.copy(isMutating = false) }
                    load()
                },
                onError = { error ->
                    _uiState.update { it.copy(isMutating = false, error = error) }
                }
            )
        }
    }

    // --- Issue #212: favorite toggle (web #173) ---

    /**
     * Bumped when a star toggle or a target-closeness write starts and again when it settles. A
     * [load] that started under an older epoch fetched those values before (or during) the
     * write, so its copies are stale and must not overwrite the write's state (issue #1567: the
     * E2E saw the star snap back to filled after a successful un-star; issue #4186).
     */
    private var writeEpoch = 0

    private fun ContactRecordResponse.withWritesFrom(
        current: ContactRecordResponse?,
        epochAtStart: Int
    ): ContactRecordResponse {
        if (current == null || epochAtStart == writeEpoch) return this
        val envelope = crm ?: CRMEnvelope()
        return copy(
            isFavorite = current.isFavorite,
            crm = envelope.copy(targetCloseness = current.crm?.targetCloseness)
        )
    }

    /** False when either revision is unknown (older server). */
    private fun ContactRecordResponse.isOlderThan(current: ContactRecordResponse?): Boolean {
        val fetched = revision ?: return false
        val shown = current?.revision ?: return false
        return fetched < shown
    }

    /**
     * Toggles the contact's favorite flag in the detail header, mirroring web
     * `ContactDetailPage.handleToggleFavorite`: optimistic into state, with a
     * rollback on failure so the star can never silently disagree with the
     * database. The repository updates the Room mirror on success so the
     * flag survives offline; the next full load reconciles from the server.
     */
    fun toggleFavorite() {
        val contact = _uiState.value.contact ?: return
        val wasFavorite = contact.isFavorite
        writeEpoch++
        viewModelScope.launch {
            _uiState.update { it.copy(contact = it.contact?.copy(isFavorite = !wasFavorite)) }
            val result = if (wasFavorite) {
                contactRepository.unfavoriteContact(contactId)
            } else {
                contactRepository.favoriteContact(contactId)
            }
            writeEpoch++
            if (result.isSuccess) refreshRevision()
            result.foldApiError(
                onSuccess = {},
                onError = { error ->
                    _uiState.update {
                        it.copy(
                            contact = it.contact?.copy(isFavorite = wasFavorite),
                            error = error
                        )
                    }
                }
            )
        }
    }

    // --- Issue #1798 (ADR 0023 amendment): target closeness -----------------

    /**
     * Set the contact's target closeness ([tier] non-null) or clear it (null),
     * mirroring web's `handleSetTargetCloseness`. The write bumps the contact's
     * revision exactly like a favorite toggle, so re-read it afterwards; the
     * score is refetched because Recency/Frequency now normalize against the
     * target's interval. The response may carry a cadence-policy offer, which
     * the offer dialog surfaces. On failure the contact is left untouched and
     * the error surfaces through the snackbar path.
     */
    fun setTargetCloseness(tier: String?) {
        if (contactId == 0) return
        writeEpoch++
        viewModelScope.launch {
            val result = if (tier == null) {
                contactRepository.clearTargetCloseness(contactId)
            } else {
                contactRepository.setTargetCloseness(contactId, tier)
            }
            writeEpoch++
            result.foldApiError(
                onSuccess = { response ->
                    _uiState.update { state ->
                        val crm = (state.contact?.crm ?: CRMEnvelope())
                            .copy(targetCloseness = response.targetCloseness)
                        state.copy(
                            contact = state.contact?.copy(crm = crm),
                            cadencePolicyOffer = response.cadencePolicyOffer
                        )
                    }
                    loadScore()
                },
                onError = { error ->
                    _uiState.update { it.copy(error = error) }
                }
            )
            // The write bumps the revision exactly like a favorite toggle; re-read
            // it in this coroutine so a later delete doesn't send a stale If-Match.
            if (result.isSuccess) refreshRevision()
        }
    }

    /**
     * Accept the pending cadence-policy offer: create it from the exact body the
     * server returned, clear the dialog, and refetch the score so the resolved
     * interval source flips from `target_tier` to `cadence_policy`. A failure
     * keeps the offer so the user can retry, surfacing through [error].
     */
    fun acceptCadenceOffer() {
        val offer = _uiState.value.cadencePolicyOffer ?: return
        viewModelScope.launch {
            cadencePolicyRepository.create(offer).foldApiError(
                onSuccess = {
                    _uiState.update { it.copy(cadencePolicyOffer = null) }
                    loadScore()
                },
                onError = { error ->
                    _uiState.update { it.copy(error = error) }
                }
            )
        }
    }

    /** Dismiss the offer. Makes no request: the target stays set with no policy. */
    fun dismissCadenceOffer() = _uiState.update { it.copy(cadencePolicyOffer = null) }

    // --- T90 / issue #831: "Mark as Me" self-contact pointer (web parity) ---

    /**
     * Set/clear the caller's "Me" contact pointer for this contact, mirroring
     * web `ContactDetailPage.handleToggleMe`. Unlike [toggleFavorite], the
     * source of truth ([ContactDetailUiState.selfContactVCardUid]) lives in
     * `SessionState`, not local optimistic state — [AuthRepository] updates
     * it on success, so the next `observeSession()` emission (collected in
     * [init]) updates this screen and every other screen showing a "You"
     * badge, not just this one. A failure leaves the pointer untouched and
     * surfaces through the existing error/snackbar path.
     */
    fun toggleMe() {
        val uid = _uiState.value.contact?.uid ?: return
        if (_uiState.value.isMutating) return
        val newUid = if (_uiState.value.selfContactVCardUid == uid) null else uid
        viewModelScope.launch {
            _uiState.update { it.copy(isMutating = true, error = null) }
            authRepository.updateSelfContact(newUid).foldApiError(
                onSuccess = {
                    _uiState.update { it.copy(isMutating = false) }
                    // Issue #2206 (backend #2193): marking/unmarking flips `ambient` and bumps
                    // the contact's revision server-side, so re-read it (and the score, which
                    // depends on ambient) or the next save would 412 against our own write.
                    load()
                },
                onError = { error ->
                    _uiState.update { it.copy(isMutating = false, error = error) }
                }
            )
        }
    }

    // --- M24: inline circle/tag editors ---

    /** Add [circle]'s membership for this contact (needs the VCard UID; no-op without one). */
    fun addCircle(circle: Circle) {
        val uid = _uiState.value.contact?.uid ?: return
        viewModelScope.launch {
            circleRepository.addMember(circle.id, uid).foldApiError(
                onSuccess = { reloadMemberships() },
                onError = { error -> _uiState.update { it.copy(error = error) } }
            )
        }
    }

    fun removeCircle(circle: Circle) {
        val uid = _uiState.value.contact?.uid ?: return
        viewModelScope.launch {
            circleRepository.removeMember(circle.id, uid).foldApiError(
                onSuccess = { reloadMemberships() },
                onError = { error -> _uiState.update { it.copy(error = error) } }
            )
        }
    }

    /** Tag this contact with [tag] (needs the VCard UID; no-op without one). */
    fun addTag(tag: Tag) {
        val uid = _uiState.value.contact?.uid ?: return
        viewModelScope.launch {
            tagRepository.addContact(tag.id, uid).foldApiError(
                onSuccess = { reloadMemberships() },
                onError = { error -> _uiState.update { it.copy(error = error) } }
            )
        }
    }

    fun removeTag(tag: Tag) {
        val uid = _uiState.value.contact?.uid ?: return
        viewModelScope.launch {
            tagRepository.removeContact(tag.id, uid).foldApiError(
                onSuccess = { reloadMemberships() },
                onError = { error -> _uiState.update { it.copy(error = error) } }
            )
        }
    }

    /** Refetch the join-row derivations after a membership/tagging write. */
    private fun reloadMemberships() {
        _uiState.value.contact?.let { loadCirclesAndTags(it) }
    }

    /** Complete a reminder from the timeline; reload the contact so the list refreshes. */
    fun completeReminder(id: Int) {
        viewModelScope.launch {
            reminderRepository.complete(id).foldApiError(
                onSuccess = { load() },
                onError = { error ->
                    _uiState.update { it.copy(error = error) }
                }
            )
        }
    }

    fun onErrorShown() {
        _uiState.update { it.copy(errorRes = null, error = null) }
    }

    fun onEventShown() {
        _events.value = null
    }

    companion object {
        /**
         * The 10MB cap the backend's `AddPhotoToContact` enforces
         * (`backend/controllers/photo_controller.go`). The screen probes the
         * picked file's declared size against this BEFORE reading it into
         * memory (reading a multi-GB video would OOM the app), and keeps the
         * same bound as a post-read backstop for providers that report no size.
         */
        const val MAX_PHOTO_SIZE_BYTES = 10 * 1024 * 1024
    }
}

/** `GET /contacts/:id/photos` returns at most this many photos (issue #3201). */
private const val PHOTO_LIST_CAP = 200
