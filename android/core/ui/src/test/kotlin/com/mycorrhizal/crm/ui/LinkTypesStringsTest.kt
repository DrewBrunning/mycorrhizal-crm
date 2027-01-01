package com.mycorrhizal.crm.ui

import com.mycorrhizal.crm.model.MoshiProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Issue #4458: the Link types texts are the web app's `settings.linkFieldTypes.*`, word for word in
 * every locale. Read from the web's own locale files, so neither copy can drift unnoticed.
 */
class LinkTypesStringsTest {

    /** Web key to Android name, without the shared `settings_link_types_` prefix. */
    private val names = mapOf(
        "add" to "add",
        "name" to "name",
        "protocol" to "protocol",
        "protocolHelp" to "protocol_help",
        "preview" to "preview",
        "missingPlaceholder" to "error_missing_placeholder",
        "unsafeTemplate" to "error_unsafe",
        "category" to "category",
        "categoryOptions.messaging" to "category_messaging",
        "categoryOptions.social" to "category_social",
        "categoryOptions.other" to "category_other",
        "icon" to "icon",
        "iconDefault" to "icon_default",
        "iconLegacy" to "icon_legacy",
        "defaultBadge" to "default",
        "noLinkChip" to "no_link_chip",
        "edit" to "edit",
        "delete" to "delete",
        "moveUp" to "move_up",
        "moveDown" to "move_down",
        "deleteDialog.title" to "delete_title",
        "deleteDialog.message" to "delete_message"
    )

    /** Not compared, each with its reason. A new web key is in neither list and fails. */
    private val notCompared = mapOf(
        "title" to "a screen title, Title Case in English (#4385)",
        "addTitle" to "a screen title, Title Case in English (#4385)",
        "editTitle" to "a screen title, Title Case in English (#4385)",
        "noProtocol" to "the row says \"No link template\" (#3876, TC10)",
        "empty" to "the title of an EmptyState, which has no full stop",
        "description" to "the Settings row has its own summary (#3876)",
        "iconHelp" to "a dropdown needs no help",
        "loading" to "a progress indicator"
    )

    private fun flatten(value: Any?, key: String): Map<String, String> = when (value) {
        is Map<*, *> -> value.entries.fold(emptyMap()) { all, (name, child) ->
            all + flatten(child, if (key.isEmpty()) "$name" else "$key.$name")
        }

        else -> mapOf(key to "$value")
    }

    private fun webTexts(locale: String): Map<String, String> {
        val json = File("../../../frontend/src/i18n/locales/$locale.json").readText()
        val all = MoshiProvider.get().adapter(Any::class.java).fromJson(json) as Map<*, *>
        return flatten((all["settings"] as Map<*, *>)["linkFieldTypes"], "")
            .mapValues { it.value.replace(Regex("""\{\{(name|url)\}\}""")) { "%1\$s" } }
    }

    private fun androidTexts(valuesDir: String): Map<String, String> =
        Regex("""<string name="([^"]+)"[^>]*>([\s\S]*?)</string>""")
            .findAll(File("src/main/res/$valuesDir/strings.xml").readText())
            .associate {
                it.groupValues[1] to
                    it.groupValues[2].replace("\\'", "'").replace("\\\"", "\"")
            }

    private fun assertMatchesWeb(locale: String, valuesDir: String) {
        val web = webTexts(locale)
        assertEquals("a web text is not listed here", names.keys + notCompared.keys, web.keys)
        val android = androidTexts(valuesDir)
        // One line per difference: name, web text, Android text.
        assertEquals(
            valuesDir,
            emptyList<String>(),
            names.mapNotNull { (key, name) ->
                val text = android["settings_link_types_$name"]
                "$name: ${web[key]} / $text".takeIf { text != web[key] }
            }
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
