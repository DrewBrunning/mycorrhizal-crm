package com.mycorrhizal.crm.feature.contacts

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.mycorrhizal.crm.model.network.ContactSummary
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
 * #3118 (web #3100 parity): a selected contact multi-select row paints the theme's opaque
 * `action.selected` and a 3dp start-edge bar in `primary`, so selection is not shown by colour
 * (or the checkbox) alone. The row keeps its #214 semantics: in select mode it is a checkbox
 * whose toggleable state is the selection.
 *
 * xxhdpi so the 3dp bar is 9px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ContactRowSelectionIndicatorTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val contact = ContactSummary(
        id = 7,
        fn = "Alex Rivera",
        firstname = "Alex",
        lastname = "Rivera",
        primaryEmail = "alex.rivera@example.com",
        primaryPhone = ""
    )

    private fun row(selected: Boolean, dark: Boolean = false): PixelMap {
        composeTestRule.setContent {
            MycorrhizalTheme(darkTheme = dark) {
                Box(Modifier.background(PAGE)) {
                    ContactListItem(
                        contact = contact,
                        onClick = {},
                        selected = selected,
                        selectMode = true,
                        modifier = Modifier.testTag(ROW)
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
        return composeTestRule.onNodeWithTag(ROW).captureToImage().toPixelMap()
    }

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

    private fun colours(dark: Boolean): ThemeColors =
        GeneratedThemes.getValue("mycorrhizal").let { if (dark) it.dark else it.light }

    private fun assertSelectedRow(dark: Boolean) {
        val c = colours(dark)
        val map = row(selected = true, dark = dark)
        composeTestRule.onNodeWithTag(ROW).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On)
        )
        val run = startRun(map, c.primaryMain)
        assertTrue("dark=$dark: start bar $run px, expected 9 +/- 1 (3dp)", run in 8..10)
        // Inside the row's 16dp end padding: nothing is drawn there but the row's fill.
        val fill = map[map.width - 12, map.height / 2]
        assertTrue(
            "dark=$dark: selected row fill $fill, expected action.selected ${c.actionSelected}",
            matchesFill(fill, c.actionSelected)
        )
    }

    @Test
    fun `a selected row shows action selected and a start bar (light)`() =
        assertSelectedRow(dark = false)

    @Test
    fun `a selected row shows action selected and a start bar (dark)`() =
        assertSelectedRow(dark = true)

    @Test
    fun `an unselected row in select mode has no bar and no selected fill`() {
        val c = colours(false)
        val map = row(selected = false)
        composeTestRule.onNodeWithTag(ROW).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off)
        )
        assertEquals(0, startRun(map, c.primaryMain))
        assertTrue(matches(map[map.width - 12, map.height / 2], PAGE))
    }

    private companion object {
        val PAGE = Color(0xFFFF00FF)
        const val ROW = "row"
        const val TOL = 0.06f
        const val FILL_TOL = 2.5f / 255f
    }
}
