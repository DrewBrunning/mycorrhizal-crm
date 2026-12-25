package com.mycorrhizal.crm.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #3897: the "Your contact" texts. Two are the web app's `settings.selfContact.*`, word for
 * word in every locale, read from the web's own files. "Not set" and the hint are new: the hint has
 * to name the action exactly as that locale's contact page labels it (`contact_mark_as_me`).
 *
 * Web's `saveSuccess` and `saveError` have no Android surface (settled in the PR discussion for
 * #3897): this row never sets a contact, and a failed Clear shows the app's usual localized error.
 */
class SelfContactStringsTest {

    private val webKeys = mapOf(
        "settings_self_contact_title" to "title",
        "settings_self_contact_clear_success" to "clearSuccess"
    )

    private fun webTexts(locale: String): Map<String, String> {
        val json = File("../../../frontend/src/i18n/locales/$locale.json").readText()
        val block = Regex(""""selfContact":\s*\{([\s\S]*?)\n\s*\}""").findAll(json).single()
        return Regex(""""(\w+)":\s*"((?:[^"\\]|\\.)*)"""").findAll(block.groupValues[1])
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

    /** The new texts exist, are translated, and the hint quotes the action's label. */
    private fun assertNewTexts(valuesDir: String) {
        val texts = androidTexts(valuesDir)
        val english = androidTexts("values")
        listOf(NONE, HINT).forEach { name ->
            assertTrue("$name is missing in $valuesDir", !texts[name].isNullOrBlank())
            assertNotEquals("$name is untranslated in $valuesDir", english[name], texts[name])
        }
        val action = texts.getValue("contact_mark_as_me")
        assertTrue(
            "the hint in $valuesDir does not name \"$action\": ${texts[HINT]}",
            texts.getValue(HINT).contains(action)
        )
    }

    @Test
    fun `English matches the web, and the ticket for the new texts`() {
        assertMatchesWeb("en", "values")
        val english = androidTexts("values")
        assertEquals("Not set", english[NONE])
        assertEquals("Open a contact and choose This is me.", english[HINT])
        assertTrue(english.getValue(HINT).contains(english.getValue("contact_mark_as_me")))
    }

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

    @Test
    fun `German has the new texts`() = assertNewTexts("values-de")

    @Test
    fun `Spanish has the new texts`() = assertNewTexts("values-es")

    @Test
    fun `French has the new texts`() = assertNewTexts("values-fr")

    @Test
    fun `Italian has the new texts`() = assertNewTexts("values-it")

    @Test
    fun `Dutch has the new texts`() = assertNewTexts("values-nl")

    private companion object {
        const val NONE = "settings_self_contact_none"
        const val HINT = "settings_self_contact_hint"
    }
}
