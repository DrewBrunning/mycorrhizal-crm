package com.mycorrhizal.crm.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.ui.theme.GeneratedThemes
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import com.mycorrhizal.crm.ui.theme.ThemeColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #3118 (web #3100 parity): a selected row paints the theme's opaque `action.selected` colour
 * and a 3dp inline-start bar in `primary`, so selection is not shown by colour alone
 * (WCAG 1.4.1). [selectionIndicator] is the shared modifier the drawer items, the contact
 * multi-select rows, picker rows and the theme picker's options use. It is visual only: each
 * call site keeps its own selection semantics.
 *
 * xxhdpi so 1dp = 3px and the 3dp bar is 9px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SelectionIndicatorTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun colours(themeId: String, dark: Boolean): ThemeColors =
        GeneratedThemes.getValue(themeId).let { if (dark) it.dark else it.light }

    private fun row(
        selected: Boolean,
        themeId: String = "mycorrhizal",
        dark: Boolean = false,
        direction: LayoutDirection = LayoutDirection.Ltr,
        shape: Shape = RectangleShape
    ): PixelMap {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                MycorrhizalTheme(themeId = themeId, darkTheme = dark) {
                    Box(Modifier.background(PAGE).padding(16.dp)) {
                        Box(
                            Modifier
                                .size(240.dp, 56.dp)
                                .testTag(ROW)
                                .selectionIndicator(selected = selected, shape = shape)
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        return composeTestRule.onNodeWithTag(ROW).captureToImage().toPixelMap()
    }

    private val barPx = 9

    /** Run of [color] from the left (step 1) or right (step -1) edge at the vertical centre. */
    private fun edgeRun(map: PixelMap, step: Int, color: Color): Int = PixelProbe.runLength(
        map,
        startX = if (step > 0) 0 else map.width - 1,
        y = map.height / 2,
        step = step,
        searchPx = 1,
        color = color
    )

    private fun assertBar(label: String, run: Int) = assertTrue(
        "$label: start bar is $run px, expected $barPx +/- 1 (3dp)",
        run in (barPx - 1)..(barPx + 1)
    )

    private fun assertSelected(themeId: String, dark: Boolean) {
        val c = colours(themeId, dark)
        assertNotEquals("harness: primary differs from selected", c.primaryMain, c.actionSelected)
        val map = row(selected = true, themeId = themeId, dark = dark)
        assertBar("$themeId dark=$dark", edgeRun(map, 1, c.primaryMain))
        val mid = map[map.width / 2, map.height / 2]
        assertTrue(
            "$themeId dark=$dark: row fill is $mid, expected action.selected ${c.actionSelected}",
            PixelProbe.matchesFill(mid, c.actionSelected)
        )
    }

    @Test
    fun `a selected row has the selected fill and a 3dp primary start bar (light)`() =
        assertSelected("mycorrhizal", dark = false)

    @Test
    fun `a selected row has the selected fill and a 3dp primary start bar (dark)`() =
        assertSelected("mycorrhizal", dark = true)

    @Test
    fun `the selected fill and bar follow the theme`() = assertSelected(
        "professional",
        dark = false
    )

    @Test
    fun `an unselected row draws nothing`() {
        val c = colours("mycorrhizal", false)
        val map = row(selected = false)
        assertEquals("no bar", 0, edgeRun(map, 1, c.primaryMain))
        assertTrue(
            "page shows through",
            PixelProbe.matches(map[map.width / 2, map.height / 2], PAGE)
        )
    }

    @Test
    fun `the bar sits on the inline start, the right edge in RTL`() {
        val c = colours("mycorrhizal", false)
        val map = row(selected = true, direction = LayoutDirection.Rtl)
        assertBar("RTL right edge", edgeRun(map, -1, c.primaryMain))
        assertEquals("nothing on the left edge in RTL", 0, edgeRun(map, 1, c.primaryMain))
    }

    @Test
    fun `the fill and bar are clipped to the item's shape`() {
        // NavigationDrawerItem is a pill: the bar is shaped to it, not a square tab.
        val c = colours("mycorrhizal", false)
        val map = row(selected = true, shape = RoundedCornerShape(28.dp))
        assertBar("pill centre-left", edgeRun(map, 1, c.primaryMain))
        assertTrue(
            "the pill's top-left corner pixel is outside the shape, got ${map[1, 1]}",
            PixelProbe.matches(map[1, 1], PAGE)
        )
        val corner = map[map.width - 2, 1]
        assertTrue(
            "top-right corner outside the shape, got $corner",
            PixelProbe.matches(corner, PAGE)
        )
    }

    private companion object {
        val PAGE = Color(0xFFFF00FF)
        const val ROW = "row"
    }
}
