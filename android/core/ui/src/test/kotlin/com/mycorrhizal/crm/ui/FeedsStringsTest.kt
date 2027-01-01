package com.mycorrhizal.crm.ui

import com.mycorrhizal.crm.model.MoshiProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Issue #3902: the feed texts are the web app's `feeds.*`, word for word in every locale. Read from
 * the web's own locale files, so neither copy can drift unnoticed. A nested key is joined with
 * underscores: `rotateDialog.title` is `settings_feeds_rotate_dialog_title`.
 */
class FeedsStringsTest {

    private val required = listOf(
        "title",
        "description",
        "createButton",
        "noFeeds",
        "never",
        "kind.contact",
        "kind.aggregate",
        "detail.headlines",
        "detail.full",
        "columns.lastAccessed",
        "revokeAllButton",
        "rotateAria",
        "revokeAria",
        "rotateDialog.title",
        "rotateDialog.message",
        "rotateDialog.confirm",
        "revokeDialog.title",
        "revokeDialog.message",
        "revokeDialog.confirm",
        "revokeAllDialog.title",
        "revokeAllDialog.confirm",
        "createdDialog.title",
        "createdDialog.done",
        "rotatedDialog.title",
        "createDialog.nameLabel",
        "createDialog.detailLabel",
        "createDialog.fullWarning",
        "createDialog.readerCopyNotice",
        "createDialog.createButton",
        "url.copy",
        "url.warning"
    )

    /** Only compared when the app has them. */
    private val optional = listOf(
        // The form's screen title is Title Case, a string of its own (#4457).
        "createDialog.title",
        "loadError",
        "allContacts",
        "unknownContact",
        "kindContact",
        "detailHelp.headlines",
        "detailHelp.full",
        "columns.name",
        "columns.kind",
        "columns.detail",
        "columns.created",
        "columns.actions",
        "revokeSuccess",
        "createDialog.description",
        "createDialog.kindLabel",
        "url.label",
        "url.copied"
    )

    /** The contact page's action and the contact picker, which this ticket leaves out. */
    private val webOnly =
        listOf("subscribeAction", "createDialog.contactLabel", "createDialog.noContacts")

    private val plurals = listOf("revokeAllSuccess", "revokeAllDialog.message")

    /** "Contact: <name>" needs a name of its own, or it would be that of `kind.contact`. */
    private fun androidName(webKey: String) = "settings_feeds_" + when (webKey) {
        "kindContact" -> "kind_contact_named"
        else -> webKey.replace('.', '_').replace(Regex("[A-Z]")) { "_" + it.value.lowercase() }
    }

    private fun flatten(value: Any?, key: String): Map<String, String> = when (value) {
        is Map<*, *> -> value.entries.fold(emptyMap()) { all, (name, child) ->
            all + flatten(child, if (key.isEmpty()) "$name" else "$key.$name")
        }

        else -> mapOf(key to "$value")
    }

    private fun webTexts(locale: String): Map<String, String> {
        val json = File("../../../frontend/src/i18n/locales/$locale.json").readText()
        val all = MoshiProvider.get().adapter(Any::class.java).fromJson(json) as Map<*, *>
        return flatten(all["feeds"], "")
            .mapValues { it.value.replace("{{name}}", "%1\$s").replace("{{count}}", "%1\$d") }
    }

    private fun resources(valuesDir: String) =
        File("src/main/res/$valuesDir/strings.xml").readText()

    private fun String.unescaped() = replace("\\'", "'").replace("\\\"", "\"").trim()

    private fun androidTexts(valuesDir: String): Map<String, String> =
        Regex("""<string name="([^"]+)"[^>]*>([\s\S]*?)</string>""")
            .findAll(resources(valuesDir))
            .associate { it.groupValues[1] to it.groupValues[2].unescaped() }

    /** "one", "other" and so on to their texts; empty when the plural is missing. */
    private fun androidPlural(valuesDir: String, name: String): Map<String, String> {
        val block = Regex("""<plurals name="$name"[^>]*>([\s\S]*?)</plurals>""")
            .find(resources(valuesDir))?.groupValues?.get(1).orEmpty()
        return Regex("""<item quantity="(\w+)">([\s\S]*?)</item>""").findAll(block)
            .associate { it.groupValues[1] to it.groupValues[2].unescaped() }
    }

    private fun assertMatchesWeb(locale: String, valuesDir: String) {
        val web = webTexts(locale)
        assertEquals(
            "a web text is not listed here",
            (required + optional + webOnly + plurals).toSet(),
            web.keys.map { it.replace(Regex("_(one|many|other)$"), "") }.toSet()
        )
        val android = androidTexts(valuesDir)
        val keys = required + optional.filter { androidName(it) in android }
        assertEquals(
            valuesDir,
            keys.associate { androidName(it) to web.getValue(it) },
            keys.associate { androidName(it) to android[androidName(it)] }
        )
        plurals.forEach { key ->
            assertEquals(
                "$valuesDir: $key",
                web.filterKeys { it.startsWith("${key}_") }.mapKeys { it.key.substringAfter('_') },
                androidPlural(valuesDir, androidName(key))
            )
        }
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
