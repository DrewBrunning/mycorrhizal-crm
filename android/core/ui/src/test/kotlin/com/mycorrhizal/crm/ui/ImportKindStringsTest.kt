package com.mycorrhizal.crm.ui

import com.mycorrhizal.crm.model.MoshiProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #4427: the labels of the values an import adds, and the warning about a value it could not
 * carry over, are the web app's, word for word in every locale. Read from the web's own locale
 * files, so neither copy can drift unnoticed.
 */
class ImportKindStringsTest {

    private fun section(value: Any?, name: String) = (value as Map<*, *>)[name] as Map<*, *>

    private fun webImport(locale: String): Map<*, *> {
        val json = File("../../../frontend/src/i18n/locales/$locale.json").readText()
        val all = MoshiProvider.get().adapter(Any::class.java).fromJson(json)
        return section(section(all, "contacts"), "import")
    }

    private fun androidTexts(valuesDir: String): Map<String, String> =
        Regex("""<string name="([^"]+)"[^>]*>([\s\S]*?)</string>""")
            .findAll(File("src/main/res/$valuesDir/strings.xml").readText())
            .associate {
                it.groupValues[1] to
                    it.groupValues[2].replace("\\'", "'").replace("&amp;", "&").trim()
            }

    private fun assertMatchesWeb(locale: String, valuesDir: String) {
        val web = webImport(locale)
        val android = androidTexts(valuesDir)

        val webKinds = section(section(web, "preview"), "kind").mapKeys { "${it.key}" }
        assertEquals(
            "$valuesDir: the kinds",
            webKinds.toSortedMap(),
            android.filterKeys { it.startsWith(KIND_PREFIX) }
                .mapKeys { it.key.removePrefix(KIND_PREFIX) }
                .toSortedMap()
        )
        assertTrue("$locale has no label for an unknown kind", "other" in webKinds)

        listOf("not_carried", "not_carried_no_value").forEach { key ->
            val text = section(web, "warning")[key] as String?
            assertTrue("$locale has no warning text $key", text != null)
            assertEquals(
                "$valuesDir: $key",
                text!!.replace("{{field}}", "%1\$s").replace("{{value}}", "%2\$s"),
                android["import_report_warning_$key"]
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

    private companion object {
        const val KIND_PREFIX = "import_diff_kind_"
    }
}
