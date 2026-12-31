package com.mycorrhizal.crm.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issues #4451 and #4433: the webhook event names and the "stopped for good" texts are the web
 * app's `settings.webhooks.*`, word for word in every locale. Read from the web's own locale
 * files, so neither copy can drift unnoticed and an event added there needs an Android label.
 */
class WebhookStringsTest {

    /** The web's text for each Android string name. */
    private fun webTexts(locale: String): Map<String, String> {
        val json = File("../../../frontend/src/i18n/locales/$locale.json").readText()
        val events = Regex(""""eventLabels":\s*\{([^}]*)\}""").findAll(json).single()
        val labels = Regex(""""([\w.]+)":\s*"([^"]*)"""").findAll(events.groupValues[1])
            .associate {
                "settings_webhooks_event_" + it.groupValues[1].replace('.', '_') to
                    it.groupValues[2]
            }
        assertTrue("${labels.keys}", "settings_webhooks_event_reminder_triggered" in labels)
        return labels + mapOf(
            "settings_webhooks_will_not_retry" to text(json, "willNotRetry"),
            "settings_webhooks_delivery_failing_permanently" to
                text(json, "deliveryFailingPermanently")
        )
    }

    private fun text(json: String, key: String): String =
        Regex(""""$key":\s*"([^"]*)"""").findAll(json).single().groupValues[1]

    private fun androidTexts(valuesDir: String): Map<String, String> =
        Regex("""<string name="([^"]+)"[^>]*>([\s\S]*?)</string>""")
            .findAll(File("src/main/res/$valuesDir/strings.xml").readText())
            .associate { it.groupValues[1] to it.groupValues[2].replace("\\'", "'") }

    private fun assertMatchesWeb(locale: String, valuesDir: String) {
        val web = webTexts(locale)
        val android = androidTexts(valuesDir)
        // One line per difference: name, web text, Android text.
        assertEquals(
            valuesDir,
            emptyList<String>(),
            web.filter { (name, text) -> android[name] != text }
                .map { (name, text) -> "$name: $text / ${android[name]}" }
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
