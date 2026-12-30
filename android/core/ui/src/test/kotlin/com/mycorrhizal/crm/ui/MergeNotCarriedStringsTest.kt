package com.mycorrhizal.crm.ui

import com.mycorrhizal.crm.model.MoshiProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Issue #4446: the list of values a contact merge drops is the web app's, word for word in every
 * locale. Read from the web's own locale files, so neither copy can drift unnoticed.
 */
class MergeNotCarriedStringsTest {

    private fun webTexts(locale: String): Map<*, *> {
        val json = File("../../../frontend/src/i18n/locales/$locale.json").readText()
        val all = MoshiProvider.get().adapter(Any::class.java).fromJson(json) as Map<*, *>
        return all["contactMerge"] as Map<*, *>
    }

    private fun androidText(valuesDir: String, name: String): String? =
        Regex("""<string name="$name"[^>]*>([\s\S]*?)</string>""")
            .find(File("src/main/res/$valuesDir/strings.xml").readText())
            ?.groupValues?.get(1)?.replace("\\'", "'")

    private fun assertMatchesWeb(locale: String, valuesDir: String) {
        val web = webTexts(locale)
        assertEquals(
            valuesDir,
            listOf(
                web["notCarried"],
                "${web["notCarriedValue"]}".replace("{{field}}", "%1\$s")
                    .replace("{{value}}", "%2\$s")
            ),
            listOf("merge_not_carried", "merge_not_carried_value")
                .map { androidText(valuesDir, it) }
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
