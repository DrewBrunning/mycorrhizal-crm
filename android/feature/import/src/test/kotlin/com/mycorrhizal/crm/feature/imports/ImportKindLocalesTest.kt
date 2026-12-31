package com.mycorrhizal.crm.feature.imports

import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mycorrhizal.crm.model.network.DuplicateMatch
import com.mycorrhizal.crm.model.network.ImportAddedValue
import com.mycorrhizal.crm.model.network.ImportMergeDiff
import com.mycorrhizal.crm.model.network.ImportResult
import com.mycorrhizal.crm.model.network.ImportRowIssue
import com.mycorrhizal.crm.model.network.ImportRowPreview
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #4427: every kind of value an import can add, and every field it can fail to carry over,
 * is named in the app's language in all six locales. The labels are found by resource name, so a
 * missing one is reported by its kind.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImportKindLocalesTest(private val locale: String) {

    /** Has to be in place before the compose rule starts its activity. */
    @get:Rule(order = 0)
    val device = object : ExternalResource() {
        override fun before() = RuntimeEnvironment.setQualifiers("+$locale-w400dp-h4000dp")
    }

    @get:Rule(order = 1)
    val composeTestRule = createComposeRule()

    /** The text of a string resource in this test's locale, or null when there is none. */
    private fun string(name: String): String? = R.string::class.java.fields
        .singleOrNull { it.name == name }
        ?.let { RuntimeEnvironment.getApplication().getString(it.getInt(null)) }

    private fun kindLabel(kind: String) = string("import_diff_kind_$kind")

    private fun textsOf(content: @Composable () -> Unit): List<String> {
        composeTestRule.setContent { MycorrhizalTheme { content() } }
        return composeTestRule
            .onAllNodes(
                SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
                useUnmergedTree = true
            )
            .fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
            .map { it.text }
    }

    @Test
    fun `the kinds listed here are the ones the server can emit`() {
        val emitted = Regex("""\bImportAddedKind\w+\s*=\s*"(\w+)"""")
            .findAll(File("../../../backend/models/import.go").readText())
            .map { it.groupValues[1] }

        assertEquals(KINDS.sorted(), emitted.sorted().toList())
    }

    @Test
    fun `every added kind has its own label in the merge preview`() {
        val row = ImportRowPreview(
            rowIndex = 0,
            parsedContact = mapOf("firstname" to "Ada"),
            suggestedAction = "update",
            duplicateMatch = DuplicateMatch(existingContactId = 9, matchReason = "email"),
            mergeDiff = ImportMergeDiff(
                added = (KINDS + "future_thing").map { ImportAddedValue(it, "value of $it") }
            )
        )
        val texts = textsOf {
            ImportReviewStep(
                rows = listOf(row),
                rowActions = mapOf(0 to "update"),
                onRowActionChange = { _, _ -> },
                onResolveAll = {},
                onConfirm = {}
            )
        }
        fun line(label: String?, kind: String) = RuntimeEnvironment.getApplication()
            .getString(R.string.import_diff_added, label, "value of $kind")

        val wrong = KINDS.filterNot { kind ->
            val label = kindLabel(kind)
            !label.isNullOrBlank() && '_' !in label && line(label, kind) in texts
        }
        assertEquals("kinds shown without their label", emptyList<String>(), wrong)
        val likeEmail = (KINDS + "other") - "email"
        assertEquals(
            "kinds that read as an email",
            emptyList<String>(),
            likeEmail.filter { kindLabel(it) == kindLabel("email") }
        )
        assertTrue("an unknown kind in: $texts", line(kindLabel("other"), "future_thing") in texts)
    }

    @Test
    fun `a value that was not carried over is described for every field`() {
        val issues = NOT_CARRIED.mapIndexed { index, field ->
            ImportRowIssue(
                row = index + 1,
                name = "Ada",
                status = "warning",
                concept = "not_carried",
                field = field.token,
                value = "kept-out-$index.",
                reason = "server text"
            )
        }
        val texts = textsOf {
            ImportResultReport(result = ImportResult(updated = 1, issues = issues), onDone = {})
        }

        NOT_CARRIED.forEachIndexed { index, field ->
            val text = texts.singleOrNull { "kept-out-$index." in it }
            assertTrue("${field.token} is not described in: $texts", text != null)
            val label = string(field.label)
            assertTrue("no text ${field.label}", label != null)
            assertTrue("$text lacks $label", label!! in text!!)
            field.detail?.let { assertTrue("$text lacks $it", it in text) }
            assertFalse(text, Regex("""passthrough|_|card\.|server text""") in text)
            if (locale != "en") assertFalse(text, "not carried over" in text)
        }
    }

    @Test
    fun `without its value a field is named and nothing is left open`() {
        val issue = ImportRowIssue(
            row = 1,
            name = "Ada",
            status = "warning",
            concept = "not_carried",
            field = "pronouns",
            reason = "server text"
        )
        val texts = textsOf {
            ImportResultReport(
                result = ImportResult(updated = 1, issues = listOf(issue)),
                onDone = {}
            )
        }

        val label = RuntimeEnvironment.getApplication().getString(R.string.contact_pronouns)
        val text = texts.singleOrNull { label in it }
        assertTrue("no line about $label in: $texts", text != null)
        assertFalse(text, Regex(""":\s*$|%\d|null""") in text!!)
        if (locale != "en") assertFalse(text, "not carried over" in text)
    }

    @Test
    fun `the neutral label is translated`() {
        val label = kindLabel("other")
        assertTrue("there is no label for an unknown kind", !label.isNullOrBlank())
        if (locale == "en") {
            assertEquals("Other field", label)
        } else {
            assertNotEquals("Other field", label)
        }
    }

    private class NotCarried(val token: String, val label: String, val detail: String? = null)

    companion object {
        /** Mirrors backend `models.ImportAddedKinds`. */
        private val KINDS = listOf(
            "email",
            "phone",
            "address",
            "url",
            "impp",
            "online_service",
            "personal_info",
            "note",
            "keyword",
            "anniversary",
            "speak_to_as",
            "media",
            "vcard_property",
            "jscontact_property",
            "related_to",
            "members",
            "calendars",
            "free_busy_urls",
            "scheduling_addresses",
            "crypto_keys",
            "directories",
            "contact_uris",
            "preferred_languages",
            "localizations",
            "card_metadata"
        )

        private fun kind(token: String, kind: String = token, detail: String? = null) =
            NotCarried(token, "import_diff_kind_$kind", detail)

        /** The field tokens of backend/services/contact_card_only_merge.go and their labels. */
        private val NOT_CARRIED = listOf(
            NotCarried("pronouns", "contact_pronouns"),
            NotCarried("grammatical_gender", "contact_grammatical_gender"),
            kind("anniversary"),
            kind("calendars"),
            kind("free_busy_urls"),
            kind("scheduling_addresses"),
            kind("crypto_keys"),
            kind("directories"),
            kind("contact_uris"),
            kind("preferred_languages"),
            kind("card.kind", "card_metadata"),
            kind("card.language", "card_metadata"),
            kind("card.prod_id", "card_metadata"),
            kind("localizations/titles", "localizations"),
            // The property's own name is data, so it stays visible beside the label.
            kind("passthrough.vcard.X-CLUB", "vcard_property", detail = "X-CLUB"),
            kind("passthrough.jscontact.x-vendor", "jscontact_property", detail = "x-vendor"),
            kind("future_field", "other")
        )

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun locales(): List<Array<Any>> =
            listOf("en", "de", "es", "fr", "it", "nl").map { arrayOf<Any>(it) }
    }
}
