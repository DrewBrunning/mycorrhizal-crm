package com.mycorrhizal.crm.ui.gallery

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.ui.components.PixelProbe
import com.mycorrhizal.crm.ui.theme.GeneratedThemes
import kotlin.math.roundToInt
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
 *
 * Lives in `src/testDebug` because [ThemeGalleryScreen] itself is debug-only: a copy
 * under `src/test` would be compiled by `testReleaseUnitTest` too, where the screen
 * does not exist. The release-absence guard ([ThemeGalleryDebugOnlyTest]) stays in
 * `src/test` so it runs for both build types.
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

    /**
     * #3108: the gallery's first button ("Filled") shows the theme's `focus.ring` around it on
     * keyboard focus, and not before, under every generated theme and mode.
     */
    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun `keyboard focus rings the first button in the theme's focus ring colour`() {
        lateinit var inputModeManager: InputModeManager
        composeTestRule.setContent {
            inputModeManager = LocalInputModeManager.current
            ThemeGalleryScreen(themeId = themeId, darkTheme = dark)
        }
        val palette = GeneratedThemes.getValue(themeId)
        val ring = (if (dark) palette.dark else palette.light).focusRing
        val button = composeTestRule.onNode(hasClickAction() and hasText("Filled"))
        button.performScrollTo()
        val bandPx = with(composeTestRule.density) { RING_BAND.toPx() }

        fun ringPixels(): Int = PixelProbe.countInBand(
            composeTestRule.onRoot().captureToImage(),
            button.fetchSemanticsNode().boundsInRoot,
            bandPx,
            ring
        )

        assertEquals("$themeId dark=$dark: ring before focus", 0, ringPixels())

        composeTestRule.runOnIdle { inputModeManager.requestInputMode(InputMode.Keyboard) }
        button.requestFocus()
        composeTestRule.waitForIdle()
        val width = button.fetchSemanticsNode().boundsInRoot.width.roundToInt()
        val pixels = ringPixels()
        assertTrue(
            "$themeId dark=$dark: $pixels ring pixels around the ${width}px Filled button",
            pixels >= 2 * width
        )
    }

    companion object {
        /** 2dp outset + up to 3dp ring + 4dp touch-target slack (48dp target, 40dp button) + 1dp. */
        private val RING_BAND = 10.dp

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
