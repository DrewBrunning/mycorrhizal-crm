package com.mycorrhizal.crm.ui.components

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.mycorrhizal.crm.model.network.ContactFieldGroup
import com.mycorrhizal.crm.model.network.ContactFieldKey
import com.mycorrhizal.crm.ui.R

/**
 * Issue #832: the display label for a [ContactFieldKey] toggle row (Contact
 * field settings) — reuses whatever label the contact form/detail screens
 * already show for that field, so a field's name in settings always matches
 * its name everywhere else. New keys with no prior Android UI get a new
 * string (`contact_gender`, `contact_speak_to_as`, …).
 */
@Composable
fun contactFieldLabel(key: ContactFieldKey): String = when (key) {
    ContactFieldKey.EMAILS -> stringResource(R.string.contact_email)
    ContactFieldKey.PHONES -> stringResource(R.string.contact_phone)
    ContactFieldKey.ADDRESSES -> stringResource(R.string.contact_address)
    ContactFieldKey.LINKS -> stringResource(R.string.contact_links)
    ContactFieldKey.IMPP_ADDRESSES -> stringResource(R.string.contact_impps)
    ContactFieldKey.SOCIAL_PROFILES -> stringResource(R.string.contact_social_profiles)
    ContactFieldKey.OTHER_ONLINE_SERVICES -> stringResource(R.string.contact_other_online_services)
    ContactFieldKey.NICKNAME -> stringResource(R.string.contact_nickname)
    ContactFieldKey.GENDER -> stringResource(R.string.contact_gender)
    ContactFieldKey.BIRTHDAY -> stringResource(R.string.contact_birthday)
    ContactFieldKey.ANNIVERSARY -> stringResource(R.string.contact_anniversary)
    ContactFieldKey.ANNIVERSARIES -> stringResource(R.string.contact_anniversaries)
    ContactFieldKey.PREFIX -> stringResource(R.string.contact_prefix)
    ContactFieldKey.MIDDLE_NAME -> stringResource(R.string.contact_middle_name)
    ContactFieldKey.SUFFIX -> stringResource(R.string.contact_suffix)
    ContactFieldKey.ORGANIZATIONS -> stringResource(R.string.contact_organization)
    ContactFieldKey.TITLES -> stringResource(R.string.contact_job_titles)
    ContactFieldKey.HOW_WE_MET -> stringResource(R.string.contact_how_we_met)
    ContactFieldKey.WORK_INFORMATION -> stringResource(R.string.contact_work_information)
    ContactFieldKey.CONTACT_INFORMATION -> stringResource(R.string.contact_contact_information)
    ContactFieldKey.SPEAK_TO_AS -> stringResource(R.string.contact_speak_to_as)
    ContactFieldKey.PERSONAL_INFO -> stringResource(R.string.contact_personal_info)
    ContactFieldKey.KEYWORDS -> stringResource(R.string.contact_keywords)
    ContactFieldKey.CARD_NOTES -> stringResource(R.string.contact_notes)
    ContactFieldKey.PREFERRED_LANGUAGES -> stringResource(R.string.contact_preferred_languages)
    ContactFieldKey.CARD_KIND -> stringResource(R.string.contact_card_kind_label)
    ContactFieldKey.LANGUAGE -> stringResource(R.string.contact_language)
}

/**
 * Issue #1775: one-line help only where two toggles look alike — the two anniversary
 * keys and the two language keys. A null result means no description is shown.
 */
@Composable
fun contactFieldDescription(key: ContactFieldKey): String? = when (key) {
    ContactFieldKey.ANNIVERSARY -> stringResource(
        R.string.settings_contact_fields_anniversary_description
    )

    ContactFieldKey.ANNIVERSARIES -> stringResource(
        R.string.settings_contact_fields_anniversaries_description
    )

    ContactFieldKey.LANGUAGE -> stringResource(
        R.string.settings_contact_fields_language_description
    )

    ContactFieldKey.PREFERRED_LANGUAGES -> stringResource(
        R.string.settings_contact_fields_preferred_languages_description
    )

    else -> null
}

@Composable
fun contactFieldGroupLabel(group: ContactFieldGroup): String = when (group) {
    ContactFieldGroup.COMMUNICATION -> stringResource(
        R.string.settings_contact_fields_group_communication
    )

    ContactFieldGroup.NAME -> stringResource(R.string.settings_contact_fields_group_name)

    ContactFieldGroup.WORK -> stringResource(R.string.settings_contact_fields_group_work)

    ContactFieldGroup.PERSONAL -> stringResource(R.string.settings_contact_fields_group_personal)

    ContactFieldGroup.MYCORRHIZAL -> stringResource(
        R.string.settings_contact_fields_group_mycorrhizal
    )
}

/**
 * Issue #4385: the label for a server field key (`job_title`), as the merge preview, the import
 * diff and the CSV column mapping send it; null for a key this build does not know.
 * `ServerContactFieldLabelsTest` reads the server's own tables and fails on a missing one.
 */
@StringRes
fun contactFieldLabelRes(field: String): Int? = when (field) {
    "firstname" -> R.string.import_field_firstname
    "lastname" -> R.string.import_field_lastname
    "middle_name" -> R.string.import_field_middle_name
    "prefix" -> R.string.import_field_prefix
    "suffix" -> R.string.import_field_suffix
    "nickname" -> R.string.import_field_nickname
    "gender" -> R.string.import_field_gender
    "birthday" -> R.string.import_field_birthday
    "anniversary" -> R.string.import_field_anniversary
    "email" -> R.string.import_field_email
    "email_label" -> R.string.import_field_email_label
    "phone" -> R.string.import_field_phone
    "phone_label" -> R.string.import_field_phone_label
    "address_street" -> R.string.import_field_address_street
    "address_city" -> R.string.import_field_address_city
    "address_region" -> R.string.import_field_address_region
    "address_postal" -> R.string.import_field_address_postal
    "address_country" -> R.string.import_field_address_country
    "address_label" -> R.string.import_field_address_label
    "url" -> R.string.import_field_url
    "url_label" -> R.string.import_field_url_label
    "impp" -> R.string.import_field_impp
    "impp_label" -> R.string.import_field_impp_label
    "organization" -> R.string.import_field_organization
    "department" -> R.string.import_field_department
    "job_title" -> R.string.import_field_job_title
    "role" -> R.string.import_field_role
    "how_we_met" -> R.string.import_field_how_we_met
    "work_information" -> R.string.import_field_work_information
    "contact_information" -> R.string.import_field_contact_information
    "circles" -> R.string.import_field_circles
    "tags" -> R.string.import_field_tags
    "target_closeness" -> R.string.target_closeness_label
    "cadence_policy" -> R.string.merge_field_cadence_policy
    "data_decay_policy" -> R.string.merge_field_data_decay_policy
    else -> null
}

/**
 * The translated name of a server field key. [fallback] is the server's own label: English for a
 * field newer than this build, or the user's name for a custom field (keyed by its id).
 */
@Composable
fun contactFieldLabel(field: String, fallback: String): String =
    contactFieldLabelRes(field)?.let { stringResource(it) } ?: fallback
