package com.mycorrhizal.crm.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Issue #3899: the birthday filter texts are the web app's `birthdayFilter.*`, word for word in
 * every locale. Read from the web's own locale files, so neither copy can drift unnoticed. A web
 * text the Android screen may or may not need ([optional]) is only compared when it is there.
 */
class BirthdayFilterStringsTest {

    private val required = listOf(
        "title",
        "description",
        "modeLabel",
        "modeAll",
        "modeInclude",
        "modeExclude",
        "includedCircles",
        "excludedCircles",
        "help",
        "save",
        "saveSuccess"
    )

    /** The app has its own error and loading texts. */
    private val optional = listOf("saving", "saveError", "loadError", "loading")

    /** "modeAll" is settings_birthday_filter_mode_all. */
    private fun androidName(webKey: String) =
        "settings_birthday_filter_" + webKey.replace(Regex("[A-Z]")) { "_" + it.value.lowercase() }

    private fun webTexts(locale: String): Map<String, String> {
        val json = File("../../../frontend/src/i18n/locales/$locale.json").readText()
        val block = Regex(""""birthdayFilter":\s*\{([^}]*)\}""").findAll(json).single()
        return Regex(""""(\w+)":\s*"((?:[^"\\]|\\.)*)"""").findAll(block.groupValues[1])
            .associate { it.groupValues[1] to it.groupValues[2] }
    }

    private fun androidTexts(valuesDir: String): Map<String, String> =
        Regex("""<string name="([^"]+)"[^>]*>([\s\S]*?)</string>""")
            .findAll(File("src/main/res/$valuesDir/strings.xml").readText())
            .associate { it.groupValues[1] to it.groupValues[2].replace("\\'", "'") }

    private fun assertMatchesWeb(locale: String, valuesDir: String) {
        val web = webTexts(locale)
        assertEquals("a web text is not listed here", (required + optional).toSet(), web.keys)
        val android = androidTexts(valuesDir)
        val keys = required + optional.filter { androidName(it) in android }
        assertEquals(
            valuesDir,
            keys.associate { androidName(it) to webParityText(it, web.getValue(it)) },
            keys.associate { androidName(it) to webParityText(it, android[androidName(it)]) }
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
