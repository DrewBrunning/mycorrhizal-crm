package com.mycorrhizal.crm.feature.settings

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import com.mycorrhizal.crm.feature.settings.FakeSystemStatusServer.Companion.outdated
import com.mycorrhizal.crm.feature.settings.FakeSystemStatusServer.Companion.withHealth
import com.mycorrhizal.crm.feature.settings.FakeSystemStatusServer.Companion.withStorage
import com.mycorrhizal.crm.model.network.HealthCheckDetail
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #3903: no label or value of the system status screen is broken inside a word, in any of the
 * six locales, on a narrow and a usual phone, at the normal and the largest font scale.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SystemStatusRowLayoutTest(
    private val locale: String,
    private val width: Int,
    private val fontScale: Float
) {

    /** Has to be in place before the compose rule starts its activity. */
    @get:Rule(order = 0)
    val device = object : ExternalResource() {
        override fun before() {
            RuntimeEnvironment.setQualifiers("+$locale-w${width}dp-h4000dp")
            RuntimeEnvironment.setFontScale(fontScale)
        }
    }

    @get:Rule(order = 1)
    val composeTestRule = createComposeRule()

    @Test
    fun `no word is broken across lines`() {
        val server = FakeSystemStatusServer(
            outdated.withHealth { copy(dataIntegrity = HealthCheckDetail("ok", null)) }
                .withStorage { copy(images = FakeSystemStatusServer.images) }
        )
        val viewModel = server.viewModel()
        composeTestRule.setContent {
            MycorrhizalTheme { SystemStatusScreen(onBack = {}, viewModel = viewModel) }
        }

        val texts = composeTestRule.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),
            useUnmergedTree = true
        )
        val broken = mutableListOf<String>()
        repeat(texts.fetchSemanticsNodes().size) { index ->
            val layouts = mutableListOf<TextLayoutResult>()
            texts[index].performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
                it(layouts)
            }
            layouts.single().let { layout ->
                val text = layout.layoutInput.text.text
                (0 until layout.lineCount - 1)
                    .map { layout.getLineEnd(it) }
                    .filterNot { end -> text[end - 1].isBreak() || text[end].isWhitespace() }
                    .forEach { end -> broken += "${text.take(end)}|${text.drop(end)}" }
            }
        }
        assertEquals(emptyList<String>(), broken.filterNot { it.replace("|", "") in TOO_LONG })
    }

    private fun Char.isBreak() = isWhitespace() || this in "-/—"

    companion object {
        /**
         * Words that do not fit a 320dp screen at font scale 2 even with the full width: one in a
         * German sentence that is not a row, and two Dutch check names (the line breaker does not
         * break at the hyphen of the first). Only hyphenation, which depends on the device, could
         * split these well.
         */
        private val TOO_LONG = setOf(
            "Alle Konfigurationsprüfungen bestanden.",
            "Database-integriteitscontrole",
            "Gegevensintegriteitscontrole"
        )

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}dp font {2}")
        fun devices(): List<Array<Any>> = listOf("en", "de", "es", "fr", "it", "nl").flatMap { l ->
            listOf(320, 411).flatMap { w ->
                listOf(1f, 2f).map { scale -> arrayOf<Any>(l, w, scale) }
            }
        }
    }
}
