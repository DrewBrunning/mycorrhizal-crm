package com.mycorrhizal.crm.feature.settings

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.ui.theme.GeneratedThemes
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #3118 (web #3100 parity): the theme picker's active option is a selected row. It exposes
 * `Selected = true` to TalkBack and paints the theme's opaque `action.selected` with a 3dp
 * start-edge bar in `primary`; the other options are not selected and have no bar.
 *
 * xxhdpi so the 3dp bar is 9px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThemePickerSelectionTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val active = "cornflower"
    private val other = "mycorrhizal"

    private fun openPicker(dark: Boolean) {
        composeTestRule.setContent {
            MycorrhizalTheme(themeId = active, darkTheme = dark) {
                ThemePicker(themeId = active, onSelect = {})
            }
        }
        composeTestRule.onNodeWithTag(THEME_PICKER_TAG).performClick()
        composeTestRule.waitForIdle()
    }

    private fun option(id: String): PixelMap =
        composeTestRule.onNodeWithTag(themeOptionTag(id)).captureToImage().toPixelMap()

    private fun matches(a: Color, b: Color) = abs(a.red - b.red) <= TOL &&
        abs(a.green - b.green) <= TOL && abs(a.blue - b.blue) <= TOL && a.alpha >= 1f - TOL

    /** Solid fills render exactly; 2/255 tells action.selected from action.hover (9/255 apart). */
    private fun matchesFill(a: Color, b: Color) = abs(a.red - b.red) <= FILL_TOL &&
        abs(a.green - b.green) <= FILL_TOL && abs(a.blue - b.blue) <= FILL_TOL

    private fun startRun(map: PixelMap, color: Color): Int {
        val y = map.height / 2
        var x = 0
        while (x < 3 && !matches(map[x, y], color)) x++
        var run = 0
        while (x < map.width && matches(map[x, y], color)) {
            run++
            x++
        }
        return run
    }

    @Test
    fun `every option shows its theme description under the name`() {
        openPicker(dark = false)
        composeTestRule.onNodeWithTag(themeOptionTag(active))
            .assertTextContains("Cornflower")
            .assertTextContains("Crisp blue on cool white.")
        composeTestRule.onNodeWithTag(themeOptionTag("deuteranopia"))
            .assertTextContains("Indigo Milkcap")
            .assertTextContains("Red-green safe, for deuteranopia and deuteranomaly.")
    }

    private fun assertActiveOption(dark: Boolean) {
        val palette = GeneratedThemes.getValue(active)
        val c = if (dark) palette.dark else palette.light
        openPicker(dark)
        composeTestRule.onNodeWithTag(themeOptionTag(active)).assertIsSelected()
        val map = option(active)
        val run = startRun(map, c.primaryMain)
        assertTrue("dark=$dark: start bar $run px, expected 9 +/- 1 (3dp)", run in 8..10)
        // The option's end padding (12dp), past the swatches and the label.
        val fill = map[map.width - 6, map.height / 2]
        assertTrue(
            "dark=$dark: active option fill $fill, expected action.selected ${c.actionSelected}",
            matchesFill(fill, c.actionSelected)
        )
    }

    @Test
    fun `the active theme option is selected with a start bar (light)`() =
        assertActiveOption(dark = false)

    @Test
    fun `the active theme option is selected with a start bar (dark)`() =
        assertActiveOption(dark = true)

    @Test
    fun `other options are not selected and have no bar`() {
        openPicker(dark = false)
        composeTestRule.onNodeWithTag(themeOptionTag(other)).assertIsNotSelected()
        val primary = GeneratedThemes.getValue(active).light.primaryMain
        assertEquals(0, startRun(option(other), primary))
    }

    private companion object {
        const val TOL = 0.06f
        const val FILL_TOL = 2.5f / 255f
    }

    // Issue #4601.
    @Test
    fun `the theme picker anchor is at least 48dp tall`() {
        composeTestRule.setContent {
            MycorrhizalTheme { ThemePicker(themeId = active, onSelect = {}) }
        }
        composeTestRule.onNodeWithTag(THEME_PICKER_TAG).assertHeightIsAtLeast(48.dp)
    }
}
