package com.mycorrhizal.crm.model.network

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

/**
 * GET /search (T11/WP-86; folded into the Android contact list by T87): cross-entity full-text
 * search across notes, activities and (#2472) reusable entities. The response's `contacts` group
 * is not rendered as a second list — T87 treats the contact list's own `?search=` query (T85, FTS)
 * as the authority for contact results, since two lists would disagree on one screen. Each hit's
 * `matched_on` (#2630) and custom-field match (#3360) label the list's own rows with why they
 * matched ([matchedOnByContactId]). The one addition (#3647): a contact whose *only* match is a
 * custom-field value, which that query does not search, is merged into the same list as a row.
 */
@JsonClass(generateAdapter = true)
data class SearchResult(
    val query: String? = null,
    /** Canonical relation token when the whole query is a registry synonym ("brother" -> sibling_of). */
    @Json(name = "resolved_relation") val resolvedRelation: String? = null,
    val notes: List<SearchNoteHit> = emptyList(),
    val activities: List<SearchActivityHit> = emptyList(),
    /** Reusable entities (organisation/place/pet) matched by name (#2472); older servers omit it. */
    val entities: List<SearchEntityHit> = emptyList(),
    /**
     * Contact hits: read for their match labels, and (#3647) for contacts found only by a
     * custom-field value, which the contact list's own query cannot return.
     */
    val contacts: List<SearchContactHit> = emptyList()
) {
    /**
     * Contact id -> the fields the query matched (#2630, backend #2757). A contact the server did
     * not report on (older server, omitted when unknown, beyond the page) is absent.
     */
    fun matchedOnByContactId(): Map<Int, List<String>> = contacts
        .filter { it.id != 0 && !it.matchedOn.isNullOrEmpty() }
        .associate { it.id to it.matchedOn.orEmpty() }

    /** Contact id -> the custom field the query matched (#3360); only displayable matches. */
    fun customFieldMatchByContactId(): Map<Int, CustomFieldMatch> = contacts
        .filter { it.id != 0 }
        .mapNotNull { hit -> hit.customFieldMatch()?.let { hit.id to it } }
        .toMap()
}

/**
 * A search hit's custom-field match, already reduced to what may be displayed (#3158 / #3360):
 * [label] is the field definition's current label; [excerpt] is set only for a `normal` field.
 */
data class CustomFieldMatch(val label: String, val excerpt: String?)

/** Wire token of a `normal` custom field (the only one whose value may be excerpted). */
private const val CUSTOM_FIELD_NORMAL = "normal"
private const val CUSTOM_FIELD_SECRET = "secret"

/**
 * Fail-safe reduction of the wire triple: secret never shows (the server never sends it; this is
 * defence in depth), the excerpt shows only for an explicit `normal`, so a missing or unknown
 * sensitivity degrades to label-only.
 */
private fun customFieldMatchOf(
    field: String?,
    sensitivity: String?,
    excerpt: String?
): CustomFieldMatch? {
    val label = field?.trim().orEmpty()
    if (label.isEmpty() || sensitivity == CUSTOM_FIELD_SECRET) return null
    val shown = excerpt?.trim()?.takeIf { it.isNotEmpty() && sensitivity == CUSTOM_FIELD_NORMAL }
    return CustomFieldMatch(label, shown)
}

/**
 * The slice of a `GET /search` contact hit that is used: its id and which of its own fields the
 * query matched. [matchedOn] is a subset of `name`, `organization`, `email`, `phone`, `address`
 * in that order (a hardcoded mirror of the backend vocabulary; unknown tokens are ignored by the
 * UI) and is null when the server omits it.
 *
 * The identity and summary fields below exist so a contact found only by a custom-field value
 * (which `GET /contacts?search=` does not search) can be listed as a row (#3647, [toSummary]).
 */
@JsonClass(generateAdapter = true)
data class SearchContactHit(
    val id: Int = 0,
    val uid: String? = null,
    val firstname: String? = null,
    val lastname: String? = null,
    val nickname: String? = null,
    val fn: String? = null,
    @Json(name = "primary_email") val primaryEmail: String? = null,
    @Json(name = "primary_phone") val primaryPhone: String? = null,
    val org: String? = null,
    val photo: String? = null,
    val archived: Boolean = false,
    @Json(name = "is_favorite") val isFavorite: Boolean = false,
    @Json(name = "matched_on") val matchedOn: List<String>? = null,
    /** Custom field the query matched (#3158): its current label; null from an older server. */
    @Json(name = "matched_field") val matchedField: String? = null,
    /** `normal` or `private`; absent from an older server. */
    @Json(name = "matched_field_sensitivity") val matchedFieldSensitivity: String? = null,
    /** Excerpt of the matched value, sent only for a `normal` field. */
    val excerpt: String? = null
) {
    fun customFieldMatch(): CustomFieldMatch? =
        customFieldMatchOf(matchedField, matchedFieldSensitivity, excerpt)

    /** The list row for this hit (#3647); the circle membership is not part of a search hit. */
    fun toSummary(): ContactSummary = ContactSummary(
        id = id,
        uid = uid,
        firstname = firstname,
        lastname = lastname,
        nickname = nickname,
        fn = fn,
        primaryEmail = primaryEmail,
        primaryPhone = primaryPhone,
        org = org,
        photo = photo,
        archived = archived,
        isFavorite = isFavorite
    )
}

/** One matched reusable entity; `kind` and `sensitivity` are the wire tokens (see [EntityKind]). */
@JsonClass(generateAdapter = true)
data class SearchEntityHit(
    val id: String = "",
    val kind: String = EntityKind.ORGANISATION,
    val name: String = "",
    val sensitivity: String = "normal",
    /** Always `["name"]` from a server that reports it (#2630); null from an older one. */
    @Json(name = "matched_on") val matchedOn: List<String>? = null,
    /** See [SearchContactHit.matchedField] (#3158). */
    @Json(name = "matched_field") val matchedField: String? = null,
    @Json(name = "matched_field_sensitivity") val matchedFieldSensitivity: String? = null,
    val excerpt: String? = null
) {
    fun customFieldMatch(): CustomFieldMatch? =
        customFieldMatchOf(matchedField, matchedFieldSensitivity, excerpt)
}

/** One matched note (backend embeds `models.Note`, gorm.Model identity keys serialize PascalCase). */
@JsonClass(generateAdapter = true)
data class SearchNoteHit(
    @Json(name = "ID") val id: Int = 0,
    val content: String? = null,
    val date: String? = null,
    @Json(name = "contact_id") val contactId: Int? = null,
    @Json(name = "contact_name") val contactName: String? = null,
    val snippet: String? = null
)

/** One matched activity (backend embeds `models.Activity`). */
@JsonClass(generateAdapter = true)
data class SearchActivityHit(
    @Json(name = "ID") val id: Int = 0,
    val title: String? = null,
    val description: String? = null,
    val location: String? = null,
    val date: String? = null,
    val type: String? = null,
    val contacts: List<ContactFlat>? = null,
    val snippet: String? = null
)
