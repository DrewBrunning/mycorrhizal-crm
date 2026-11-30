package com.mycorrhizal.crm.ui.gallery

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.mycorrhizal.crm.ui.theme.GeneratedThemes
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #3055: the debug-only gallery renders under every generated theme in light and dark
 * without crashing, and every interactive element is named. Parameters come from
 * [GeneratedThemes], so a new theme file joins this test with no edit.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThemeGalleryScreenTest(private val themeId: String, private val dark: Boolean) {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `renders and every interactive element has a label`() {
        composeTestRule.setContent { ThemeGalleryScreen(themeId = themeId, darkTheme = dark) }
        composeTestRule.onNodeWithTag(GALLERY_TAG).assertIsDisplayed()

        val interactive = SemanticsMatcher("is interactive") { node ->
            val c = node.config
            c.contains(SemanticsActions.OnClick) ||
                c.contains(SemanticsActions.SetProgress) ||
                c.contains(SemanticsActions.SetText)
        }
        val unnamed = SemanticsMatcher("has no text or content description") { node ->
            val c = node.config
            val hasText = c.getOrNull(SemanticsProperties.Text)?.isNotEmpty() == true
            val hasDescription = c.getOrNull(
                SemanticsProperties.ContentDescription
            )?.isNotEmpty() == true
            !hasText && !hasDescription
        }
        val offenders = composeTestRule.onAllNodes(interactive and unnamed).fetchSemanticsNodes()
        assertTrue(
            "unlabelled interactive elements under $themeId dark=$dark: ${offenders.map { it.id }}",
            offenders.isEmpty()
        )
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun parameters(): List<Array<Any>> = GeneratedThemes.keys.flatMap { id ->
            listOf(
                arrayOf<Any>(id, false),
                arrayOf<Any>(id, true)
            )
        }
    }
}

/** The gallery must live only in the debug source set (release builds contain neither it nor its manifest). */
class ThemeGalleryDebugOnlyTest {
    private val module = File(".").absoluteFile.let { if (it.name == ".") it.parentFile else it }

    @Test
    fun `gallery sources exist only under src debug`() {
        val debug = File(module, "src/debug/kotlin/com/mycorrhizal/crm/ui/gallery")
        assertTrue("gallery missing from src/debug", File(debug, "ThemeGalleryScreen.kt").exists())
        assertTrue(File(debug, "ThemeGalleryActivity.kt").exists())
        val inMain = File(module, "src/main").walkTopDown().filter { it.isFile }.filter { f ->
            f.name.contains(
                "ThemeGallery"
            ) || (f.extension in setOf("kt", "xml") && f.readText().contains("ThemeGallery"))
        }.toList()
        assertEquals("gallery referenced from src/main: $inMain", emptyList<File>(), inMain)
        assertTrue(
            File(
                module,
                "src/debug/AndroidManifest.xml"
            ).readText().contains("ThemeGalleryActivity")
        )
    }
}
