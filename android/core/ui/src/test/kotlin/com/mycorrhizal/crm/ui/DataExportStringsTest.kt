package com.mycorrhizal.crm.ui

import com.mycorrhizal.crm.model.MoshiProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Issue #4429: what the full-fidelity exports hold is a privacy statement, so the app says it in
 * the web app's words, in every locale. Read from the web's own locale files, so neither copy can
 * drift unnoticed.
 */
class DataExportStringsTest {

    /** Key under the web's `settings.export` to Android name. */
    private val shared = mapOf(
        "sensitivityNotice" to "data_export_sensitivity_notice",
        "bundleConfirmTitle" to "data_bundle_confirm_title",
        "bundleConfirmMessage" to "data_bundle_confirm_message",
        "bundleConfirmAction" to "data_bundle_confirm_action"
    )

    private fun webTexts(locale: String): Map<*, *> {
        val json = File("../../../frontend/src/i18n/locales/$locale.json").readText()
        val all = MoshiProvider.get().adapter(Any::class.java).fromJson(json) as Map<*, *>
        return (all["settings"] as Map<*, *>)["export"] as Map<*, *>
    }

    private fun androidText(valuesDir: String, name: String): String? =
        Regex("""<string name="$name"[^>]*>([\s\S]*?)</string>""")
            .find(File("src/main/res/$valuesDir/strings.xml").readText())
            ?.groupValues?.get(1)?.replace("\\'", "'")?.replace("\\\"", "\"")

    private fun assertMatchesWeb(locale: String, valuesDir: String) {
        val web = webTexts(locale)
        assertEquals(
            valuesDir,
            shared.entries.associate { (key, name) -> name to web[key] },
            shared.values.associateWith { androidText(valuesDir, it) }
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

    /** The CSV and the bundle include private and secret items, so nothing may say otherwise. */
    @Test
    fun `the description no longer claims that sensitive fields are left out`() {
        val expected = mapOf(
            "values" to "Download a copy of your data.",
            "values-de" to "Laden Sie eine Kopie Ihrer Daten herunter.",
            "values-es" to "Descarga una copia de tus datos.",
            "values-fr" to "Téléchargez une copie de vos données.",
            "values-it" to "Scarica una copia dei tuoi dati.",
            "values-nl" to "Download een kopie van je gegevens."
        )

        assertEquals(
            expected,
            expected.keys.associateWith { androidText(it, "data_export_description") }
        )
    }
}
