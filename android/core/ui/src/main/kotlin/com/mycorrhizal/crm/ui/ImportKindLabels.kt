package com.mycorrhizal.crm.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/*
 * Labels for the import merge's tokens (issue #4427). An unknown token, from a newer server, gets
 * the neutral "Other field" label.
 */

/** The label of an `ImportAddedValue.kind`. */
@StringRes
fun importKindRes(kind: String): Int = when (kind) {
    "email" -> R.string.import_diff_kind_email
    "phone" -> R.string.import_diff_kind_phone
    "address" -> R.string.import_diff_kind_address
    "url" -> R.string.import_diff_kind_url
    "impp" -> R.string.import_diff_kind_impp
    "online_service" -> R.string.import_diff_kind_online_service
    "personal_info" -> R.string.import_diff_kind_personal_info
    "note" -> R.string.import_diff_kind_note
    "keyword" -> R.string.import_diff_kind_keyword
    "anniversary" -> R.string.import_diff_kind_anniversary
    "speak_to_as" -> R.string.import_diff_kind_speak_to_as
    "media" -> R.string.import_diff_kind_media
    "vcard_property" -> R.string.import_diff_kind_vcard_property
    "jscontact_property" -> R.string.import_diff_kind_jscontact_property
    "related_to" -> R.string.import_diff_kind_related_to
    "members" -> R.string.import_diff_kind_members
    "calendars" -> R.string.import_diff_kind_calendars
    "free_busy_urls" -> R.string.import_diff_kind_free_busy_urls
    "scheduling_addresses" -> R.string.import_diff_kind_scheduling_addresses
    "crypto_keys" -> R.string.import_diff_kind_crypto_keys
    "directories" -> R.string.import_diff_kind_directories
    "contact_uris" -> R.string.import_diff_kind_contact_uris
    "preferred_languages" -> R.string.import_diff_kind_preferred_languages
    "localizations" -> R.string.import_diff_kind_localizations
    "card_metadata" -> R.string.import_diff_kind_card_metadata
    else -> R.string.import_diff_kind_other
}

private val PASSTHROUGH_FIELD = Regex("""^passthrough\.(vcard|jscontact)\.(.+)$""")

/**
 * The label of a not-carried field name. A passthrough property keeps its own name beside the
 * label, since that is the only thing that identifies it.
 */
@Composable
fun notCarriedFieldLabel(field: String): String {
    val property = PASSTHROUGH_FIELD.matchEntire(field)
    if (property != null) {
        val (format, name) = property.destructured
        return "${stringResource(importKindRes("${format}_property"))} ($name)"
    }
    return stringResource(
        when {
            field == "pronouns" -> R.string.contact_pronouns
            field == "grammatical_gender" -> R.string.contact_grammatical_gender
            field.startsWith("card.") -> importKindRes("card_metadata")
            field.startsWith("localizations") -> importKindRes("localizations")
            else -> importKindRes(field)
        }
    )
}
