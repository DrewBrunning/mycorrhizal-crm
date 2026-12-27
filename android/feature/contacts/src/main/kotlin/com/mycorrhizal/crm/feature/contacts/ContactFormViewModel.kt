package com.mycorrhizal.crm.feature.contacts

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.CircleRepository
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.LinkFieldTypeRepository
import com.mycorrhizal.crm.domain.repository.MapRepository
import com.mycorrhizal.crm.domain.repository.TagRepository
import com.mycorrhizal.crm.model.network.Address
import com.mycorrhizal.crm.model.network.Anniversary
import com.mycorrhizal.crm.model.network.AnniversaryDate
import com.mycorrhizal.crm.model.network.CRMEnvelope
import com.mycorrhizal.crm.model.network.Card
import com.mycorrhizal.crm.model.network.CardNote
import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.model.network.ContactFieldKey
import com.mycorrhizal.crm.model.network.ContactRecordInput
import com.mycorrhizal.crm.model.network.ContactRecordResponse
import com.mycorrhizal.crm.model.network.DEFAULT_ENABLED_CONTACT_FIELDS
import com.mycorrhizal.crm.model.network.Email
import com.mycorrhizal.crm.model.network.EntryPeriod
import com.mycorrhizal.crm.model.network.GeocodeDraftRequest
import com.mycorrhizal.crm.model.network.GrammaticalGender
import com.mycorrhizal.crm.model.network.LanguagePref
import com.mycorrhizal.crm.model.network.LinkFieldType
import com.mycorrhizal.crm.model.network.Name
import com.mycorrhizal.crm.model.network.NameComponent
import com.mycorrhizal.crm.model.network.Nickname
import com.mycorrhizal.crm.model.network.OnlineService
import com.mycorrhizal.crm.model.network.OrgUnit
import com.mycorrhizal.crm.model.network.Organization
import com.mycorrhizal.crm.model.network.PersonalInfo
import com.mycorrhizal.crm.model.network.Phone
import com.mycorrhizal.crm.model.network.Pronouns
import com.mycorrhizal.crm.model.network.Resource
import com.mycorrhizal.crm.model.network.SpeakToAs
import com.mycorrhizal.crm.model.network.Tag
import com.mycorrhizal.crm.model.network.Title
import com.mycorrhizal.crm.model.network.addressRowKey
import com.mycorrhizal.crm.model.network.isGeocodable
import com.mycorrhizal.crm.model.network.isProjectedElementId
import com.mycorrhizal.crm.model.network.ownAddresses
import com.mycorrhizal.crm.model.network.ownOrganizations
import com.mycorrhizal.crm.model.network.resolveEnabledFields
import com.mycorrhizal.crm.model.network.upsertEntryPeriod
import com.mycorrhizal.crm.model.network.yearTemporalRange
import com.mycorrhizal.crm.model.util.formatForEdit
import com.mycorrhizal.crm.model.util.parsePartialDateForEdit
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.foldApiError
import com.mycorrhizal.crm.ui.R
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Editable form state for a contact's core Card fields. Field text lives
 * here (single source of truth for the form screen); [toInput] assembles the
 * neutral Card/CRM the backend accepts.
 *
 * M24: `circles`/`tags` are selected **existing** circle/tag names (chips + dropdown — the
 * ticket's "autocomplete of existing circles, not a free-text comma-separated field"), and
 * memberships are applied through the CircleMember/ContactTag sub-resources on save, exactly
 * like the web's AddContactDialog. `allCircles`/`allTags` back the add menus.
 */
data class ContactFormState(
    val contactId: Int? = null,
    val givenName: String = "",
    val prefix: String = "",
    val middleName: String = "",
    val surname: String = "",
    val suffix: String = "",
    val nickname: String = "",
    // M24: envelope-side entity kind (human|animal) — the backend default is human, matching
    // web's AddContactDialog. Deliberately never gated by a ContactFieldKey — web never lists
    // it in contactFields.ts, same always-shown treatment as givenName/surname.
    val kind: String = KIND_HUMAN,
    // Issue #832: Card.kind (RFC 9553 §2.1.4: individual/group/org/location/application/device)
    // — the real `cardKind` toggle key, distinct from [kind] above (crm.kind, human/animal).
    // Blank means "no kind set"; unlike the free-text preserve-on-blank fields below, this is a
    // controlled dropdown with an explicit "None" option, so blank is a deliberate clear, not
    // "untouched" (see toInput).
    val cardKind: String = "",
    // Issue #1734: crm.ambient. Null = the contact has no flag ("absent"); the switch reads
    // `ambient == true`. Kept three-state so an untouched form sends back exactly what it read
    // (null stays absent, true stays true) -- the server keeps the stored value for an absent
    // key, so only an explicit toggle ever writes `false`.
    val ambient: Boolean? = null,
    // M24: the card's default language tag; defaults to the device locale on create, mirroring
    // web's defaultLanguage() (i18n.language).
    val language: String = "",
    // T81: the loaded Email/Phone objects, not scalars — id/contexts/pref/features/label
    // ride along untouched through edit and save. The single default row (create mode, or
    // a loaded record with none) is a genuinely new entry, so the phone gets the same
    // `cell` default a form-added row gets; see PhoneSpec.blank()'s doc comment for why.
    val emails: List<Email> = listOf(Email(address = "")),
    val phones: List<Phone> = listOf(Phone(number = "", label = "cell")),
    // M7: the rest of the neutral Card's editable field groups. All hold the REAL loaded
    // objects — edits go through MultiValueSpec.withValue/withType, which are guaranteed
    // `.copy()`s (the editor never reconstructs), so id/contexts/pref/service/… survive.
    // Organizations are the exception: like the web, only the first organization's name
    // + department are surfaced as plain strings and mapped to `organizations[0]` on
    // save (extra organizations are preserved untouched).
    val addresses: List<Address> = emptyList(),
    // ADR 0031 / issue #1287: address row keys with a geocode lookup in flight, and the
    // failure message for the ones whose lookup failed.
    val geocodeInFlight: Set<String> = emptySet(),
    /** The active profile is on-device: the embedded backend has no geocode routes. */
    val localProfile: Boolean = false,
    val geocodeErrors: Map<String, ApiError> = emptyMap(),
    /** Row keys whose lookup answered after the address was edited, so the result was dropped. */
    val geocodeAddressChanged: Set<String> = emptySet(),
    /** #3205: ISO codes the address country picker lists first (display only, not form data). */
    val favouriteCountries: List<String> = emptyList(),
    val organizationName: String = "",
    val department: String = "",
    val titles: List<Title> = emptyList(),
    // ADR 0025 (#1233): the whole-years organization / job-title period the
    // professional section edits (either side may be blank), plus the full
    // period list for entries edited elsewhere (addresses) and everything the
    // form doesn't surface. `periods` is the round-trip source of truth: the
    // PUT is a full overwrite, so an omitted period is deleted.
    val organizationPeriodStart: String = "",
    val organizationPeriodEnd: String = "",
    val jobTitlePeriodStart: String = "",
    val jobTitlePeriodEnd: String = "",
    val periods: List<EntryPeriod> = emptyList(),
    val imppAddresses: List<OnlineService> = emptyList(),
    val socialProfiles: List<OnlineService> = emptyList(),
    val otherOnlineServices: List<OnlineService> = emptyList(),
    val links: List<Resource> = emptyList(),
    val personalInfo: List<PersonalInfo> = emptyList(),
    val birthday: String = "",
    // Issue #832: fields with no prior Android UI. `anniversaries` holds every
    // non-`birth` entry (wedding/death/extra births) — `birthday` above keeps
    // owning the `kind=="birth"` entry via mergeAnniversaries; the two lists
    // are merged back together on save.
    val gender: String = "",
    val preferredLanguages: List<LanguagePref> = emptyList(),
    val pronouns: List<Pronouns> = emptyList(),
    val grammaticalGenders: List<GrammaticalGender> = emptyList(),
    val keywords: List<String> = emptyList(),
    val anniversaries: List<Anniversary> = emptyList(),
    val cardNotes: List<CardNote> = listOf(CardNote(note = "")),
    // M24: selected circle/tag names. In edit mode these initialize from the join-row
    // derivations (circlesForContact/tagsForContact), not the legacy flat `crm.circles`.
    val circles: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    // M7: Tier 3 — CRM-envelope strings that appeared in neither form nor detail.
    val howWeMet: String = "",
    val workInformation: String = "",
    val contactInformation: String = "",
    val allCircles: List<Circle> = emptyList(),
    val allTags: List<Tag> = emptyList(),
    // Issue #3874/#3889: the user's link field types registry (loaded once from the
    // repository; empty when the load fails/returns nothing). The suggestion lists are
    // derived from it at load time so the editor does no filtering by category.
    val linkFieldTypes: List<LinkFieldType> = emptyList(),
    val serviceSuggestionsMessaging: List<String> = emptyList(),
    val serviceSuggestionsAll: List<String> = emptyList(),
    // Issue #832 (web parity): which fields the settings screen has enabled. Resolved from
    // SessionState via resolveEnabledFields — see ContactDetailUiState.enabledFields's doc.
    val enabledFields: Set<ContactFieldKey> = DEFAULT_ENABLED_CONTACT_FIELDS,
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    @StringRes val errorRes: Int? = null,
    val error: ApiError? = null,
    /** ADR 0008: the save was rejected with 412 — the contact changed elsewhere since it loaded. */
    val conflict: Boolean = false,
    /** Issue #1751: the editable state the form opened with, for [isDirty]. */
    val baseline: ContactFormState? = null
) {
    val isEdit: Boolean get() = contactId != null

    /** True once the user has changed anything that a save would persist. Transient
     *  loading/error/geocode and reference-data fields are excluded so an async load
     *  can never make an untouched form look dirty. */
    val isDirty: Boolean get() = baseline != null && editableSnapshot() != baseline

    private fun editableSnapshot(): ContactFormState = copy(
        isLoading = false,
        isSaving = false,
        errorRes = null,
        error = null,
        conflict = false,
        geocodeInFlight = emptySet(),
        geocodeErrors = emptyMap(),
        geocodeAddressChanged = emptySet(),
        favouriteCountries = emptyList(),
        allCircles = emptyList(),
        allTags = emptyList(),
        linkFieldTypes = emptyList(),
        serviceSuggestionsMessaging = emptyList(),
        serviceSuggestionsAll = emptyList(),
        enabledFields = emptySet(),
        localProfile = false,
        baseline = null
    )

    /** Snapshot for the ViewModel to store as [baseline] after the form is fully loaded. */
    fun snapshotForBaseline(): ContactFormState = editableSnapshot()

    /** True when the form has at least one given name — the backend's
     *  invariant (controller checks firstname != ""). */
    val hasName: Boolean get() = givenName.isNotBlank()

    /**
     * Assemble the ContactRecordInput to send. In edit mode this merges onto
     * [base] so fields the form does not model — media, extra nicknames/notes,
     * anniversaries beyond birth, speakToAs, preferredLanguages, calendars,
     * contactUris, relatedTo, … — survive a save; the backend PUT is a full
     * overwrite, so a rebuild-from-scratch would silently delete them. Every
     * field the form DOES model (M7: email/phone/address/online-service/link/
     * title/personalInfo lists plus organization, CRM strings) is assembled
     * from its real loaded objects via `.copy()`, so per-entry metadata the
     * editor chose not to surface rides along too. In create mode [base] is
     * null and everything comes from the form.
     */
    fun toInput(base: ContactRecordResponse?): ContactRecordInput {
        val baseCard = base?.card ?: Card()
        val baseCrm = base?.crm ?: CRMEnvelope()

        val card = baseCard.copy(
            language = language.ifBlank { baseCard.language },
            // Issue #832: a controlled dropdown, not a text field — an explicit "None"
            // selection is a deliberate clear, so this does NOT preserve-on-blank the way
            // howWeMet/workInformation/contactInformation below do.
            kind = cardKind.ifBlank { null },
            name = mergeName(baseCard.name),
            nicknames = if (nickname.isNotBlank()) {
                (
                    baseCard.nicknames.orEmpty().let { existing ->
                        if (existing.isEmpty()) {
                            listOf(Nickname(name = nickname.trim()))
                        } else {
                            listOf(existing.first().copy(name = nickname.trim())) + existing.drop(1)
                        }
                    }
                    )
            } else {
                baseCard.nicknames
            },
            // T81/M7: copy onto the loaded entry, never reconstruct — a blank/whitespace value
            // drops the row (matching the old behavior), but every field the form doesn't
            // surface (id, contexts, pref, features, label) rides along untouched on every
            // entry that survives. Only a spec's blank() mints a genuinely new object.
            emails = emails.mapNotNull { email ->
                val trimmed = email.address?.trim()
                if (trimmed.isNullOrBlank()) null else email.copy(address = trimmed)
            }.ifEmpty { null },
            phones = phones.mapNotNull { phone ->
                val trimmed = phone.number?.trim()
                if (trimmed.isNullOrBlank()) null else phone.copy(number = trimmed)
            }.ifEmpty { null },
            addresses = addresses.mapNotNull { address ->
                // Drop a row the user emptied (no components and no LABEL to preserve);
                // trim every surviving component's value.
                if (address.components.orEmpty().none { it.value?.isNotBlank() == true } &&
                    address.full.isNullOrBlank()
                ) {
                    null
                } else {
                    address.copy(
                        components = address.components?.map { c ->
                            val value = c.value
                            if (value.isNullOrBlank()) c else c.copy(value = value.trim())
                        }
                    )
                }
            }.ifEmpty { null },
            organizations = mergeOrganizations(baseCard.organizations),
            titles = titles.mapNotNull { title ->
                val name = title.name?.trim()
                if (name.isNullOrBlank()) null else title.copy(name = name)
            }.ifEmpty { null },
            imppAddresses = trimOnlineServices(imppAddresses),
            socialProfiles = trimOnlineServices(socialProfiles),
            otherOnlineServices = trimOnlineServices(otherOnlineServices),
            links = links.mapNotNull { link ->
                val uri = link.uri?.trim()
                if (uri.isNullOrBlank()) null else link.copy(uri = uri)
            }.ifEmpty { null },
            personalInfo = personalInfo.mapNotNull { info ->
                val value = info.value?.trim()
                if (value.isNullOrBlank()) null else info.copy(value = value)
            }.ifEmpty { null },
            anniversaries = mergeAnniversaries(baseCard.anniversaries, birthday, anniversaries),
            speakToAs = mergeSpeakToAs(baseCard.speakToAs),
            preferredLanguages = preferredLanguages.mapNotNull { pref ->
                val language = pref.language?.trim()
                if (language.isNullOrBlank()) null else pref.copy(language = language)
            }.ifEmpty { null },
            keywords = keywords.map {
                it.trim()
            }.filter { it.isNotBlank() }.distinct().ifEmpty { null },
            notes = cardNotes.mapNotNull { note ->
                val text = note.note?.trim()
                if (text.isNullOrBlank()) null else note.copy(note = text)
            }.ifEmpty { null }
        )
        // ADR 0025 (#1233): mint an element ID for the organization / job-title
        // entry a period is being attached to, then fold the edited org/title
        // periods into the round-tripped list (and drop periods whose entry no
        // longer exists). Address periods ride in `periods` already.
        val finalizedCard = ensureEntryIdsForPeriods(card)
        val mergedPeriods = reconcilePeriods(finalizedCard)
        val crm = baseCrm.copy(
            kind = kind.ifBlank { baseCrm.kind },
            // M24: the flat `circles` projection mirrors the selection; the real memberships
            // are applied via the CircleMember sub-resource on save (see applyMembershipChanges).
            circles = circles,
            // M7: Tier 3. Preserve-on-blank, matching the form's existing convention for
            // birthday/nickname — a blank field keeps the loaded value rather than clearing it.
            howWeMet = howWeMet.trim().ifBlank { baseCrm.howWeMet },
            workInformation = workInformation.trim().ifBlank { baseCrm.workInformation },
            // Issue #832: crm.gender wins over the legacy top-level `gender` on the backend
            // (contact_record_reverse.go), so this — not ContactRecordInput.gender — is the
            // field an edit must write to. Preserve-on-blank, matching howWeMet/workInformation.
            gender = gender.trim().ifBlank { baseCrm.gender },
            contactInformation = contactInformation.trim().ifBlank { baseCrm.contactInformation },
            periods = mergedPeriods.ifEmpty { null },
            // Issue #1734: send what was read. `ambient` (the state) is null until loaded or
            // toggled, so fall back to the base record's value rather than dropping the key.
            ambient = ambient ?: baseCrm.ambient
        )
        return ContactRecordInput(
            gender = base?.gender,
            card = finalizedCard,
            crm = crm
        )
    }

    /**
     * ADR 0025 (#1233): an entry must carry an element ID to carry a period, so
     * if the user set an organization / job-title period on an entry that has
     * none (a legacy import, or a brand-new create), mint one. Only the first
     * organization and the `title`-kind title are surfaced by the professional
     * section, matching the web.
     */
    private fun ensureEntryIdsForPeriods(card: Card): Card {
        var organizations = card.organizations
        if (yearTemporalRange(organizationPeriodStart, organizationPeriodEnd) != null &&
            organizations?.firstOrNull()?.id.isNullOrBlank()
        ) {
            organizations = organizations?.mapIndexed { i, org ->
                if (i == 0) org.copy(id = newEntryId()) else org
            }
        }
        var titles = card.titles
        val jobTitleIndex = titles?.indexOfFirst { it.kind == "title" }
            ?.takeIf { it >= 0 }
            ?: titles?.indices?.firstOrNull()
        if (yearTemporalRange(jobTitlePeriodStart, jobTitlePeriodEnd) != null &&
            jobTitleIndex != null && titles!![jobTitleIndex].id.isNullOrBlank()
        ) {
            titles = titles.mapIndexed { i, title ->
                if (i == jobTitleIndex) title.copy(id = newEntryId()) else title
            }
        }
        return card.copy(organizations = organizations, titles = titles)
    }

    /**
     * Fold the organization / job-title period fields into the round-tripped
     * period list, then prune periods whose (kind, entry) no longer resolves on
     * the card (a removed row). Address periods already live in [periods].
     */
    private fun reconcilePeriods(card: Card): List<EntryPeriod> {
        var result = periods
        card.organizations?.firstOrNull()?.id?.takeIf { it.isNotBlank() }?.let { orgId ->
            result = upsertEntryPeriod(
                result,
                "organization",
                orgId,
                yearTemporalRange(organizationPeriodStart, organizationPeriodEnd)
            )
        }
        val jobTitle = card.titles?.firstOrNull { it.kind == "title" } ?: card.titles?.firstOrNull()
        jobTitle?.id?.takeIf { it.isNotBlank() }?.let { titleId ->
            result = upsertEntryPeriod(
                result,
                "title",
                titleId,
                yearTemporalRange(jobTitlePeriodStart, jobTitlePeriodEnd)
            )
        }
        val entryIds = mapOf(
            "address" to card.addresses.orEmpty().mapNotNull { it.id }.toSet(),
            "organization" to card.organizations.orEmpty().mapNotNull { it.id }.toSet(),
            "title" to card.titles.orEmpty().mapNotNull { it.id }.toSet()
        )
        return result.filter { period ->
            val ids = entryIds[period.kind] ?: return@filter false
            period.entryId in ids
        }
    }

    /** Validate the form; returns the first problem's string resource id or null if valid. */
    fun validate(): Int? = when {
        !hasName -> R.string.contact_error_given_name
        else -> null
    }

    /**
     * Merge form name components onto the base name, replacing the editable kinds
     * (title/given/given2/surname/generation) and preserving everything else.
     * Mirror the web AddContactDialog's component mapping: prefix→title,
     * middle name→given2, suffix→generation (JSContact-standard kinds).
     */
    private fun mergeName(base: Name?): Name {
        val baseComponents = base?.components.orEmpty()
        val editableKinds = setOf("title", "given", "given2", "surname", "generation")
        val kept = baseComponents.filter { it.kind !in editableKinds }
        val components = buildList {
            addAll(kept)
            if (prefix.isNotBlank()) add(NameComponent(kind = "title", value = prefix.trim()))
            if (givenName.isNotBlank()) add(NameComponent(kind = "given", value = givenName.trim()))
            if (middleName.isNotBlank()) {
                add(
                    NameComponent(kind = "given2", value = middleName.trim())
                )
            }
            if (surname.isNotBlank()) add(NameComponent(kind = "surname", value = surname.trim()))
            if (suffix.isNotBlank()) add(NameComponent(kind = "generation", value = suffix.trim()))
        }
        val full = components.mapNotNull { it.value }.filter { it.isNotBlank() }.joinToString(" ")
        return Name(
            components = components.ifEmpty { null },
            full = full.ifBlank { null },
            sortAs = base?.sortAs,
            isOrdered = base?.isOrdered,
            defaultSeparator = base?.defaultSeparator,
            phoneticSystem = base?.phoneticSystem,
            phoneticScript = base?.phoneticScript
        )
    }

    /**
     * Rebuild the full anniversaries array from the birth scalar field plus
     * the (issue #832) general list editor's non-birth entries. A blank or
     * unchanged [birthday] sends the `birth` entry [base] already had as it is
     * (so a year-only partial or a timestamp isn't lost); an edited one changes
     * only that entry's date, keeping its id and place.
     * [editedOthers] is the general editor's current state — already the
     * real loaded objects (`id`/`place` ride along via `.copy()`, same as
     * every other MultiValueEditor-backed list) — so an anniversary the user
     * never touched round-trips unchanged, and a row left blank is dropped,
     * matching every other list field's "empty row = not sent" convention.
     */
    private fun mergeAnniversaries(
        base: List<Anniversary>?,
        birthday: String,
        editedOthers: List<Anniversary>
    ): List<Anniversary>? {
        val trimmedOthers = editedOthers.filter { it.date.hasEditableDate() }
        val stored = base.orEmpty().firstOrNull { it.kind == "birth" }
        val birth = if (birthday.isBlank() || birthday == stored?.date?.partial?.formatForEdit()) {
            stored
        } else {
            (stored ?: Anniversary(kind = "birth"))
                .copy(date = AnniversaryDate(partial = parsePartialDateForEdit(birthday)))
        }
        return (trimmedOthers + listOfNotNull(birth)).ifEmpty { null }
    }

    private fun AnniversaryDate?.hasEditableDate(): Boolean {
        val partial = this?.partial
        val hasPartial = partial != null && (partial.year != null || partial.hasMonthDay)
        return hasPartial || !this?.timestamp.isNullOrBlank()
    }

    /**
     * Assemble `speakToAs` from the two (issue #832) list editors. Both
     * default-empty when the base has none, matching every other optional
     * Card group; a fully-empty result collapses to null so an untouched
     * contact's `speakToAs` stays absent rather than becoming `{}`.
     */
    private fun mergeSpeakToAs(base: SpeakToAs?): SpeakToAs? {
        val trimmedPronouns = pronouns.mapNotNull { p ->
            val text = p.pronouns?.trim()
            if (text.isNullOrBlank()) null else p.copy(pronouns = text)
        }
        val trimmedGenders = grammaticalGenders.mapNotNull { g ->
            val language = g.language?.trim()
            if (language.isNullOrBlank()) null else g.copy(language = language)
        }
        if (trimmedPronouns.isEmpty() && trimmedGenders.isEmpty()) return null
        return (base ?: SpeakToAs()).copy(
            pronouns = trimmedPronouns.ifEmpty { null },
            grammaticalGenders = trimmedGenders.ifEmpty { null }
        )
    }

    /**
     * M7: map the form's organization name + department onto the first organization,
     * preserving every organization beyond it. Blank name drops the first org (web's
     * `withOrganization` semantics); an existing first org is edited via `.copy()` so
     * its `id` survives.
     */
    private fun mergeOrganizations(base: List<Organization>?): List<Organization>? {
        // ADR 0043: a projected `ent-` organization is not the contact's own; never edit or keep it.
        val baseOrgs = base.orEmpty().filterNot { isProjectedElementId(it.id) }
        if (organizationName.isBlank()) return baseOrgs.drop(1).ifEmpty { null }
        val first = baseOrgs.firstOrNull()
        val edited = (first ?: Organization()).copy(
            name = organizationName.trim(),
            units = if (department.isBlank()) null else listOf(OrgUnit(name = department.trim()))
        )
        return listOf(edited) + baseOrgs.drop(1)
    }

    /** M7: trim an online-services list, dropping rows with no uri/user/service. */
    private fun trimOnlineServices(services: List<OnlineService>): List<OnlineService>? =
        services.mapNotNull { service ->
            val trimmed = service.copy(
                uri = service.uri?.trim()?.ifBlank { null },
                user = service.user?.trim()?.ifBlank { null }
            )
            if (trimmed.uri.isNullOrBlank() && trimmed.user.isNullOrBlank() &&
                trimmed.service.isNullOrBlank()
            ) {
                null
            } else {
                trimmed
            }
        }.ifEmpty { null }

    companion object {
        const val KIND_HUMAN = "human"
        const val KIND_ANIMAL = "animal"
    }
}

sealed interface ContactFormEvent {
    data object Saved : ContactFormEvent
}

@HiltViewModel
class ContactFormViewModel @Inject constructor(
    private val contactRepository: ContactRepository,
    // M24: the circle/tag selectors need the existing entities (dropdowns) and apply
    // memberships via the join-row sub-resources, like web's AddContactDialog.
    private val circleRepository: CircleRepository,
    private val tagRepository: TagRepository,
    // Issue #832: the enabled-contact-fields toggle set, same session-observing pattern
    // as ContactDetailViewModel.
    private val authRepository: AuthRepository,
    // ADR 0031 / issue #1287: the explicit per-address "find coordinates" lookup.
    private val mapRepository: MapRepository,
    // Issue #3874: the link field type registry backs the online-service suggestions and
    // the canonical handle storage rules.
    private val linkFieldTypeRepository: LinkFieldTypeRepository,
    // Issue #1287 follow-up: whether the active profile is on-device (no geocode routes).
    sessionManager: SessionManager,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    private val contactId: Int? = run {
        val raw: Any? = savedStateHandle["contactId"]
        (raw as? Int) ?: (raw as? String)?.toIntOrNull()
    }

    private val _uiState = MutableStateFlow(ContactFormState(contactId = contactId))
    val uiState: StateFlow<ContactFormState> = _uiState.asStateFlow()

    private val _events = MutableStateFlow<ContactFormEvent?>(null)
    val events: StateFlow<ContactFormEvent?> = _events

    /** The record this form was loaded from; used to preserve unmodeled data on save. */
    private var baseRecord: ContactRecordResponse? = null

    /** Running and failed geocode lookups; the per-row key sets in the state derive from these. */
    private var lookups = emptyList<GeocodeLookup>()

    init {
        if (contactId != null) {
            loadExisting()
        } else {
            // M24: default the language to the device locale on create, mirroring web's
            // AddContactDialog (defaultLanguage = i18n.language).
            _uiState.update { it.copy(language = defaultLanguage()) }
            // Issue #1751: the device-locale default is the untouched create state.
            markBaseline()
        }
        loadOptions()
        loadLinkFieldTypes()
        viewModelScope.launch {
            sessionManager.observeActiveProfile().collect { profile ->
                _uiState.update { it.copy(localProfile = profile?.kind is ServerProfileKind.Local) }
            }
        }
        viewModelScope.launch {
            authRepository.observeSession().collect { session ->
                _uiState.update {
                    it.copy(
                        enabledFields = resolveEnabledFields(session.enabledContactFields)
                    )
                }
            }
        }
    }

    /**
     * Issue #3874: load the link field types once for service suggestions and (issue
     * #3889) the canonical handle rules. Issue #3874 review F5: seed from the cached
     * registry via [LinkFieldTypeRepository.observe] first, then refresh once with
     * [LinkFieldTypeRepository.list], so a cached type is available before the network
     * request finishes. Take only the first cached snapshot: a cache replacement can
     * briefly emit an empty list between delete and insert (review R5). A failure or
     * empty list leaves everything empty — the service field stays plain free text
     * with no error UI.
     */
    private fun loadLinkFieldTypes() {
        viewModelScope.launch {
            applyLinkFieldTypes(linkFieldTypeRepository.observe().first())
        }
        viewModelScope.launch {
            linkFieldTypeRepository.list().foldApiError(
                onSuccess = { types -> applyLinkFieldTypes(types) },
                onError = {}
            )
        }
    }

    private fun applyLinkFieldTypes(types: List<LinkFieldType>) {
        _uiState.update {
            it.copy(
                linkFieldTypes = types,
                serviceSuggestionsMessaging = types
                    .filter { type -> type.category == "messaging" }
                    .map { type -> type.name },
                serviceSuggestionsAll = types.map { type -> type.name }
            )
        }
    }

    /** Load the existing circles/tags that back the add menus (create + edit). */
    private fun loadOptions() {
        viewModelScope.launch {
            circleRepository.list().foldApiError(
                onSuccess = { circles -> _uiState.update { it.copy(allCircles = circles) } },
                onError = {}
            )
        }
        viewModelScope.launch {
            tagRepository.list().foldApiError(
                onSuccess = { tags -> _uiState.update { it.copy(allTags = tags) } },
                onError = {}
            )
        }
        // #3205: a failed load only means an unordered country list.
        viewModelScope.launch {
            authRepository.getFavoriteCountries().foldApiError(
                onSuccess = { codes -> _uiState.update { it.copy(favouriteCountries = codes) } },
                onError = {}
            )
        }
    }

    fun loadExisting() {
        val id = contactId ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorRes = null, error = null) }
            contactRepository.getContact(id).foldApiError(
                onSuccess = { record ->
                    baseRecord = record
                    _uiState.update { state ->
                        val loaded = state.toFormState(record).copy(isLoading = false)
                        loaded.copy(baseline = loaded.snapshotForBaseline())
                    }
                    refreshLookups()
                    loadMemberships(record)
                },
                onError = { error ->
                    _uiState.update { it.copy(isLoading = false, error = error) }
                }
            )
        }
    }

    /**
     * M24: seed the circle/tag chips from the join-row derivations (authoritative) rather
     * than the legacy flat `crm.circles`, which is a stale denormalized copy.
     */
    private fun loadMemberships(record: ContactRecordResponse) {
        val uid = record.uid ?: return
        viewModelScope.launch {
            circleRepository.circlesForContact(uid).foldApiError(
                onSuccess = { circles ->
                    _uiState.update {
                        val names = circles.map { c -> c.name }
                        it.copy(circles = names, baseline = it.baseline?.copy(circles = names))
                    }
                },
                onError = {}
            )
        }
        viewModelScope.launch {
            tagRepository.tagsForContact(uid).foldApiError(
                onSuccess = { tags ->
                    _uiState.update {
                        val names = tags.map { t -> t.name }
                        it.copy(tags = names, baseline = it.baseline?.copy(tags = names))
                    }
                },
                onError = {}
            )
        }
    }

    fun onGivenNameChange(value: String) = _uiState.update { it.copy(givenName = value) }
    fun onSurnameChange(value: String) = _uiState.update { it.copy(surname = value) }
    fun onPrefixChange(value: String) = _uiState.update { it.copy(prefix = value) }
    fun onMiddleNameChange(value: String) = _uiState.update { it.copy(middleName = value) }
    fun onSuffixChange(value: String) = _uiState.update { it.copy(suffix = value) }
    fun onNicknameChange(value: String) = _uiState.update { it.copy(nickname = value) }
    fun onKindChange(value: String) = _uiState.update { it.copy(kind = value) }
    fun onCardKindChange(value: String) = _uiState.update { it.copy(cardKind = value) }
    fun onAmbientChange(value: Boolean) = _uiState.update { it.copy(ambient = value) }
    fun onLanguageChange(value: String) = _uiState.update { it.copy(language = value) }

    // M7: each multi-value list takes the whole edited list from MultiValueEditor. The
    // editor only ever `.copy()`s the exact object at an index (never reconstructs), so
    // object identity — and with it every unshown field — survives a middle-row delete
    // exactly as T81's index-based contract intended. New rows are minted by the spec's
    // `blank()`, the single place a new entry's default type (phone `cell`) lives.
    fun onEmailsChange(value: List<Email>) = _uiState.update { it.copy(emails = value) }
    fun onPhonesChange(value: List<Phone>) = _uiState.update { it.copy(phones = value) }
    fun onAddressesChange(value: List<Address>) {
        _uiState.update { it.copy(addresses = value) }
        refreshLookups()
    }

    /**
     * ADR 0031: one explicit geocode lookup for one address row, keyed by
     * `addressRowKey` (a new row has no id). It uses the stateless draft route, so the
     * row's current — possibly unsaved or edited — postal text is sent and the
     * server stores nothing: the result lands on the form's copy only and is
     * persisted by Save, so Discard leaves the server untouched. Still needs the
     * contact to exist (the route is under /contacts/{id}). A private/secret
     * address is refused here without a request, matching the backend's 400, and
     * nothing is sent from a local (embedded) profile, which has no geocode route.
     *
     * The key is positional for a row without an id, so the lookup remembers the
     * row's id and the text it sent instead, and the answer follows the row.
     */
    fun onFindCoordinates(rowKey: String) {
        val id = contactId ?: return
        val state = _uiState.value
        if (state.localProfile || rowKey in state.geocodeInFlight) return
        val address = state.addresses.withIndex().firstOrNull { (i, a) ->
            addressRowKey(
                a,
                i
            ) == rowKey
        }?.value ?: return
        if (!address.isGeocodable) return
        val lookup = GeocodeLookup(address.id, address.toGeocodeDraft())
        // A new tap replaces the row's previous error or notice.
        lookups = lookups.filterNot {
            it.status != GeocodeStatus.Running && it.isFor(address)
        } + lookup
        refreshLookups()
        viewModelScope.launch {
            mapRepository.geocodeAddressDraft(id, lookup.sent).foldApiError(
                onSuccess = { result -> onGeocoded(lookup, result.coordinates) },
                onError = { error -> onGeocodeFailed(lookup, error) }
            )
        }
    }

    /** Coordinates belong to the text that was sent: an edited saved row gets a notice instead. */
    private fun onGeocoded(lookup: GeocodeLookup, coordinates: String?) {
        lookups = lookups - lookup
        val addresses = _uiState.value.addresses
        if (addresses.any(lookup::answers)) {
            _uiState.update { s ->
                s.copy(
                    addresses = s.addresses.map {
                        if (lookup.answers(it)) it.copy(coordinates = coordinates) else it
                    }
                )
            }
        } else if (lookup.id != null) {
            lookups = lookups + lookup.copy(status = GeocodeStatus.AddressChanged)
        }
        refreshLookups()
    }

    private fun onGeocodeFailed(lookup: GeocodeLookup, error: ApiError) {
        lookups = lookups - lookup
        if (_uiState.value.addresses.any(lookup::answers)) {
            lookups = lookups + lookup.copy(status = GeocodeStatus.Failed(error))
        }
        refreshLookups()
    }

    /** Recompute the per-row geocode state; call after [lookups] or the addresses change. */
    private fun refreshLookups() {
        val addresses = _uiState.value.addresses
        // A finished lookup whose row is gone is forgotten; a running one is kept until it answers.
        lookups = lookups.filter {
            it.status == GeocodeStatus.Running || addresses.any(it::isFor)
        }
        val rows = addresses.flatMapIndexed { i, a ->
            lookups.filter { it.isFor(a) }.map { addressRowKey(a, i) to it.status }
        }
        _uiState.update { state ->
            state.copy(
                geocodeInFlight = rows.filter { it.second == GeocodeStatus.Running }
                    .map { it.first }.toSet(),
                geocodeErrors = rows.mapNotNull { (key, status) ->
                    (status as? GeocodeStatus.Failed)?.let { key to it.error }
                }.toMap(),
                geocodeAddressChanged = rows.filter { it.second == GeocodeStatus.AddressChanged }
                    .map { it.first }.toSet()
            )
        }
    }

    fun onTitlesChange(value: List<Title>) = _uiState.update { it.copy(titles = value) }
    fun onImppChange(value: List<OnlineService>) = _uiState.update {
        it.copy(
            imppAddresses = value
        )
    }
    fun onSocialChange(value: List<OnlineService>) = _uiState.update {
        it.copy(
            socialProfiles = value
        )
    }
    fun onOtherServicesChange(value: List<OnlineService>) = _uiState.update {
        it.copy(
            otherOnlineServices = value
        )
    }
    fun onLinksChange(value: List<Resource>) = _uiState.update { it.copy(links = value) }
    fun onPersonalInfoChange(value: List<PersonalInfo>) = _uiState.update {
        it.copy(
            personalInfo = value
        )
    }
    fun onOrganizationNameChange(value: String) = _uiState.update {
        it.copy(
            organizationName = value
        )
    }
    fun onDepartmentChange(value: String) = _uiState.update { it.copy(department = value) }

    // ADR 0025 (#1233): whole-year period fields for the professional section,
    // plus the period list the address editor writes into.
    fun onOrganizationPeriodStartChange(value: String) = _uiState.update {
        it.copy(
            organizationPeriodStart = value
        )
    }
    fun onOrganizationPeriodEndChange(value: String) = _uiState.update {
        it.copy(
            organizationPeriodEnd = value
        )
    }
    fun onJobTitlePeriodStartChange(value: String) = _uiState.update {
        it.copy(
            jobTitlePeriodStart = value
        )
    }
    fun onJobTitlePeriodEndChange(value: String) = _uiState.update {
        it.copy(
            jobTitlePeriodEnd = value
        )
    }
    fun onPeriodsChange(value: List<EntryPeriod>) = _uiState.update { it.copy(periods = value) }
    fun onHowWeMetChange(value: String) = _uiState.update { it.copy(howWeMet = value) }
    fun onWorkInformationChange(value: String) = _uiState.update {
        it.copy(
            workInformation = value
        )
    }
    fun onContactInformationChange(value: String) = _uiState.update {
        it.copy(
            contactInformation = value
        )
    }
    fun onBirthdayChange(value: String) = _uiState.update { it.copy(birthday = value) }
    fun onCardNotesChange(value: List<CardNote>) = _uiState.update { it.copy(cardNotes = value) }

    // Issue #832: fields with no prior Android UI.
    fun onGenderChange(value: String) = _uiState.update { it.copy(gender = value) }
    fun onPreferredLanguagesChange(value: List<LanguagePref>) = _uiState.update {
        it.copy(
            preferredLanguages = value
        )
    }
    fun onPronounsChange(value: List<Pronouns>) = _uiState.update { it.copy(pronouns = value) }
    fun onGrammaticalGendersChange(value: List<GrammaticalGender>) = _uiState.update {
        it.copy(
            grammaticalGenders = value
        )
    }
    fun onKeywordsChange(value: List<String>) = _uiState.update { it.copy(keywords = value) }
    fun onAnniversariesChange(value: List<Anniversary>) = _uiState.update {
        it.copy(
            anniversaries = value
        )
    }

    /** M24: toggle a circle on/off the selection by name (deduped against what's already on). */
    fun onCircleToggle(name: String) = _uiState.update {
        if (name in it.circles) {
            it.copy(
                circles = it.circles - name
            )
        } else {
            it.copy(circles = it.circles + name)
        }
    }

    /** M24: toggle a tag on/off the selection by name. */
    fun onTagToggle(name: String) = _uiState.update {
        if (name in it.tags) it.copy(tags = it.tags - name) else it.copy(tags = it.tags + name)
    }

    fun onErrorShown() = _uiState.update { it.copy(errorRes = null, error = null) }

    /** Conflict dialog "Keep editing": leave the form as typed (nothing was saved). */
    fun onConflictKeepEditing() = _uiState.update { it.copy(conflict = false) }

    /** Conflict dialog "Load latest version": discard the edit and refetch the server's copy. */
    fun onConflictLoadLatest() {
        _uiState.update { it.copy(conflict = false) }
        loadExisting()
    }

    fun save() {
        val state = _uiState.value
        if (state.isSaving) return

        val problem = state.validate()
        if (problem != null) {
            _uiState.update { it.copy(errorRes = problem, error = null) }
            return
        }

        // Snapshot the input up front so edits typed mid-save don't race it.
        val input = state.toInput(baseRecord)
        _uiState.update { it.copy(isSaving = true, errorRes = null, error = null) }
        viewModelScope.launch {
            val result = if (state.contactId != null) {
                contactRepository.updateContact(state.contactId, input, baseRecord?.revision)
            } else {
                contactRepository.createContact(input)
            }
            result.foldApiError(
                onSuccess = { record ->
                    // Await the membership reconciliation before emitting Saved, so the form
                    // stays on "saving" until the memberships land — web's AddContactDialog
                    // awaits its addCircleMember/addContactTag calls the same way, and a
                    // fire-and-forget here would race the navigate-back against the writes.
                    viewModelScope.launch {
                        applyMembershipChanges(record)
                        _uiState.update { it.copy(isSaving = false) }
                        _events.value = ContactFormEvent.Saved
                    }
                },
                onError = { error ->
                    _uiState.update {
                        if (error is ApiError.PreconditionFailed) {
                            it.copy(isSaving = false, conflict = true)
                        } else {
                            it.copy(isSaving = false, error = error)
                        }
                    }
                }
            )
        }
    }

    /**
     * M24: reconcile the contact's circle memberships and taggings to the form's selection,
     * via the CircleMember/ContactTag sub-resources (the PUT's `crm.circles` only touches the
     * legacy flat column). Create mode: the contact is new, so this only adds. Edit mode: it
     * also removes memberships/taggings the user deselected. Best-effort — a failure on one
     * membership is swallowed rather than failing the whole save (web does the same).
     */
    private suspend fun applyMembershipChanges(record: ContactRecordResponse) {
        val uid = record.uid ?: return
        val state = _uiState.value
        val selectedCircleIds = state.allCircles.filter {
            it.name in state.circles
        }.map { it.id }.toSet()
        val selectedTagIds = state.allTags.filter { it.name in state.tags }.map { it.id }.toSet()

        val loadedCircles = circleRepository.circlesForContact(uid).getOrNull().orEmpty()
        loadedCircles.filter { it.id !in selectedCircleIds }.forEach {
            runCatching { circleRepository.removeMember(it.id, uid) }
        }
        val loadedTags = tagRepository.tagsForContact(uid).getOrNull().orEmpty()
        loadedTags.filter { it.id !in selectedTagIds }.forEach {
            runCatching { tagRepository.removeContact(it.id, uid) }
        }
        state.allCircles.filter { it.name in state.circles }.forEach {
            runCatching { circleRepository.addMember(it.id, uid) }
        }
        state.allTags.filter { it.name in state.tags }.forEach {
            runCatching { tagRepository.addContact(it.id, uid) }
        }
    }

    fun onSaveShown() {
        _events.value = null
    }

    private fun markBaseline() {
        _uiState.update { it.copy(baseline = it.snapshotForBaseline()) }
    }

    /** Map a fetched record back into editable form fields. */
    private fun ContactFormState.toFormState(record: ContactRecordResponse): ContactFormState {
        val card = record.card
        val name = card?.name
        val given = name?.components?.firstOrNull { it.kind == "given" }?.value ?: ""
        val surname = name?.components?.firstOrNull { it.kind == "surname" }?.value ?: ""
        val prefix = name?.components?.firstOrNull { it.kind == "title" }?.value ?: ""
        val middleName = name?.components?.firstOrNull { it.kind == "given2" }?.value ?: ""
        val suffix = name?.components?.firstOrNull { it.kind == "generation" }?.value ?: ""
        val nickname = card?.nicknames?.firstOrNull()?.name ?: ""
        val kind = record.crm?.kind ?: ContactFormState.KIND_HUMAN
        val cardKind = card?.kind.orEmpty()
        val language = card?.language.orEmpty()
        // T81: load the entries as-is — no narrowing to a scalar — so id/contexts/pref/
        // features/label survive whatever the form saves next, even though the form only
        // ever edits the address/number field of each.
        val emails = card?.emails?.ifEmpty { null } ?: listOf(Email(address = ""))
        val phones = card?.phones?.ifEmpty { null } ?: listOf(Phone(number = "", label = "cell"))
        // M7: load every other editable Card group as the real objects. Organizations are
        // the flat exception: the form surfaces the first org's name + department.
        // ADR 0043: projected `ent-` entries are read-only synthesis, so the editors never see them.
        val addresses = card?.ownAddresses().orEmpty()
        val firstOrg = card?.ownOrganizations()?.firstOrNull()
        val organizationName = firstOrg?.name.orEmpty()
        val department = firstOrg?.units?.firstOrNull()?.name.orEmpty()
        val titles = card?.titles.orEmpty()
        // ADR 0025 (#1233): the professional section's org / job-title periods,
        // plus the full period list (address periods and everything the form
        // doesn't surface) so a save round-trips it rather than dropping it.
        val periods = record.crm?.periods.orEmpty()
        val organizationPeriod = periods.firstOrNull {
            it.kind == "organization" &&
                it.entryId == firstOrg?.id
        }
        val jobTitleEntry = titles.firstOrNull { it.kind == "title" } ?: titles.firstOrNull()
        val jobTitlePeriod = periods.firstOrNull {
            it.kind == "title" &&
                it.entryId == jobTitleEntry?.id
        }
        val imppAddresses = card?.imppAddresses.orEmpty()
        val socialProfiles = card?.socialProfiles.orEmpty()
        val otherOnlineServices = card?.otherOnlineServices.orEmpty()
        val links = card?.links.orEmpty()
        val personalInfo = card?.personalInfo.orEmpty()
        val birthday =
            card?.anniversaries?.firstOrNull { it.kind == "birth" }?.date?.partial?.formatForEdit()
                ?: ""
        // Issue #832: every non-birth entry, loaded as the real objects (same
        // T81 contract as titles/personalInfo/etc.) — mergeAnniversaries
        // reassembles this alongside the birth scalar on save.
        val anniversaries = card?.anniversaries.orEmpty().filter { it.kind != "birth" }
        val cardNotes = card?.notes?.ifEmpty { null } ?: listOf(CardNote(note = ""))
        // M24: circles/tags are seeded asynchronously from the join-row derivations
        // (loadMemberships), not from the stale flat `crm.circles`.
        return copy(
            givenName = given,
            surname = surname,
            prefix = prefix,
            middleName = middleName,
            suffix = suffix,
            nickname = nickname,
            kind = kind,
            ambient = record.crm?.ambient,
            cardKind = cardKind,
            language = language,
            emails = emails,
            phones = phones,
            addresses = addresses,
            organizationName = organizationName,
            department = department,
            titles = titles,
            organizationPeriodStart = organizationPeriod?.range?.start?.year?.toString().orEmpty(),
            organizationPeriodEnd = organizationPeriod?.range?.end?.year?.toString().orEmpty(),
            jobTitlePeriodStart = jobTitlePeriod?.range?.start?.year?.toString().orEmpty(),
            jobTitlePeriodEnd = jobTitlePeriod?.range?.end?.year?.toString().orEmpty(),
            periods = periods,
            imppAddresses = imppAddresses,
            socialProfiles = socialProfiles,
            otherOnlineServices = otherOnlineServices,
            links = links,
            personalInfo = personalInfo,
            birthday = birthday,
            cardNotes = cardNotes,
            howWeMet = record.crm?.howWeMet.orEmpty(),
            workInformation = record.crm?.workInformation.orEmpty(),
            contactInformation = record.crm?.contactInformation.orEmpty(),
            // Issue #832: fields with no prior Android UI.
            gender = record.crm?.gender.orEmpty(),
            preferredLanguages = card?.preferredLanguages.orEmpty(),
            pronouns = card?.speakToAs?.pronouns.orEmpty(),
            grammaticalGenders = card?.speakToAs?.grammaticalGenders.orEmpty(),
            keywords = card?.keywords.orEmpty(),
            anniversaries = anniversaries
        )
    }

    companion object {
        /** Device locale's language code, or "en" — web's defaultLanguage() equivalent. */
        internal fun defaultLanguage(): String =
            Locale.getDefault().language.takeIf { it.isNotBlank() } ?: "en"
    }
}

/**
 * ADR 0025 (#1233): a client-minted Card element ID (the JSContact map key /
 * vCard PROP-ID a period references), mirroring the web's `newCardEntryID`.
 */
private fun newEntryId(): String = UUID.randomUUID().toString()

private sealed interface GeocodeStatus {
    data object Running : GeocodeStatus
    data object AddressChanged : GeocodeStatus
    data class Failed(val error: ApiError) : GeocodeStatus
}

/** One geocode lookup, identified by the row's [id] (null for a new row) and the text [sent]. */
private data class GeocodeLookup(
    val id: String?,
    val sent: GeocodeDraftRequest,
    val status: GeocodeStatus = GeocodeStatus.Running
) {
    /** Whether [address] is the row that asked. A saved row stays itself when edited. */
    fun isFor(address: Address): Boolean = if (id != null) address.id == id else answers(address)

    /** Whether the answer still applies to [address]. */
    fun answers(address: Address): Boolean = address.id == id && address.toGeocodeDraft() == sent
}

/** The postal fields the draft geocode route reads, from the row's current text. */
private fun Address.toGeocodeDraft(): GeocodeDraftRequest {
    fun find(kind: String): String = components.orEmpty().firstOrNull {
        it.kind == kind
    }?.value.orEmpty()
    return GeocodeDraftRequest(
        street = find("name").ifBlank { find("number") },
        city = find("locality"),
        region = find("region"),
        postal = find("postcode"),
        country = find("country").ifBlank { countryCode.orEmpty() },
        sensitivity = sensitivity.orEmpty()
    )
}
