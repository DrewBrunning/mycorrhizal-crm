package com.mycorrhizal.crm.ui.theme

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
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

    private val locales = listOf(
        "values",
        "values-de",
        "values-es",
        "values-fr",
        "values-it",
        "values-nl"
    )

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

    private fun valueOf(valuesDir: String, key: String): String? =
        Regex("""<string name="$key">(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
            .find(File("src/main/res/$valuesDir/strings.xml").readText())
            ?.groupValues
            ?.get(1)

    // #3113: TalkBack reads the picker as "<label>: <theme>". The description starts with the
    // visible label so the spoken name contains the visible one (WCAG 2.5.3), carries exactly one
    // %1$s for the theme name, and is a real translation in every locale (frontend trap #5).
    @Test
    fun `the colour theme description is translated and starts with the visible label`() {
        val english = valueOf("values", "settings_color_theme_current")
        assertNotNull("values/strings.xml is missing settings_color_theme_current", english)
        for (locale in locales) {
            val value = valueOf(locale, "settings_color_theme_current")
            assertNotNull("$locale/strings.xml is missing settings_color_theme_current", value)
            val placeholders = value!!.split("%1\$s").size - 1
            assertEquals("$locale: exactly one %1\$s", 1, placeholders)
            val label = valueOf(locale, "settings_color_theme")!!
            val message = "$locale: \"$value\" must start with its label \"$label\""
            assertTrue(message, value.startsWith(label))
            if (locale != "values") {
                assertNotEquals(
                    "$locale: settings_color_theme_current is untranslated",
                    english,
                    value
                )
            }
        }
    }
}
