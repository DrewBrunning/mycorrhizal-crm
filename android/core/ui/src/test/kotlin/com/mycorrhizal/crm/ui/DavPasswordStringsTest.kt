package com.mycorrhizal.crm.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Issue #3895: the CardDAV/CalDAV password texts are the web app's `davPassword.*`, word for word
 * in every locale. Read from the web's own locale files, so neither copy can drift unnoticed.
 */
class DavPasswordStringsTest {

    // The row label is `toggle` and errors use the existing localized-error helper, so web's
    // `title` and `error` have no Android surface (settled in the PR discussion for #3895).
    private val webKeys = mapOf(
        "settings_dav_password_description" to "description",
        "settings_dav_password_toggle" to "toggle",
        "settings_dav_password_two_factor_notice" to "twoFactorNotice",
        "settings_dav_password_success" to "success"
    )

    private fun webTexts(locale: String): Map<String, String> {
        val json = File("../../../frontend/src/i18n/locales/$locale.json").readText()
        val block = Regex(""""davPassword":\s*\{([^}]*)\}""").findAll(json).single()
        return Regex(""""(\w+)":\s*"([^"]*)"""").findAll(block.groupValues[1])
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
