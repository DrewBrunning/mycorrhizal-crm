package com.mycorrhizal.crm.ui

import com.mycorrhizal.crm.model.MoshiProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #4442: the time format setting reads as on the web (`settings.timeFormat`) in every locale,
 * except that "Automatic" follows the device here, not the language.
 */
class TimeFormatStringsTest {

    private fun web(locale: String): Map<*, *> {
        val json = File("../../../frontend/src/i18n/locales/$locale.json").readText()
        val all = MoshiProvider.get().adapter(Any::class.java).fromJson(json) as Map<*, *>
        return (all["settings"] as Map<*, *>)["timeFormat"] as Map<*, *>
    }

    private fun android(valuesDir: String, name: String): String =
        Regex("""<string name="$name"[^>]*>([\s\S]*?)</string>""")
            .find(File("src/main/res/$valuesDir/strings.xml").readText())
            ?.groupValues?.get(1)?.replace("\\'", "'").orEmpty()

    @Test
    fun `the time format setting matches the web in every locale`() {
        LOCALES.forEach { (locale, dir) ->
            val options = web(locale)["options"] as Map<*, *>
            val expected = mapOf(
                "settings_time_format" to web(locale)["label"],
                "settings_time_format_12h" to options["12h"],
                "settings_time_format_24h" to options["24h"]
            )
            assertEquals(dir, expected, expected.mapValues { android(dir, it.key) })
        }
    }

    @Test
    fun `automatic uses the web's word but does not say that it follows the language`() {
        LOCALES.forEach { (locale, dir) ->
            val (word, reason) = ((web(locale)["options"] as Map<*, *>)["auto"] as String)
                .split(" (", limit = 2)
            val text = android(dir, "settings_time_format_auto")
            assertTrue("$dir: \"$text\" does not start with $word", text.startsWith(word))
            assertFalse("$dir: \"$text\" is the web's reason", reason in text)
        }
    }

    private companion object {
        val LOCALES = mapOf(
            "en" to "values",
            "de" to "values-de",
            "es" to "values-es",
            "fr" to "values-fr",
            "it" to "values-it",
            "nl" to "values-nl"
        )
    }
}
