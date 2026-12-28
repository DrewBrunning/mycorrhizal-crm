package com.mycorrhizal.crm.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
            keys.associate { androidName(it) to webParityText(it, web.getValue(it)) },
            keys.associate { androidName(it) to webParityText(it, android[androidName(it)]) }
        )
        val plural = "revokeOthersSuccess_"
        assertEquals(
            "$valuesDir plural",
            web.filterKeys { it.startsWith(plural) }.mapKeys { it.key.removePrefix(plural) },
            androidPlural(valuesDir)
        )
    }

    /**
     * An unlinked session, and any session on a server older than v1.10.0, does not revoke the
     * device's biometric grant (issues #4021, #4049), so neither of those dialogs may promise
     * that the device has to sign in again.
     */
    private fun assertWarnsAboutBiometrics(valuesDir: String, stem: String, promise: String) {
        val texts = androidTexts(valuesDir)
        listOf("revoke_dialog_body_unlinked", "revoke_others_dialog_body").forEach { key ->
            val text = texts.getValue("settings_sessions_$key")
            assertTrue("$valuesDir $key: $text", text.contains(stem, ignoreCase = true))
            assertFalse("$valuesDir $key: $text", text.contains(promise, ignoreCase = true))
        }
    }

    @Test
    fun `no locale promises that a revoked device must sign in again`() {
        assertWarnsAboutBiometrics("values", "biometric", "need to sign in")
        assertWarnsAboutBiometrics("values-de", "biometri", "erneut anmelden")
        assertWarnsAboutBiometrics("values-es", "biométri", "de nuevo")
        assertWarnsAboutBiometrics("values-fr", "biométri", "devr")
        assertWarnsAboutBiometrics("values-it", "biometric", "dovr")
        assertWarnsAboutBiometrics("values-nl", "biometri", "opnieuw inloggen")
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
