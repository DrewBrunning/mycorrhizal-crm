package com.mycorrhizal.crm.ui

import com.mycorrhizal.crm.model.MoshiProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Issue #4458: the Apply address dialog's texts are the web app's `household.applyAddress.*`, word
 * for word in every locale. Read from the web's own locale files, so neither copy can drift
 * unnoticed. The app's `loading` and `outcome_unknown` have no web counterpart.
 */
class HouseholdApplyStringsTest {

    /** Web key to Android name. */
    private val shared = mapOf(
        "title" to "households_apply_address",
        "modes.fill_empty" to "households_apply_mode_fill_empty",
        "modes.replace_home" to "households_apply_mode_replace_home",
        "applying" to "households_apply_applying",
        "sensitiveWarning" to "households_apply_sensitive_members",
        "sensitiveCheckbox" to "households_apply_sensitive_ack",
        "previousAddress" to "households_apply_previous_address",
        "preview.added" to "households_apply_outcome_added_preview",
        "preview.replaced" to "households_apply_outcome_replaced_preview",
        "outcomes.added" to "households_apply_outcome_added",
        "outcomes.replaced" to "households_apply_outcome_replaced",
        "outcomes.unchanged" to "households_apply_outcome_unchanged",
        "outcomes.skipped_has_home" to "households_apply_outcome_skipped_has_home",
        "outcomes.skipped_stale" to "households_apply_outcome_skipped_stale",
        "outcomes.skipped_not_current" to "households_apply_outcome_skipped_not_current",
        "outcomes.skipped_pet" to "households_apply_outcome_skipped_pet",
        "outcomes.failed" to "households_apply_outcome_failed"
    )

    private val androidOnly =
        setOf("households_apply_loading", "households_apply_outcome_unknown")

    /**
     * Not in the app's dialog: its icon button shares the title, the mode group has no caption,
     * nothing announces the preview, and Apply is the shared `data_apply_address`.
     */
    private val webOnly =
        setOf("button", "modeLabel", "apply", "previewReady", "finished", "saveFirst")

    private fun flatten(value: Any?, key: String): Map<String, String> = when (value) {
        is Map<*, *> -> value.entries.fold(emptyMap()) { all, (name, child) ->
            all + flatten(child, if (key.isEmpty()) "$name" else "$key.$name")
        }

        else -> mapOf(key to "$value")
    }

    private fun webTexts(locale: String): Map<String, String> {
        val json = File("../../../frontend/src/i18n/locales/$locale.json").readText()
        val all = MoshiProvider.get().adapter(Any::class.java).fromJson(json) as Map<*, *>
        return flatten((all["household"] as Map<*, *>)["applyAddress"], "")
            .mapValues { it.value.replace(Regex("""\{\{\w+\}\}"""), "%1\\\$s") }
    }

    private fun androidTexts(valuesDir: String): Map<String, String> =
        Regex("""<string name="(households_apply_[^"]+)"[^>]*>([\s\S]*?)</string>""")
            .findAll(File("src/main/res/$valuesDir/strings.xml").readText())
            .associate {
                it.groupValues[1] to it.groupValues[2].replace("\\'", "'").replace("\\\"", "\"")
            }

    private fun assertMatchesWeb(locale: String, valuesDir: String) {
        val web = webTexts(locale)
        val android = androidTexts(valuesDir)
        assertEquals("a web text is not listed here", shared.keys + webOnly, web.keys)
        assertEquals(
            "an app text is missing or not listed here",
            shared.values.toSet() + androidOnly,
            android.keys
        )
        assertEquals(
            valuesDir,
            shared.entries.associate { (key, name) -> name to web.getValue(key) },
            shared.values.associateWith { android.getValue(it) }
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
