package com.mycorrhizal.crm.ui.components

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.model.registry.ImportableContactFields
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Issue #4385: the merge preview and the import diff name a field by the server's key plus an
 * English label. The keys are read from the backend Go sources, so a field added there without
 * a translation here fails instead of showing English in every language.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ServerContactFieldLabelsTest {

    /** The keys of a Go scalar table, whose rows look like `{"job_title", "Job Title", func(...`. */
    private fun scalarKeys(source: String, tableStart: String): List<String> {
        val table = source.substringAfter(tableStart, "").substringBefore("\n}\n")
        return Regex("(?m)^\t\\{\"(\\w+)\", \"").findAll(table).map { it.groupValues[1] }.toList()
    }

    // Literal paths: compatci's android_filter_test.go matches each one against the CI filter.
    private val mergeSource =
        File("../../../backend/services/contact_merge_service.go").readText()
    private val mergeKeys = scalarKeys(mergeSource, "var mergeScalarFields = ")
    private val importKeys =
        scalarKeys(
            File("../../../backend/services/import_service.go").readText(),
            "var importMergeDiffScalars = "
        )
    private val policyKeys = Regex("(?m)^const \\w+PolicyConflictField = \"(\\w+)\"")
        .findAll(mergeSource).map { it.groupValues[1] }.toList()

    private fun text(field: String, language: String): String? {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val config = Configuration(context.resources.configuration)
        config.setLocale(Locale.forLanguageTag(language))
        return contactFieldLabelRes(field)?.let(
            context.createConfigurationContext(config)::getString
        )
    }

    @Test
    fun `the server tables are parsed completely`() {
        // Guards the regexes: a refactor of the Go files must not make the test below vacuous.
        assertEquals(17, mergeKeys.size)
        assertEquals(16, importKeys.size)
        assertEquals(listOf("cadence_policy", "data_decay_policy"), policyKeys)
    }

    @Test
    fun `every field the server can report has a label`() {
        val fields = (mergeKeys + importKeys + policyKeys + ImportableContactFields.ALL).toSet()
        assertEquals(emptyList<String>(), fields.filter { contactFieldLabelRes(it) == null })
        assertEquals(
            "two fields share a label",
            fields.size,
            fields.map { contactFieldLabelRes(it) }.toSet().size
        )
    }

    @Test
    fun `English labels are sentence case`() {
        assertEquals("Job title", text("job_title", "en"))
        assertEquals("How we met", text("how_we_met", "en"))
        assertEquals("Stay-in-touch cadence", text("cadence_policy", "en"))
        assertEquals("Data verification interval", text("data_decay_policy", "en"))
    }

    @Test
    fun `labels follow the language`() {
        val policies = listOf("cadence_policy", "data_decay_policy")
        assertEquals("Berufsbezeichnung", text("job_title", "de"))
        listOf("de", "es", "fr", "it", "nl").forEach { language ->
            assertEquals(
                "$language still shows English",
                emptyList<String>(),
                policies.filter { text(it, language) == text(it, "en") }
            )
        }
    }

    @Test
    fun `an unknown field has no label of its own`() {
        assertNull(contactFieldLabelRes("shoe_size"))
        assertNull(contactFieldLabelRes(""))
    }
}
