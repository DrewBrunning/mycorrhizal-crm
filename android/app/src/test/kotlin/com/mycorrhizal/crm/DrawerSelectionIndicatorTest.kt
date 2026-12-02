package com.mycorrhizal.crm

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.mycorrhizal.crm.ui.LocalPendingShareGrantCount
import com.mycorrhizal.crm.ui.LocalServerVersion
import com.mycorrhizal.crm.ui.theme.GeneratedThemes
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import com.mycorrhizal.crm.ui.theme.ThemeColors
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
 * #3118 (web #3100 parity): the selected drawer destination paints the theme's opaque
 * `action.selected` (not M3's `secondaryContainer`) and a 3dp start-edge bar in `primary`,
 * shaped to the item, so selection is not shown by colour alone (WCAG 1.4.1).
 *
 * xxhdpi so the 3dp bar is 9px.
 */
@OptIn(androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h800dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DrawerSelectionIndicatorTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val selectedRoute = "home"
    private val otherRoute = navDestinations.first { it.route != selectedRoute }.route

    private fun drawer(dark: Boolean) {
        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalPendingShareGrantCount provides 0,
                LocalServerVersion provides null
            ) {
                MycorrhizalTheme(darkTheme = dark) {
                    DrawerContent(currentRoute = selectedRoute, onDestinationClick = {})
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    private fun item(route: String): PixelMap =
        composeTestRule.onNodeWithTag("drawer-$route").captureToImage().toPixelMap()

    private fun matches(a: Color, b: Color) = abs(a.red - b.red) <= TOL &&
        abs(a.green - b.green) <= TOL && abs(a.blue - b.blue) <= TOL && a.alpha >= 1f - TOL

    /** Solid fills render exactly; 2/255 tells action.selected from action.hover (9/255 apart). */
    private fun matchesFill(a: Color, b: Color) = abs(a.red - b.red) <= FILL_TOL &&
        abs(a.green - b.green) <= FILL_TOL && abs(a.blue - b.blue) <= FILL_TOL

    /** Run of [color] entering the item from its left edge at the vertical centre. */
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

    /**
     * Fraction of the item's height covered by the [color] bar, sampled down the middle column
     * of the 3dp bar (the outer column is shaved by any corner radius, so it understates a
     * rounded-rect item; the pill's crescent still fails by a wide margin there).
     */
    private fun startBarCoverage(map: PixelMap, color: Color): Float {
        val covered = (0 until map.height).count { y -> matches(map[BAR_MID_COLUMN, y], color) }
        return covered.toFloat() / map.height
    }

    private fun assertSelectedItem(dark: Boolean) {
        val palette = GeneratedThemes.getValue("mycorrhizal")
        val c: ThemeColors = if (dark) palette.dark else palette.light
        drawer(dark)
        composeTestRule.onNodeWithTag("drawer-$selectedRoute").assertIsSelected()
        val map = item(selectedRoute)
        val run = startRun(map, c.primaryMain)
        assertTrue("dark=$dark: start bar $run px, expected 9 +/- 1 (3dp)", run in 8..10)
        // A pill's round end clips the bar to a crescent (43% of the height); the item uses the
        // 10dp control radius so the bar runs nearly the full height.
        val coverage = startBarCoverage(map, c.primaryMain)
        assertTrue(
            "dark=$dark: bar covers ${(coverage * 100).toInt()}% of the item, expected >= 80%",
            coverage >= 0.8f
        )
        // The item's empty end, clear of the icon and label (the pill's 28dp radius ends well
        // before 12dp from the right edge at the vertical centre).
        val fill = map[map.width - 36, map.height / 2]
        assertTrue(
            "dark=$dark: selected item fill $fill, expected action.selected ${c.actionSelected}",
            matchesFill(fill, c.actionSelected)
        )
    }

    @Test
    fun `the selected destination shows action selected and a start bar (light)`() =
        assertSelectedItem(dark = false)

    @Test
    fun `the selected destination shows action selected and a start bar (dark)`() =
        assertSelectedItem(dark = true)

    @Test
    fun `an unselected destination has no bar`() {
        drawer(dark = false)
        composeTestRule.onNodeWithTag("drawer-$otherRoute").assertIsNotSelected()
        val primary = GeneratedThemes.getValue("mycorrhizal").light.primaryMain
        assertEquals(0, startRun(item(otherRoute), primary))
    }

    private companion object {
        const val BAR_MID_COLUMN = 4
        const val TOL = 0.06f
        const val FILL_TOL = 2.5f / 255f
    }
}
