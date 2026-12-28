package com.mycorrhizal.crm.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Issue #3900: the CardDAV sync scope texts are the web app's `carddavSyncScope.*`, word for word
 * in every locale. Read from the web's own locale files, so neither copy can drift unnoticed. A web
 * text the Android screen may or may not need ([optional]) is only compared when it is there.
 */
class CardDavScopeStringsTest {

    private val required = listOf(
        "title",
        "description",
        "modeLabel",
        "modeAll",
        "modeInclude",
        "modeExclude",
        "includedCircles",
        "excludedCircles",
        "defaultCircle",
        "noDefaultCircle",
        "counts",
        "help",
        "save",
        "saveSuccess",
        "warnings.scope_empty",
        "warnings.default_circle_missing",
        "warnings.exclusion_empty"
    )

    /** The app has its own error and loading texts. */
    private val optional = listOf("saving", "saveError", "loadError")

    /** "modeAll" is settings_carddav_scope_mode_all, "warnings.x_y" is ..._warnings_x_y. */
    private fun androidName(webKey: String) = PREFIX +
        webKey.replace('.', '_').replace(Regex("[A-Z]")) { "_" + it.value.lowercase() }

    private fun entries(json: String): Map<String, String> =
        Regex(""""(\w+)":\s*"((?:[^"\\]|\\.)*)"""").findAll(json).associate {
            it.groupValues[1] to it.groupValues[2]
                .replace("{{inScope}}", "%1\$d")
                .replace("{{total}}", "%2\$d")
                .replace("{{count}}", "%1\$d")
        }

    /** Every web text; a warning's key is "warnings.<code>". */
    private fun webTexts(locale: String): Map<String, String> {
        val json = File("../../../frontend/src/i18n/locales/$locale.json").readText()
        val block = Regex(""""carddavSyncScope":\s*\{([\s\S]*?)\n {2}\}""")
            .findAll(json).single().groupValues[1]
        val warnings = Regex(""""warnings":\s*\{([^}]*)\}""").findAll(block).single()
        return entries(block.removeRange(warnings.range)) +
            entries(warnings.groupValues[1]).mapKeys { "warnings.${it.key}" }
    }

    private fun resources(valuesDir: String) =
        File("src/main/res/$valuesDir/strings.xml").readText()

    private fun androidTexts(valuesDir: String): Map<String, String> =
        Regex("""<string name="([^"]+)"[^>]*>([\s\S]*?)</string>""")
            .findAll(resources(valuesDir))
            .associate { it.groupValues[1] to it.groupValues[2].replace("\\'", "'") }

    /** The quantities of the removal question: "one" to its text, and so on. */
    private fun androidRemovalForms(valuesDir: String): Map<String, String> {
        val plural = Regex("""<plurals name="${PREFIX}confirm_removal"[^>]*>([\s\S]*?)</plurals>""")
            .find(resources(valuesDir))?.groupValues?.get(1).orEmpty()
        return Regex("""<item quantity="(\w+)">([\s\S]*?)</item>""").findAll(plural)
            .associate { it.groupValues[1] to it.groupValues[2].replace("\\'", "'") }
    }

    private fun assertMatchesWeb(locale: String, valuesDir: String) {
        val (plural, web) = webTexts(locale).entries.partition { it.key.startsWith(REMOVAL) }
            .let { (a, b) -> a.associate { it.toPair() } to b.associate { it.toPair() } }
        assertEquals("a web text is not listed here", (required + optional).toSet(), web.keys)
        val android = androidTexts(valuesDir)
        val keys = required + optional.filter { androidName(it) in android }
        assertEquals(
            valuesDir,
            keys.associate { androidName(it) to webParityText(it, web.getValue(it)) },
            keys.associate { androidName(it) to webParityText(it, android[androidName(it)]) }
        )
        assertEquals(
            "$valuesDir: the removal question",
            plural.mapKeys { it.key.removePrefix(REMOVAL) },
            androidRemovalForms(valuesDir)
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

    private companion object {
        const val PREFIX = "settings_carddav_scope_"
        const val REMOVAL = "confirmRemoval_"
    }
}
