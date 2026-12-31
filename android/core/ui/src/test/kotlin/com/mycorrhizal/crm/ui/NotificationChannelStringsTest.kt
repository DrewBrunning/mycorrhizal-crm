package com.mycorrhizal.crm.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Issue #4450: the private-address warning is the web app's text, word for word in every locale.
 * Read from the web's own locale files, so neither copy can drift unnoticed.
 */
class NotificationChannelStringsTest {

    private fun webText(locale: String): String {
        val json = File("../../../frontend/src/i18n/locales/$locale.json").readText()
        return Regex(""""privateUrlWarning":\s*"([^"]*)"""").findAll(json).single().groupValues[1]
    }

    private fun androidTexts(valuesDir: String): Map<String, String> =
        Regex("""<string name="([^"]+)"[^>]*>([\s\S]*?)</string>""")
            .findAll(File("src/main/res/$valuesDir/strings.xml").readText())
            .associate { it.groupValues[1] to it.groupValues[2].replace("\\'", "'") }

    private fun assertMatchesWeb(locale: String, valuesDir: String) = assertEquals(
        valuesDir,
        webText(locale),
        androidTexts(valuesDir)["settings_notifications_private_url_warning"]
    )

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
