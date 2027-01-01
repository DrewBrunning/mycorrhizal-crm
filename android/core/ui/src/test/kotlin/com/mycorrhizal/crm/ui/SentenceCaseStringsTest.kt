package com.mycorrhizal.crm.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #1760: section headings, labels and buttons are sentence case (Material 3,
 * and what the web app does) — "Overdue relationships", never "Overdue
 * Relationships". Screen titles, and the drawer and settings rows that name a
 * screen, are Title Case in English ([screenTitles]): "Circles & Tags", never
 * "Circles & tags". The other languages use sentence case for titles too, and
 * German is skipped because every German noun is capitalised by the language,
 * not by style.
 *
 * The check is a heuristic over short, non-sentence strings: a word after the
 * first that is a Capitalised Word is Title Case unless it is a proper noun
 * ([properNouns]) or the string is one of the reviewed [exceptions]. A word
 * that follows a sentence terminator (`.`, `?`, `!`, `:`) starts a new sentence and
 * is allowed to be capitalised.
 */
class SentenceCaseStringsTest {

    private val properNouns = setOf(
        "Immich", "Paperless", "Seafile", "Nextcloud", "ownCloud", "GeoPulse",
        "Gotify", "Mycorrhizal", "Meerkat", "Monica", "Android", "Go",
        // The file format name, like vCard (issue #3358).
        "Markdown"
    )

    /** key -> why it legitimately carries a capitalised non-initial word. */
    private val exceptions = mapOf(
        // The name of the Android system app, not a heading word.
        "contact_open_in_contacts" to "names the Contacts app",
        // "PO Box" is always written this way.
        "contact_address_pobox" to "fixed spelling of PO Box",
        // Maintainer-requested Title Case dialog title (issue #2166); English only.
        "settings_api_tokens_create_title" to "approved Title Case exception (#2166)",
        // Names the HTTP Authorization header and the Bearer scheme (issue #2102).
        "error_reason_auth_authorization_header_not_bearer" to "names the HTTP header and scheme",
        // Theme names are proper names and are Title Case by maintainer decision;
        // their descriptions stay sentence case (assets/themes/README.md naming rule).
        "theme_protanopia" to "theme proper name (Violet Cort)",
        "theme_deuteranopia" to "theme proper name (Indigo Milkcap)",
        "theme_tritanopia" to "theme proper name (Wild Orchid)",
        // Abbreviation expansions (issue #3236): the initial letters are the
        // acronym's name, not a heading style.
        "glossary_api" to "expands API",
        "glossary_csv" to "expands CSV",
        "glossary_json" to "expands JSON",
        "glossary_oidc" to "expands OIDC"
    )

    /**
     * Screen titles and the rows that name a screen. A new multi-word screen title is
     * added here. A button that opens or completes a screen keeps its own sentence-case
     * string (`contact_skills_add` next to `contact_skills_add_screen_title`).
     */
    private val screenTitles = setOf(
        "activity_edit_screen_title",
        "activity_new_screen_title",
        "agenda_mark_discussed_screen_title",
        "agenda_title",
        "assistant_activity_title",
        "attach_title",
        "audit_title",
        "bundle_restore_title",
        "contact_agenda",
        "contact_anniversary_add_screen_title",
        "contact_anniversary_edit",
        "contact_edit_title",
        "contact_entities",
        "contact_life_events",
        "contact_new",
        "contact_skills_add_screen_title",
        "contact_skills_edit",
        "contact_skills_interests",
        "contact_work_add_organization_screen_title",
        "contact_work_add_title_screen_title",
        "contact_work_edit_information_screen_title",
        "contact_work_edit_organization",
        "contact_work_edit_title",
        "custom_links_title",
        "data_custom_export_title",
        "duplicates_title",
        "forgot_password_title",
        "geopulse_title",
        "gifts_edit",
        "gifts_new_screen_title",
        "import_csv_title",
        "import_history_report_title",
        "import_history_title",
        "import_title",
        "import_vcf_title",
        "life_events_edit_screen_title",
        "life_events_new_screen_title",
        "life_events_title",
        "login_add_server_screen_title",
        "login_choose_server_screen_title",
        "login_two_factor_title",
        "meerkat_import_title",
        "merge_title",
        "monica_import_title",
        "nav_notes_unassigned",
        "note_edit",
        "note_new",
        "occasion_gift_list_title",
        "occasion_ob_create_title",
        "occasion_ob_edit_title",
        "preferences_edit",
        "preferences_new_screen_title",
        "prep_title",
        "register_title",
        "relationships_edit_title",
        "relationships_new_screen_title",
        "reminder_edit",
        "reminder_new",
        "settings_about_licenses",
        "settings_api_tokens_title",
        "settings_birthday_filter_title",
        "settings_calendar_sync_title",
        "settings_carddav_scope_title",
        "settings_circle_tag_triage",
        "settings_contact_fields_title",
        "settings_custom_fields_edit_title",
        "settings_custom_fields_migrate_define_title",
        "settings_custom_fields_migrate_done_title",
        "settings_custom_fields_migrate_review_title",
        "settings_custom_fields_new_title",
        "settings_custom_fields_title",
        "settings_delete_account_title",
        "settings_device_grants_title",
        "settings_feeds_create_screen_title",
        "settings_group_contacts_fields",
        "settings_group_privacy",
        "settings_licenses_title",
        "settings_link_types_add_screen_title",
        "settings_link_types_edit_screen_title",
        "settings_link_types_title",
        "settings_nextcloud_title",
        "settings_notifications_title",
        "settings_password_title",
        "settings_sessions_title",
        "settings_system_status_title",
        "settings_tracking",
        "settings_two_factor_title",
        "settings_webhooks_add_screen_title",
        "settings_webhooks_edit_screen_title",
        "shared_entities_from_contacts_title",
        "shared_entities_title",
        "shares_by_me_title",
        "shares_content_title",
        "shares_share_dialog_title",
        "shares_standing_title_activity",
        "shares_standing_title_circle",
        "shares_standing_title_note",
        "shares_title",
        "shares_with_me_title",
        "sysevents_title",
        "triage_title",
        "unsent_title",
        "users_title"
    )

    /** Words that stay lower case inside a Title Case screen title. */
    private val minorWords = setOf(
        "a", "an", "and", "as", "at", "by", "for", "from", "in", "of", "on", "or", "the", "to", "with"
    )

    /** Names whose own spelling starts with a lower-case letter. */
    private val lowerCaseNames = setOf("ownCloud")

    private val word = Regex("""^[A-ZÀ-Ý][a-zà-ÿ]+[,:?!.]?$""")

    private fun valuesFor(dir: String): Map<String, String> {
        val text = File("src/main/res/$dir/strings.xml").readText()
        return Regex("""<string name="([^"]+)"[^>]*>([^<]*)</string>""")
            .findAll(text)
            .associate { it.groupValues[1] to it.groupValues[2] }
    }

    /** The Title Case offenders in one locale, as `key | value`. */
    private fun offenders(dir: String): List<String> = valuesFor(dir)
        .filterKeys { it !in exceptions && !(dir == "values" && it in screenTitles) }
        .filterValues(::isTitleCase)
        .map { (key, value) -> "$key | $value" }

    internal fun isTitleCase(value: String): Boolean {
        val words = value.split(' ').filter { it.isNotBlank() }
        if (words.size < 2 || words.size > 7 || value.endsWith(".")) return false
        var sentenceStart = true
        for (w in words) {
            val bare = w.trimEnd(',', ':', '?', '!', '.')
            val capitalised = word.matches(w)
            if (!sentenceStart && capitalised && bare !in properNouns) return true
            if (w.isNotEmpty() && w.first().isLetter()) sentenceStart = false
            if (w.last() in "?!:.") sentenceStart = true
        }
        return false
    }

    /** Every word but the minor ones starts with a capital (or is not a word: "&"). */
    private fun isScreenTitleCase(value: String): Boolean =
        value.replace("&amp;", "&").split(' ').withIndex().all { (i, w) ->
            (i > 0 && w in minorWords) || w in lowerCaseNames || !w.first().isLowerCase()
        }

    @Test
    fun `English screen titles are Title Case`() {
        val titles = valuesFor("values").filterKeys { it in screenTitles }
        assertEquals("screen titles missing from strings.xml", screenTitles, titles.keys)
        assertEquals(
            "screen titles that are not Title Case",
            emptyMap<String, String>(),
            titles.filterValues { !isScreenTitleCase(it) }
        )
    }

    @Test
    fun `screen title rule keeps minor words lower case`() {
        assertTrue(isScreenTitleCase("Circle &amp; Tag Triage"))
        assertTrue(isScreenTitleCase("Shared with Me"))
        assertTrue(!isScreenTitleCase("Circle &amp; tag triage"))
        assertTrue(!isScreenTitleCase("Shared with me"))
    }

    @Test
    fun `English strings carry no Title Case headings`() {
        assertEquals(
            "Title Case strings in values/strings.xml",
            emptyList<String>(),
            offenders("values")
        )
    }

    @Test
    fun `Spanish French and Italian strings carry no Title Case headings`() {
        for (dir in listOf("values-es", "values-fr", "values-it", "values-nl")) {
            assertEquals(
                "Title Case strings in $dir/strings.xml",
                emptyList<String>(),
                offenders(dir)
            )
        }
    }

    @Test
    fun `heuristic flags Title Case and spares sentence case`() {
        assertTrue(isTitleCase("Overdue Relationships"))
        assertTrue(isTitleCase("Reasons to Reach Out"))
        assertTrue(isTitleCase("Email – Type"))
        assertTrue(!isTitleCase("Overdue relationships"))
        assertTrue(!isTitleCase("Link a Paperless document"))
        assertTrue(!isTitleCase("No account? Create one"))
        assertTrue(!isTitleCase("Single"))
    }
}
