package com.mycorrhizal.crm.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.ui.theme.GeneratedThemes
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import kotlin.math.floor
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #4018: menu items, chips, segmented buttons and the brand FAB keep keyboard focus and show
 * the ring, in the control's shape.
 *
 * xxhdpi so 1dp = 3px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MaterialControlFocusRingTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var inputModeManager: InputModeManager

    private val color = GeneratedThemes.getValue(THEME).light.focusRing

    /** Sets [content], moves keyboard focus to its tagged node and returns that node. */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun focus(content: @Composable (Modifier) -> Unit) = run {
        composeTestRule.setContent {
            inputModeManager = LocalInputModeManager.current
            MycorrhizalTheme(themeId = THEME) {
                Box(Modifier.background(MaterialTheme.colorScheme.background).padding(24.dp)) {
                    content(Modifier.testTag(TARGET))
                }
            }
        }
        composeTestRule.runOnIdle { inputModeManager.requestInputMode(InputMode.Keyboard) }
        composeTestRule.onNodeWithTag(TARGET).also {
            it.requestFocus()
            it.assertIsFocused()
        }.fetchSemanticsNode()
    }

    private fun pixels() = composeTestRule.onRoot().captureToImage().toPixelMap()

    /** Ring-coloured pixels within [inset] dp inside each side edge of the focused node. */
    private fun assertRing(inside: Boolean, content: @Composable (Modifier) -> Unit) {
        val bounds = focus(content).boundsInRoot
        val map = pixels()
        val band = (BAND_DP * composeTestRule.density.density).toInt()
        val y = bounds.center.y.toInt()
        val start = bounds.left.toInt()
        val xs = if (inside) start until start + band else start - band until start
        assertTrue(
            "no focus ring ${if (inside) "inside" else "outside"} the start edge",
            xs.any { PixelProbe.matches(map[it, y], color) }
        )
    }

    @Test
    fun `menu item ring is drawn inside the item`() = assertRing(inside = true) {
        DropdownMenuItem(
            text = { Text("Delete") },
            onClick = {},
            modifier = it.width(200.dp).menuItemFocusRing()
        )
    }

    @Test
    fun `input chip shows the ring`() = assertRing(inside = false) {
        InputChip(
            selected = false,
            onClick = {},
            label = { Text("Friends") },
            modifier = it.focusRing()
        )
    }

    @Test
    fun `suggestion chip shows the ring`() = assertRing(inside = false) {
        SuggestionChip(onClick = {}, label = { Text("Friends") }, modifier = it.focusRing())
    }

    @Test
    fun `segmented button ring is drawn inside the segment`() = assertRing(inside = true) {
        SingleChoiceSegmentedButtonRow {
            val shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2)
            SegmentedButton(
                selected = false,
                onClick = {},
                shape = shape,
                modifier = it.focusRing(shape, FocusRingPlacement.Inside)
            ) { Text("Password") }
            SegmentedButton(
                selected = true,
                onClick = {},
                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2)
            ) { Text("Token") }
        }
    }

    @Test
    fun `brand fab ring is a circle`() {
        val bounds = focus { BrandFab(onClick = {}, modifier = it) { Text("+") } }.boundsInRoot
        val map = pixels()
        val density = composeTestRule.density.density
        val radius = bounds.width / 2

        // Distance in whole dp from the FAB's edge to the ring, walking out along (dx, dy).
        fun gap(dx: Float, dy: Float) = (1..SEARCH_PX).firstOrNull { i ->
            val x = floor(bounds.center.x + dx * (radius + i)).toInt()
            val y = floor(bounds.center.y + dy * (radius + i)).toInt()
            PixelProbe.matches(map[x, y], color)
        }?.let { floor(it / density + HALF).toInt() }

        val diagonal = -1f / sqrt(2f)
        val top = gap(0f, -1f)
        assertTrue("no focus ring above the FAB", top != null)
        assertEquals("the ring should follow the circle", top, gap(diagonal, diagonal))
    }

    private companion object {
        const val THEME = "mycorrhizal"
        const val TARGET = "target"
        const val BAND_DP = 8
        const val SEARCH_PX = 45
        const val HALF = 0.5f
    }
}
