package com.mycorrhizal.crm.ui.theme

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #3041: every generated theme id needs a `theme_<id>` name in every shipped
 * locale. [themeDisplayName] falls back to the raw id when the resource is
 * missing, so a new `assets/themes/<id>.json` without translations renders as
 * "high-contrast" rather than failing loudly.
 *
 * [com.mycorrhizal.crm.ui.LocalesConsistencyTest] keeps the key sets equal
 * across locales; this pins that the generated ids are actually covered.
 */
class ThemeStringsTest {

    private val locales = listOf("values", "values-de", "values-es", "values-fr", "values-it")

    private fun keysFor(valuesDir: String): Set<String> {
        val file = File("src/main/res/$valuesDir/strings.xml")
        assertTrue("Missing resource file $valuesDir/strings.xml", file.exists())
        return Regex("""<string name="([^"]+)"""")
            .findAll(file.readText())
            .map { it.groupValues[1] }
            .toSet()
    }

    @Test
    fun `every generated theme has a name string in every locale`() {
        for (locale in locales) {
            val keys = keysFor(locale)
            for (id in GeneratedThemes.keys) {
                val key = "theme_" + id.replace('-', '_')
                assertTrue("$locale/strings.xml is missing $key", key in keys)
            }
        }
    }

    @Test
    fun `every generated theme has a description string in every locale`() {
        for (locale in locales) {
            val keys = keysFor(locale)
            for (id in GeneratedThemes.keys) {
                val key = "theme_" + id.replace('-', '_') + "_description"
                assertTrue("$locale/strings.xml is missing $key", key in keys)
            }
        }
    }

    @Test
    fun `the picker group headings exist in every locale`() {
        val groups = ThemeGroup.entries.map { "settings_theme_group_" + it.name.lowercase() }
        for (locale in locales) {
            val keys = keysFor(locale)
            for (key in groups) {
                assertTrue("$locale/strings.xml is missing $key", key in keys)
            }
        }
    }
}
