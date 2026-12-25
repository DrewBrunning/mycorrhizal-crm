package com.mycorrhizal.crm.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #3901: the address book texts are the web app's `settings.contactSync.*`, word for word in
 * every locale. Read from the web's own locale files, so neither copy can drift unnoticed.
 */
class ContactSyncStringsTest {

    private val required = listOf(
        // Was an Android text that sent the user to the web app to add or edit.
        "description",
        "dialogInfo",
        "add",
        "empty",
        "syncSuccess",
        "syncNow",
        "addTitle",
        "editTitle",
        "name",
        "url",
        "urlHelp",
        "insecureUrlWarning",
        "username",
        "password",
        "credentialsOptional",
        "passwordKeep",
        "autoSync",
        "deleteTitle",
        "deleteConfirm"
    )

    /**
     * Only compared when the app has them: the rows already use the calendar rows' texts, and the
     * app words its own errors.
     */
    private val optional = listOf(
        "loadError",
        "saveError",
        "deleteError",
        "syncError",
        "neverSynced",
        "lastSynced",
        "disabled",
        "syncFailed",
        "healthLastRun"
    )

    /** The section title is already there, as "Contact sync" where the web has "Contact Sync". */
    private val alreadyThere = listOf("title")

    /** "syncNow" is settings_contact_sync_sync_now. */
    private fun androidName(webKey: String) =
        PREFIX + webKey.replace(Regex("[A-Z]")) { "_" + it.value.lowercase() }

    private fun webTexts(locale: String): Map<String, String> {
        val json = File("../../../frontend/src/i18n/locales/$locale.json").readText()
        val block = Regex(""""contactSync":\s*\{([^{}]*(?:\{\{\w+\}\}[^{}]*)*)\}""")
            .findAll(json).single { "insecureUrlWarning" in it.value }.groupValues[1]
        return Regex(""""(\w+)":\s*"((?:[^"\\]|\\.)*)"""").findAll(block)
            .associate { it.groupValues[1] to it.groupValues[2].toFormat() }
            .filterKeys { !it.startsWith("syncFailedCount_") }
    }

    private fun String.toFormat() = this
        .replace("{{created}}", "%1\$d")
        .replace("{{updated}}", "%2\$d")
        .replace("{{archived}}", "%3\$d")
        .replace("{{skipped}}", "%4\$d")
        .replace("{{name}}", "%1\$s")
        .replace("{{date}}", "%1\$s")

    private fun String.unescaped() = replace("\\'", "'").replace("\\\"", "\"").trim()

    /** A plural counts as its text when every quantity says the same, as the web has only one. */
    private fun androidTexts(valuesDir: String): Map<String, String> {
        val xml = File("src/main/res/$valuesDir/strings.xml").readText()
        val strings = Regex("""<string name="([^"]+)"[^>]*>([\s\S]*?)</string>""").findAll(xml)
            .associate { it.groupValues[1] to it.groupValues[2].unescaped() }
        val plurals = Regex("""<plurals name="([^"]+)"[^>]*>([\s\S]*?)</plurals>""").findAll(xml)
            .associate { plural ->
                plural.groupValues[1] to
                    Regex("""<item [^>]*>([\s\S]*?)</item>""").findAll(plural.groupValues[2])
                        .map { it.groupValues[1].unescaped() }.distinct().joinToString(" | ")
            }
        return strings + plurals
    }

    private fun assertMatchesWeb(locale: String, valuesDir: String) {
        val web = webTexts(locale)
        assertEquals(
            "a web text is not listed here",
            (required + optional + alreadyThere).toSet(),
            web.keys
        )
        val android = androidTexts(valuesDir)
        val keys = required + optional.filter { androidName(it) in android }
        assertEquals(
            valuesDir,
            keys.associate { androidName(it) to web.getValue(it) },
            keys.associate { androidName(it) to android[androidName(it)] }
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

    @Test
    fun `the two texts the web does not have are translated in every locale`() {
        val english = androidTexts("values")
        val names = listOf("password_set", "clear_password").map { PREFIX + it }
        assertEquals(listOf("Password set", "Clear password"), names.map { english[it] })

        listOf("de", "es", "fr", "it", "nl").forEach { locale ->
            val texts = androidTexts("values-$locale")
            names.forEach { name ->
                assertTrue("$locale: $name is missing", !texts[name].isNullOrBlank())
                assertNotEquals("$locale: $name is English", english[name], texts[name])
            }
        }
    }

    private companion object {
        const val PREFIX = "settings_contact_sync_"
    }
}
