package com.mycorrhizal.crm.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Issue #3896: the active-session texts are the web app's `sessions.*`, word for word in every
 * locale. Read from the web's own locale files, so neither copy can drift unnoticed. A web text the
 * Android screen may or may not need ([optional]) is only compared when it is there.
 */
class SessionsStringsTest {

    private val required = listOf(
        "title",
        "lastSeen",
        "unknownDevice",
        "thisDevice",
        "revoke",
        "revokeCurrent",
        "revokeNamed",
        "revokeNamedDuplicate",
        "revokeOthersButton",
        "empty"
    )

    private val optional = listOf(
        "description",
        "loadError",
        "revokeSuccess",
        "revokeCurrentSuccess",
        "revokeError",
        "revokeOthersError",
        "device",
        "signedIn",
        "actions"
    )

    /** "revokeNamed" is settings_sessions_revoke_named. */
    private fun androidName(webKey: String) =
        "settings_sessions_" + webKey.replace(Regex("[A-Z]")) { "_" + it.value.lowercase() }

    private fun webTexts(locale: String): Map<String, String> {
        val json = File("../../../frontend/src/i18n/locales/$locale.json").readText()
        // The texts contain {{placeholders}}, so the block ends at a brace on its own line.
        val block = Regex(""""sessions":\s*\{\n([\s\S]*?)\n\s*\}""").findAll(json).single()
        return Regex(""""(\w+)":\s*"([^"]*)"""").findAll(block.groupValues[1])
            .associate { it.groupValues[1] to it.groupValues[2] }
    }

    private fun resources(valuesDir: String) =
        File("src/main/res/$valuesDir/strings.xml").readText()

    /** Android's numbered arguments as web's names, in the order web's English text has them. */
    private fun webStyle(text: String) = text
        .replace("\\'", "'")
        .replace("%1\$s", "{{device}}")
        .replace("%2\$s", "{{lastSeen}}")
        .replace(Regex("""%3\$[ds]"""), "{{number}}")

    private fun androidTexts(valuesDir: String): Map<String, String> =
        Regex("""<string name="([^"]+)"[^>]*>([\s\S]*?)</string>""")
            .findAll(resources(valuesDir))
            .associate { it.groupValues[1] to webStyle(it.groupValues[2]) }

    /** Quantity to text of settings_sessions_revoke_others_success, null when it is missing. */
    private fun androidPlural(valuesDir: String): Map<String, String>? = Regex(
        """<plurals name="settings_sessions_revoke_others_success"[^>]*>([\s\S]*?)</plurals>"""
    ).find(resources(valuesDir))?.let { block ->
        Regex("""<item quantity="(\w+)">([\s\S]*?)</item>""")
            .findAll(block.groupValues[1])
            .associate {
                it.groupValues[1] to it.groupValues[2]
                    .replace("\\'", "'")
                    .replace(Regex("""%(1\$)?d"""), "{{count}}")
            }
    }

    private fun assertMatchesWeb(locale: String, valuesDir: String) {
        val web = webTexts(locale)
        val android = androidTexts(valuesDir)
        val keys = required + optional.filter { androidName(it) in android }
        assertEquals(
            valuesDir,
            keys.associate { androidName(it) to web.getValue(it) },
            keys.associate { androidName(it) to android[androidName(it)] }
        )
        val plural = "revokeOthersSuccess_"
        assertEquals(
            "$valuesDir plural",
            web.filterKeys { it.startsWith(plural) }.mapKeys { it.key.removePrefix(plural) },
            androidPlural(valuesDir)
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
