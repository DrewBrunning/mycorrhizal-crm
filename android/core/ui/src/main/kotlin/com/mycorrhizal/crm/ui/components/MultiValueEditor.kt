package com.mycorrhizal.crm.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.model.link.OnlineServiceLinks
import com.mycorrhizal.crm.model.network.Anniversary
import com.mycorrhizal.crm.model.network.AnniversaryDate
import com.mycorrhizal.crm.model.network.Email
import com.mycorrhizal.crm.model.network.GrammaticalGender
import com.mycorrhizal.crm.model.network.LanguagePref
import com.mycorrhizal.crm.model.network.LinkFieldType
import com.mycorrhizal.crm.model.network.OnlineService
import com.mycorrhizal.crm.model.network.PartialDate
import com.mycorrhizal.crm.model.network.PersonalInfo
import com.mycorrhizal.crm.model.network.Phone
import com.mycorrhizal.crm.model.network.Pronouns
import com.mycorrhizal.crm.model.network.Resource
import com.mycorrhizal.crm.model.network.Title
import com.mycorrhizal.crm.model.util.DateFieldMode
import com.mycorrhizal.crm.model.util.DateFieldValue
import com.mycorrhizal.crm.model.util.parsePartialDateForEdit
import com.mycorrhizal.crm.ui.R

// ---------------------------------------------------------------------------
// Type-option lists: hardcoded mirrors of the web app's frontend/src/
// contactFields.ts (CONTACT_TYPE_OPTIONS / PERSONAL_INFO_KIND_OPTIONS).
// There is no dynamic type-list endpoint anywhere in this codebase, by design
// (CLAUDE.md frontend trap #4) — these MUST stay in sync with the backend's
// accepted tokens and the web's copies. The backend Card model deliberately
// carries no oneof validation (degradation policy: unrecognized nested enum
// values are accepted), so these lists are pure UI affordances, exactly like
// the web's.
// ---------------------------------------------------------------------------

val CONTACT_TYPE_OPTIONS = listOf("home", "work", "cell", "fax", "other")
val CONTEXT_OPTIONS = listOf("private", "work", "school", "billing", "delivery")
val TITLE_KIND_OPTIONS = listOf("title", "role")
val PERSONAL_INFO_KIND_OPTIONS = listOf("expertise", "hobby", "interest")

/** Issue #832: RFC 9553 `SpeakToAs.grammaticalGenders[].value` enum. */
val GRAMMATICAL_GENDER_OPTIONS = listOf(
    "animate",
    "common",
    "feminine",
    "inanimate",
    "masculine",
    "neuter"
)

/** Issue #832: `Card.anniversaries[].kind` enum. */
val ANNIVERSARY_KIND_OPTIONS = listOf("birth", "death", "wedding")

/**
 * Issue #832: RFC 9553 §2.1.4 `Card.kind` enum — distinct from the envelope-side
 * `crm.kind` (human|animal, never gated, see `ContactFormState.kind`). This is
 * the actual `cardKind` toggle key; a prior pass wired that key to the
 * human/animal dropdown by mistake.
 */
val CARD_KIND_OPTIONS = listOf("individual", "group", "org", "location", "application", "device")

/**
 * Localized label for a type-option token (phone/email type, context, title kind,
 * personal-info kind, anniversary kind, card kind, grammatical gender). Unrecognized
 * and custom tokens fall back to [humanizeToken], never the raw token (issue #1755).
 * The token -> string map lives in TokenLabels.kt.
 */
@Composable
fun typeOptionLabel(token: String): String = typeOptionLabelRes(
    token
)?.let { stringResource(it) } ?: humanizeToken(token)

/**
 * Edit `contexts[0]` (the RFC 9554 standard "context" — private/work/…) that
 * both the web's type dropdown and this editor treat as "the type", preserving
 * any extra contexts beyond the first. `label`/`features` are deliberately
 * NOT touched here — `label` is X-ABLabel free text (and the flat Type column
 * on the backend), kept as preserve-only, and `features` only come from vCard
 * import.
 */
fun replaceFirstContext(contexts: List<String>?, type: String?): List<String>? =
    if (type.isNullOrBlank()) {
        contexts?.drop(1)?.ifEmpty { null }
    } else {
        listOf(type) + (contexts?.drop(1) ?: emptyList())
    }

/**
 * Issue #1724: legacy flat-Type data stores the type in `label`, while the
 * editor writes `contexts[0]`. When `contexts` is empty, show the label in the
 * Type dropdown if it is a known token, so the form and the detail screen
 * (which already falls back to `label`) agree. A free-text custom label is
 * left out of the dropdown — it is not a type the user can select here.
 */
private fun knownTypeFromLabel(label: String?, options: List<String>): String? =
    label?.trim()?.takeIf { it.isNotEmpty() }?.let { candidate ->
        options.firstOrNull { it.equals(candidate, ignoreCase = true) }
    }

/**
 * Per-type editor contract for [MultiValueEditor]. One spec per nested Card
 * entry type (Email/Phone/OnlineService/Title/PersonalInfo/Resource). The
 * three accessor pairs are the whole guarantee of the ticket: a value/type
 * edit must be an **in-place `.copy()`** of the loaded object
 * ([withValue]/[withType]) — never a fresh constructor — so every field the
 * editor does not surface (`id`, `contexts`, `pref`, `features`, `service`,
 * …) rides along untouched through a save. This is the client-side mirror of
 * /CLAUDE.md backend traps #2/#3 and of T75: a lossy projection must never
 * overwrite the authoritative record.
 *
 * [blank] mints a genuinely new row and is the ONLY place a new entry's
 * default type lives (e.g. [PhoneSpec] defaults new phones to `cell`, exactly
 * where T81's fix put it — a loaded row's type is never touched).
 */
interface MultiValueSpec<T> {
    fun value(item: T): String
    fun withValue(item: T, value: String): T // MUST be item.copy(...)

    /**
     * Applies a value edit to the current [item] (so changes made elsewhere in
     * the row — preferred, type, … — survive), using [editBase] (the row when
     * this field's edit began) only for edit-session decisions. Specs whose
     * rule needs no edit-start context keep the default delegation.
     */
    fun withValue(item: T, value: String, editBase: T): T = withValue(item, value)

    /** Maps to `contexts[0]` (or `features[0]` fallback for phones), or `kind`. */
    fun type(item: T): String?
    fun withType(item: T, type: String?): T
    fun pref(item: T): Int?
    fun withPref(item: T, pref: Int?): T
    fun blank(): T
    val typeOptions: List<String>
    val keyboardType: KeyboardType

    /**
     * Issue #1724: the field-specific label for the value input, replacing the
     * generic "Value N". Every spec must name what the box holds — the
     * grammatical-gender row's free text is a *language* tag, not a gender.
     */
    val valueLabel: Int

    /**
     * Issue #1724: a literal format example shown as the input placeholder
     * (e.g. `name@example.com`, `de, en-US, de-AT`), or null when the format
     * is free text. The example itself stays literal across locales.
     */
    val valueExample: Int? get() = null

    /** Issue #1724: translated supporting text under the input, or null. */
    val valueHint: Int? get() = null

    /**
     * Issue #1724: the singular noun used for the add/remove actions
     * ("Add email", "Remove email 2"). Separate from [valueLabel] where the
     * field label is not a noun (e.g. "Address / URL" → "Online service").
     */
    val itemLabel: Int

    /** False for entry types that carry no `pref` (Title, PersonalInfo, OnlineService) — hides the preferred chip. */
    val supportsPref: Boolean get() = true

    /**
     * When set, the value field is the shared [DateField] in this mode
     * (issue #1726 — anniversaries are partial dates) instead of a plain text
     * field.
     */
    val valueMode: DateFieldMode? get() = null

    /** True for entry types with a separate service/display name (OnlineService). */
    val supportsService: Boolean get() = false
    fun serviceName(item: T): String = ""
    fun withServiceName(item: T, service: String): T = item
    fun withServiceName(item: T, service: String, editBase: T): T = withServiceName(item, service)

    /**
     * T115: the Android autofill hint for the value field, or null for specs
     * with no standard hint (links, online services, titles, personal info).
     * Only Email/Phone set it.
     */
    val contentType: ContentType? get() = null

    /**
     * Issue #2377: true when a malformed value should show a non-blocking
     * "doesn't look like an email address" hint. Only [EmailSpec] sets it; the
     * value is still saved either way.
     */
    val warnsOnMalformedEmail: Boolean get() = false
}

object EmailSpec : MultiValueSpec<Email> {
    override fun value(item: Email) = item.address.orEmpty()
    override fun withValue(item: Email, value: String) = item.copy(address = value)
    override fun type(item: Email) =
        item.contexts?.firstOrNull() ?: knownTypeFromLabel(item.label, CONTACT_TYPE_OPTIONS)
    override fun withType(item: Email, type: String?) = item.copy(
        contexts = replaceFirstContext(item.contexts, type)
    )
    override fun pref(item: Email) = item.pref
    override fun withPref(item: Email, pref: Int?) = item.copy(pref = pref)
    override fun blank() = Email(address = "")
    override val typeOptions = CONTACT_TYPE_OPTIONS
    override val keyboardType = KeyboardType.Email
    override val valueLabel = R.string.contact_email
    override val valueExample = R.string.contact_example_email
    override val itemLabel = R.string.contact_item_email
    override val contentType = ContentType.EmailAddress
    override val warnsOnMalformedEmail = true
}

object PhoneSpec : MultiValueSpec<Phone> {
    override fun value(item: Phone) = item.number.orEmpty()
    override fun withValue(item: Phone, value: String) = item.copy(number = value)

    // The web's type is `features[0] || contexts[0]` (contacts.ts); mirror it so a
    // vCard-imported "voice,fax" phone shows its feature, not a stale context.
    override fun type(item: Phone) = item.features?.firstOrNull()
        ?: item.contexts?.firstOrNull()
        ?: knownTypeFromLabel(item.label, CONTACT_TYPE_OPTIONS)
    override fun withType(item: Phone, type: String?) = item.copy(
        contexts = replaceFirstContext(item.contexts, type)
    )
    override fun pref(item: Phone) = item.pref
    override fun withPref(item: Phone, pref: Int?) = item.copy(pref = pref)

    // T81/M7: `cell` is the default for a *genuinely new* row. It goes into `contexts`
    // (matching web's `defaultType="cell"` → `contexts: ["cell"]`), so both platforms'
    // SMS detection see it — `label` alone was invisible to the web.
    override fun blank() = Phone(number = "", contexts = listOf("cell"))
    override val typeOptions = CONTACT_TYPE_OPTIONS
    override val keyboardType = KeyboardType.Phone
    override val valueLabel = R.string.contact_phone_number
    override val valueExample = R.string.contact_example_phone
    override val valueHint = R.string.contact_phone_format_hint
    override val itemLabel = R.string.contact_item_phone
    override val contentType = ContentType.PhoneNumber
}

object OnlineServiceSpec : MultiValueSpec<OnlineService> {
    override fun value(item: OnlineService) = item.uri ?: item.user.orEmpty()
    override fun withValue(item: OnlineService, value: String) =
        // Canonical home: an entry originally stored in `user` moves to `uri`
        // on edit rather than creating a duplicate display; `service` (the
        // link-resolver key) rides along untouched.
        if (item.uri.isNullOrBlank() && !item.user.isNullOrBlank()) {
            item.copy(
                uri = value,
                user = null
            )
        } else {
            item.copy(uri = value)
        }
    override fun type(item: OnlineService) =
        item.contexts?.firstOrNull() ?: knownTypeFromLabel(item.label, CONTEXT_OPTIONS)
    override fun withType(item: OnlineService, type: String?) = item.copy(
        contexts = replaceFirstContext(item.contexts, type)
    )
    override fun pref(item: OnlineService) = item.pref
    override fun withPref(item: OnlineService, pref: Int?) = item.copy(pref = pref)
    override fun blank() = OnlineService()
    override val typeOptions = CONTEXT_OPTIONS
    override val keyboardType = KeyboardType.Uri
    override val valueLabel = R.string.contact_online_service_value
    override val valueExample = R.string.contact_example_online_service
    override val itemLabel = R.string.contact_item_online_service

    // The web's OnlineServiceEditor has no preferred star; don't offer one here either.
    override val supportsPref = false
    override val supportsService = true
    override fun serviceName(item: OnlineService) = item.service.orEmpty()
    override fun withServiceName(item: OnlineService, service: String) = item.copy(
        service = service
    )
}

/**
 * Issue #3889: the social-profile / other-online-service editor spec. On the
 * web, `OnlineService.user` is the canonical home for a handle and `uri` is a
 * link. The existing [OnlineServiceSpec] stays byte-for-byte as it was for
 * IMPP rows and its tests; this spec adds the registry-aware storage rules:
 *
 *  - read `uri` if it is non-blank, else `user`;
 *  - a bare handle for a configured service is stored in `user`;
 *  - an absolute URI, or a scheme-less URL with a path (the #3941 pattern),
 *    is stored in `uri`; `user` is only cleared when it was the displayed
 *    source, so a web row carrying both a URL and a username keeps both;
 *  - a bare handle for an unconfigured service is stored in `uri`, matching
 *    the old spec's behaviour;
 *  - picking a service moves a legacy bare handle from `uri` to `user` on
 *    that edit only; untouched rows are never rewritten.
 *
 * The editor judges each field's keystrokes against the row as it was when
 * editing that field began, so typing over a URL or a partly typed service
 * name does not apply the storage rule to half-typed text.
 *
 * With no configured types (a failed/empty registry load), the storage rules
 * reduce to the existing [OnlineServiceSpec] behaviour.
 */
class LinkAwareOnlineServiceSpec(private val types: List<LinkFieldType>) :
    MultiValueSpec<OnlineService> {
    override fun value(item: OnlineService): String = if (types.isEmpty()) {
        OnlineServiceSpec.value(item)
    } else {
        item.uri?.takeIf { it.isNotBlank() } ?: item.user.orEmpty()
    }

    override fun withValue(item: OnlineService, value: String): OnlineService =
        withValue(item, value, item)

    override fun withValue(
        item: OnlineService,
        value: String,
        editBase: OnlineService
    ): OnlineService {
        if (types.isEmpty()) return OnlineServiceSpec.withValue(item, value)
        if (value.isBlank()) return item.copy(uri = null, user = null)
        val displayedWasUser = editBase.uri.isNullOrBlank()
        val keptUser = if (displayedWasUser) null else editBase.user
        return when {
            OnlineServiceLinks.isAbsoluteUri(value) ||
                OnlineServiceLinks.isSchemelessUrl(value) ->
                item.copy(uri = value, user = keptUser)

            OnlineServiceLinks.findType(types, item.service) != null ->
                item.copy(uri = null, user = value)

            else ->
                item.copy(uri = value, user = keptUser)
        }
    }

    override fun withServiceName(item: OnlineService, service: String): OnlineService =
        withServiceName(item, service, item)

    override fun withServiceName(
        item: OnlineService,
        service: String,
        editBase: OnlineService
    ): OnlineService {
        if (types.isEmpty()) return OnlineServiceSpec.withServiceName(item, service)
        val uri = editBase.uri
        val legacyBareHandle = !uri.isNullOrBlank() &&
            editBase.user.isNullOrBlank() &&
            !OnlineServiceLinks.isAbsoluteUri(uri) &&
            !OnlineServiceLinks.isSchemelessUrl(uri)
        return if (legacyBareHandle &&
            OnlineServiceLinks.findType(types, service) != null
        ) {
            item.copy(service = service, user = uri, uri = null)
        } else {
            item.copy(service = service, uri = editBase.uri, user = editBase.user)
        }
    }

    override fun type(item: OnlineService) = OnlineServiceSpec.type(item)
    override fun withType(item: OnlineService, type: String?) =
        OnlineServiceSpec.withType(item, type)
    override fun pref(item: OnlineService) = OnlineServiceSpec.pref(item)
    override fun withPref(item: OnlineService, pref: Int?) = OnlineServiceSpec.withPref(item, pref)
    override fun blank() = OnlineServiceSpec.blank()
    override val typeOptions = OnlineServiceSpec.typeOptions
    override val keyboardType = OnlineServiceSpec.keyboardType
    override val valueLabel = R.string.contact_online_service_handle_or_url
    override val valueExample = R.string.contact_example_online_service_handle
    override val valueHint = OnlineServiceSpec.valueHint
    override val itemLabel = OnlineServiceSpec.itemLabel
    override val supportsPref = OnlineServiceSpec.supportsPref
    override val valueMode = OnlineServiceSpec.valueMode
    override val supportsService = OnlineServiceSpec.supportsService
    override fun serviceName(item: OnlineService) = OnlineServiceSpec.serviceName(item)
    override val contentType = OnlineServiceSpec.contentType
    override val warnsOnMalformedEmail = OnlineServiceSpec.warnsOnMalformedEmail
}

object LinkSpec : MultiValueSpec<Resource> {
    override fun value(item: Resource) = item.uri.orEmpty()
    override fun withValue(item: Resource, value: String) = item.copy(uri = value)
    override fun type(item: Resource) =
        item.contexts?.firstOrNull() ?: knownTypeFromLabel(item.label, CONTACT_TYPE_OPTIONS)
    override fun withType(item: Resource, type: String?) = item.copy(
        contexts = replaceFirstContext(item.contexts, type)
    )
    override fun pref(item: Resource) = item.pref
    override fun withPref(item: Resource, pref: Int?) = item.copy(pref = pref)
    override fun blank() = Resource()
    override val typeOptions = CONTACT_TYPE_OPTIONS
    override val keyboardType = KeyboardType.Uri
    override val valueLabel = R.string.contact_url
    override val valueExample = R.string.contact_example_url
    override val itemLabel = R.string.contact_item_link
}

object TitleSpec : MultiValueSpec<Title> {
    override fun value(item: Title) = item.name.orEmpty()
    override fun withValue(item: Title, value: String) = item.copy(name = value)
    override fun type(item: Title) = item.kind
    override fun withType(item: Title, type: String?) = item.copy(kind = type)
    override fun pref(item: Title) = null
    override fun withPref(item: Title, pref: Int?) = item
    override fun blank() = Title(name = "", kind = "title")
    override val typeOptions = TITLE_KIND_OPTIONS
    override val keyboardType = KeyboardType.Text
    override val valueLabel = R.string.contact_title_or_role
    override val itemLabel = R.string.contact_item_title
    override val supportsPref = false
}

object PersonalInfoSpec : MultiValueSpec<PersonalInfo> {
    override fun value(item: PersonalInfo) = item.value.orEmpty()
    override fun withValue(item: PersonalInfo, value: String) = item.copy(value = value)
    override fun type(item: PersonalInfo) = item.kind
    override fun withType(item: PersonalInfo, type: String?) = item.copy(kind = type)
    override fun pref(item: PersonalInfo) = null
    override fun withPref(item: PersonalInfo, pref: Int?) = item
    override fun blank() = PersonalInfo(kind = "hobby", value = "")
    override val typeOptions = PERSONAL_INFO_KIND_OPTIONS
    override val keyboardType = KeyboardType.Text
    override val valueLabel = R.string.contact_personal_info_value
    override val itemLabel = R.string.contact_item_personal_info
    override val supportsPref = false
}

/** Issue #832: `Card.preferredLanguages[]` — nearly identical shape to [EmailSpec]. */
object LanguagePrefSpec : MultiValueSpec<LanguagePref> {
    override fun value(item: LanguagePref) = item.language.orEmpty()
    override fun withValue(item: LanguagePref, value: String) = item.copy(language = value)
    override fun type(item: LanguagePref) = item.contexts?.firstOrNull()
    override fun withType(item: LanguagePref, type: String?) = item.copy(
        contexts = replaceFirstContext(item.contexts, type)
    )
    override fun pref(item: LanguagePref) = item.pref
    override fun withPref(item: LanguagePref, pref: Int?) = item.copy(pref = pref)
    override fun blank() = LanguagePref(language = "")
    override val typeOptions = CONTEXT_OPTIONS
    override val keyboardType = KeyboardType.Text
    override val valueLabel = R.string.contact_language
    override val valueExample = R.string.contact_example_languages
    override val valueHint = R.string.contact_language_hint
    override val itemLabel = R.string.contact_item_preferred_language
}

/** Issue #832: `SpeakToAs.pronouns[]` — same shape as [EmailSpec], free-text pronouns value. */
object PronounsSpec : MultiValueSpec<Pronouns> {
    override fun value(item: Pronouns) = item.pronouns.orEmpty()
    override fun withValue(item: Pronouns, value: String) = item.copy(pronouns = value)
    override fun type(item: Pronouns) = item.contexts?.firstOrNull()
    override fun withType(item: Pronouns, type: String?) = item.copy(
        contexts = replaceFirstContext(item.contexts, type)
    )
    override fun pref(item: Pronouns) = item.pref
    override fun withPref(item: Pronouns, pref: Int?) = item.copy(pref = pref)
    override fun blank() = Pronouns(pronouns = "")
    override val typeOptions = CONTEXT_OPTIONS
    override val keyboardType = KeyboardType.Text
    override val valueLabel = R.string.contact_pronouns
    override val valueExample = R.string.contact_example_pronouns
    override val itemLabel = R.string.contact_item_pronoun
}

/**
 * Issue #832: `SpeakToAs.grammaticalGenders[]` — the two editable fields are
 * swapped relative to every other spec: the free-text "value" field edits
 * [GrammaticalGender.language] (a BCP-47 tag), and the type dropdown edits
 * [GrammaticalGender.value] (the animate/common/feminine/… enum) rather than
 * a `contexts[0]`.
 */
object GrammaticalGenderSpec : MultiValueSpec<GrammaticalGender> {
    override fun value(item: GrammaticalGender) = item.language.orEmpty()
    override fun withValue(item: GrammaticalGender, value: String) = item.copy(language = value)
    override fun type(item: GrammaticalGender) = item.value
    override fun withType(item: GrammaticalGender, type: String?) = item.copy(value = type)
    override fun pref(item: GrammaticalGender) = null
    override fun withPref(item: GrammaticalGender, pref: Int?) = item
    override fun blank() = GrammaticalGender(value = "common")
    override val typeOptions = GRAMMATICAL_GENDER_OPTIONS
    override val keyboardType = KeyboardType.Text
    override val valueLabel = R.string.contact_language
    override val valueExample = R.string.contact_example_grammatical_gender_language
    override val valueHint = R.string.contact_grammatical_gender_hint
    override val itemLabel = R.string.contact_item_grammatical_gender
    override val supportsPref = false
}

/**
 * Issue #832: `Card.anniversaries[]`, filtered by the caller to non-`birth`
 * entries — the existing scalar `birthday` field keeps owning `kind=="birth"`
 * (see [ContactFormState.mergeBirthday]); this editor is for everything else
 * (wedding/death/extra births beyond the one quick-entry field). The value
 * field is the shared partial-date picker (issue #1726), reading/writing the
 * same `YYYY-MM-DD` / `--MM-DD` shape as the birthday field.
 */
object AnniversarySpec : MultiValueSpec<Anniversary> {
    override fun value(item: Anniversary) = DateFieldValue.partialFieldValue(item.date?.partial)
    override fun withValue(item: Anniversary, value: String) =
        item.copy(date = AnniversaryDate(partial = parsePartialDateForEdit(value)))
    override fun type(item: Anniversary) = item.kind
    override fun withType(item: Anniversary, type: String?) = item.copy(kind = type)
    override fun pref(item: Anniversary) = null
    override fun withPref(item: Anniversary, pref: Int?) = item
    override fun blank() = Anniversary(
        kind = "wedding",
        date = AnniversaryDate(partial = PartialDate())
    )
    override val typeOptions = ANNIVERSARY_KIND_OPTIONS
    override val keyboardType = KeyboardType.Text
    override val valueLabel = R.string.contact_date
    override val itemLabel = R.string.contact_item_anniversary
    override val supportsPref = false
    override val valueMode = DateFieldMode.PARTIAL
}

/**
 * The list-level `pref` invariant: toggling preferred on the entry at [index]
 * sets `pref = 1` there and clears it on every other entry (at most one per
 * list may hold it — the shipped web behavior, T58). Lives here in the editor
 * (not in any spec) so no future spec can forget it; extracted as a pure
 * function so the invariant is unit-testable without driving the UI.
 */
fun <T> applyPrefToggle(items: List<T>, index: Int, spec: MultiValueSpec<T>): List<T> =
    items.mapIndexed { j, it ->
        when {
            j == index -> spec.withPref(it, if (spec.pref(it) == 1) null else 1)
            spec.pref(it) == 1 -> spec.withPref(it, null)
            else -> it
        }
    }

/**
 * Generic editor for a list of typed card entries (emails, phones, online
 * services, links, titles, personal info). One editor serves all of them —
 * the only per-type difference is the spec, so EmailSpec/PhoneSpec/
 * OnlineServiceSpec/… share the exact same add/edit/delete/preferred flow.
 *
 * The `pref` chip is list-level logic, not per-spec: at most one entry per
 * list may hold `pref = 1` (the shipped web behavior, T58), so toggling it on
 * one row clears it on every other row. Enforcing it here means no future spec
 * can forget it.
 */
@Composable
fun <T> MultiValueEditor(
    items: List<T>,
    spec: MultiValueSpec<T>,
    onChange: (List<T>) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    serviceSuggestions: List<String> = emptyList()
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // Caption in the same mono/primary treatment the contact form's other section
        // labels use (T63 Android port), so the editor is self-labelling like the web's
        // MultiValueField (Typography subtitle2) rather than needing a caller SectionLabel.
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge.copy(
                fontFamily = com.mycorrhizal.crm.ui.theme.MycorrhizalFonts.mono
            ),
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 8.dp)
        )
        val itemLabel = stringResource(spec.itemLabel)
        items.forEachIndexed { index, item ->
            val canRemove = items.size > 1
            MultiValueRow(
                item = item,
                spec = spec,
                rowNumber = index + 1,
                canRemove = canRemove,
                // Issue #1724: a row number only in TalkBack's description, when
                // there is more than one row to tell apart.
                showRowNumber = items.size > 1,
                onValueChange = { newItem ->
                    onChange(
                        items.mapIndexed { i, it ->
                            if (i == index) newItem else it
                        }
                    )
                },
                onServiceNameChange = { newItem ->
                    onChange(
                        items.mapIndexed { i, it ->
                            if (i == index) newItem else it
                        }
                    )
                },
                onTypeChange = { type ->
                    onChange(
                        items.mapIndexed { i, it ->
                            if (i == index) {
                                spec.withType(
                                    it,
                                    type
                                )
                            } else {
                                it
                            }
                        }
                    )
                },
                onPrefToggle = {
                    onChange(applyPrefToggle(items, index, spec))
                },
                onRemove = {
                    onChange(items.filterIndexed { i, _ -> i != index })
                },
                serviceSuggestions = serviceSuggestions
            )
        }
        // Issue #1724: visible "Add email" text (web parity) instead of a bare
        // plus whose only labelling was the generic "Add".
        TextButton(
            onClick = { onChange(items + spec.blank()) },
            modifier = Modifier.buttonFocusRing()
        ) {
            Icon(Icons.Outlined.Add, contentDescription = null)
            Spacer(Modifier.width(4.dp))
            Text(stringResource(R.string.contact_add_named, itemLabel))
        }
    }
}

@Composable
private fun <T> MultiValueRow(
    item: T,
    spec: MultiValueSpec<T>,
    rowNumber: Int,
    canRemove: Boolean,
    showRowNumber: Boolean,
    onValueChange: (T) -> Unit,
    onServiceNameChange: (T) -> Unit,
    onTypeChange: (String?) -> Unit,
    onPrefToggle: () -> Unit,
    onRemove: () -> Unit,
    serviceSuggestions: List<String>
) {
    val valueLabel = stringResource(spec.valueLabel)
    val valueExample = spec.valueExample?.let { stringResource(it) }
    // Issue #2377: warn, never block. The malformed-email hint takes the
    // supporting-text slot (EmailSpec has no other hint).
    val valueHint = if (spec.warnsOnMalformedEmail && !looksLikeEmail(spec.value(item))) {
        stringResource(R.string.contact_email_looks_invalid)
    } else {
        spec.valueHint?.let { stringResource(it) }
    }
    val itemLabel = stringResource(spec.itemLabel)
    val valueDescription =
        if (showRowNumber) {
            stringResource(
                R.string.contact_field_row_named,
                valueLabel,
                rowNumber
            )
        } else {
            valueLabel
        }
    // Remember the row as it was when each text field gained focus, so a
    // keystroke-by-keystroke edit is judged against the row the user started
    // from rather than half-typed intermediate text (review F1/F4). The spec
    // still applies the edit to the current row so unrelated changes survive
    // (review R2); a different item at this position drops the stale base
    // (review R1, e.g. after deleting a row).
    var valueEditBase by remember { mutableStateOf<T?>(null) }
    var serviceEditBase by remember { mutableStateOf<T?>(null) }
    var lastValueResult by remember { mutableStateOf<T?>(null) }
    var lastServiceResult by remember { mutableStateOf<T?>(null) }
    LaunchedEffect(item) {
        if (lastValueResult != item) {
            valueEditBase = null
            lastValueResult = null
        }
        if (lastServiceResult != item) {
            serviceEditBase = null
            lastServiceResult = null
        }
    }
    val valueModifier = Modifier
        .semantics { contentDescription = valueDescription }
        .onFocusChanged { state ->
            if (state.isFocused) {
                if (valueEditBase == null) valueEditBase = item
            } else {
                valueEditBase = null
                lastValueResult = null
            }
        }
    val editValue: (String) -> Unit = { value ->
        val base = valueEditBase ?: item
        valueEditBase = base
        val result = spec.withValue(item, value, base)
        lastValueResult = result
        onValueChange(result)
    }
    val editServiceName: (String) -> Unit = { service ->
        val base = serviceEditBase ?: item
        serviceEditBase = base
        val result = spec.withServiceName(item, service, base)
        lastServiceResult = result
        onServiceNameChange(result)
    }
    val onServiceFocusChanged: (Boolean) -> Unit = { focused ->
        if (focused) {
            if (serviceEditBase == null) serviceEditBase = item
        } else {
            serviceEditBase = null
            lastServiceResult = null
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (spec.supportsService) {
            // The service name (e.g. "Signal") is what the detail screen's link-action
            // resolver keys on, so it gets its own field rather than riding the generic
            // value field (issue: a handle alone never resolves to a link action).
            val serviceLabel = stringResource(R.string.contact_online_service_service)
            ServiceSuggestionsField(
                service = spec.serviceName(item),
                suggestions = serviceSuggestions,
                label = serviceLabel,
                onServiceNameChange = editServiceName,
                onSuggestionPicked = { suggestion ->
                    val result = spec.withServiceName(item, suggestion, item)
                    serviceEditBase = null
                    lastServiceResult = result
                    onServiceNameChange(result)
                },
                onFocusChanged = onServiceFocusChanged
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // T115: email/phone rows advertise their ContentType so the
            // Autofill service can offer a fill; other specs keep the plain
            // field (no standard hint exists for links/services/titles/info).
            // Issue #1726: date-valued entries (anniversaries) use the shared
            // read-only picker instead of a free-text mask.
            val valueMode = spec.valueMode
            if (valueMode != null) {
                DateField(
                    value = spec.value(item),
                    onValueChange = editValue,
                    label = valueLabel,
                    mode = valueMode,
                    allowClear = true,
                    modifier = valueModifier.weight(1f)
                )
            } else if (spec.contentType != null) {
                AutofillOutlinedTextField(
                    value = spec.value(item),
                    onValueChange = editValue,
                    label = valueLabel,
                    contentType = spec.contentType,
                    keyboardOptions = KeyboardOptions(keyboardType = spec.keyboardType),
                    placeholder = valueExample,
                    supportingText = valueHint,
                    modifier = valueModifier.weight(1f)
                )
            } else {
                ThemedOutlinedTextField(
                    value = spec.value(item),
                    onValueChange = editValue,
                    label = { Text(valueLabel) },
                    placeholder = valueExample?.let { { Text(it) } },
                    supportingText = valueHint?.let { { Text(it) } },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = spec.keyboardType),
                    modifier = valueModifier.weight(1f)
                )
            }
            IconButton(
                onClick = onRemove,
                enabled = canRemove,
                modifier = Modifier.focusRing(shape = CircleShape)
            ) {
                Icon(
                    Icons.Outlined.Delete,
                    contentDescription = stringResource(
                        R.string.contact_remove_named,
                        itemLabel,
                        rowNumber
                    )
                )
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TypeDropdown(
                current = spec.type(item),
                options = spec.typeOptions,
                onTypeChange = onTypeChange,
                modifier = Modifier.weight(1f)
            )
            if (spec.supportsPref) {
                // Issue #1724: a star here means "preferred value", but a star
                // everywhere else in the app means "favourite contact". A
                // selected FilterChip is unambiguous and announces its state.
                FilterChip(
                    selected = spec.pref(item) == 1,
                    onClick = onPrefToggle,
                    label = { Text(stringResource(R.string.contact_preferred)) },
                    modifier = Modifier.focusRing()
                )
            }
        }
    }
}

/**
 * Issue #3874: the editable service-name field with registry suggestions.
 * Free text stays valid and reports on every keystroke; the menu narrows to
 * suggestions whose name contains the typed text case-insensitively (all of
 * them when blank), and picking one passes the type's exact name. This is the
 * [CountryField] editable-anchor pattern, with the menu styling from
 * `LabelledDropdown`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ServiceSuggestionsField(
    service: String,
    suggestions: List<String>,
    label: String,
    onServiceNameChange: (String) -> Unit,
    onSuggestionPicked: (String) -> Unit,
    onFocusChanged: (Boolean) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val query = service.trim()
    val matches = suggestions.filter { it.contains(query, ignoreCase = true) }
    ExposedDropdownMenuBox(
        expanded = expanded && matches.isNotEmpty(),
        onExpandedChange = { expanded = it }
    ) {
        ThemedOutlinedTextField(
            value = service,
            onValueChange = {
                expanded = true
                onServiceNameChange(it)
            },
            label = { Text(label) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryEditable)
                .onFocusChanged { onFocusChanged(it.isFocused) }
        )
        ExposedDropdownMenu(
            expanded = expanded && matches.isNotEmpty(),
            onDismissRequest = { expanded = false }
        ) {
            matches.forEach { suggestion ->
                DropdownMenuItem(
                    text = { Text(suggestion) },
                    onClick = {
                        expanded = false
                        onSuggestionPicked(suggestion)
                    },
                    modifier = Modifier.menuItemFocusRing()
                )
            }
        }
    }
}

/**
 * A read-only type/label dropdown (home/work/cell/…). Selecting a standard
 * option stores its token; a loaded token not in [options] (free-text custom
 * labels round-trip via CardDAV X-ABLabel) renders verbatim. [label] defaults
 * to the generic "Type" caption [MultiValueRow] uses; a standalone top-level
 * field (e.g. Card.kind) passes its own field name instead.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TypeDropdown(
    current: String?,
    options: List<String>,
    onTypeChange: (String?) -> Unit,
    modifier: Modifier = Modifier,
    label: String = stringResource(R.string.contact_field_type)
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        modifier = modifier
    ) {
        ThemedOutlinedTextField(
            value = current?.takeIf { it.isNotBlank() }?.let { typeOptionLabel(it) }.orEmpty(),
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            singleLine = true,
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.contact_type_none)) },
                onClick = {
                    expanded = false
                    onTypeChange(null)
                },
                modifier = Modifier.menuItemFocusRing()
            )
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(typeOptionLabel(option)) },
                    onClick = {
                        expanded = false
                        onTypeChange(option)
                    },
                    modifier = Modifier.menuItemFocusRing()
                )
            }
        }
    }
}
