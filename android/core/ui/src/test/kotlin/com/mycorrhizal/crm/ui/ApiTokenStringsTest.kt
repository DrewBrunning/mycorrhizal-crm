package com.mycorrhizal.crm.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Issues #4431 and #4432: what a token grants, "Never expires" and the DAV client details are the
 * web app's `apiTokens.*` texts, word for word in every locale. Read from the web's own locale
 * files, so neither copy can drift unnoticed.
 */
class ApiTokenStringsTest {

    private val webKeys = mapOf(
        "settings_api_tokens_label_carddav" to "scopeCardDAV",
        "settings_api_tokens_scope_calendar" to "scopeCalDAV",
        "settings_api_tokens_label_api_read" to "scopeAPIRead",
        "settings_api_tokens_scope_api" to "scopeAPIWrite",
        "settings_api_tokens_label_mcp" to "scopeMCP",
        "settings_api_tokens_never_expires" to "neverExpires",
        "settings_api_tokens_never_expires_help" to "neverExpiresHelp",
        "settings_api_tokens_client_help" to "clientHelp",
        "settings_api_tokens_username_label" to "usernameLabel",
        "settings_api_tokens_carddav_url_label" to "carddavUrlLabel",
        "settings_api_tokens_caldav_url_label" to "caldavUrlLabel"
    )

    /** The `createDialog` and `createdDialog` texts of `apiTokens`; only `title` is in both. */
    private fun webTexts(locale: String): Map<String, String> {
        val json = File("../../../frontend/src/i18n/locales/$locale.json").readText()
        val dialogs = json.substring(json.indexOf("\"apiTokens\": {"))
            .substringAfter("\"createDialog\": {").substringBefore("\"revokeDialog\": {")
        return Regex(""""(\w+)":\s*"([^"]*)"""").findAll(dialogs)
            .associate { it.groupValues[1] to it.groupValues[2] }
    }

    private fun androidTexts(valuesDir: String): Map<String, String> =
        Regex("""<string name="([^"]+)"[^>]*>([\s\S]*?)</string>""")
            .findAll(File("src/main/res/$valuesDir/strings.xml").readText())
            .associate { it.groupValues[1] to it.groupValues[2].replace("\\'", "'") }

    private fun assertMatchesWeb(locale: String, valuesDir: String) {
        val web = webTexts(locale)
        val android = androidTexts(valuesDir)
        assertEquals(
            valuesDir,
            webKeys.mapValues { (_, key) -> web.getValue(key) },
            webKeys.mapValues { (name, _) -> android[name] }
        )
    }

    @Test
    fun `English matches the web`() = assertMatchesWeb("en", "values")

    @Test
    fun `German matches the web`() = assertMatchesWeb("de", "values-de")

    @Test
    fun `Spanish matches the web`() = assertMatchesWeb("es", "values-es")

    @Test
    fun `French matches the web`() = assertMatchesWeb("fr", "values-fr")

    @Test
    fun `Italian matches the web`() = assertMatchesWeb("it", "values-it")

    @Test
    fun `Dutch matches the web`() = assertMatchesWeb("nl", "values-nl")
}
