package com.mycorrhizal.crm.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.ui.theme.GeneratedThemes
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import kotlin.math.roundToInt
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #3107: [ThemedOutlinedTextField] draws its outline at the theme's `borderWidth` unfocused and
 * `focusRingWidth` focused, so the high-contrast tier's 2dp/3dp reach every text field (web
 * parity, #3045). Measured as the run of outline-coloured pixels across the field's left edge.
 *
 * xxhdpi so 1dp = 3px: 1dp/2dp/3dp are 3/6/9px, distinct beyond anti-aliasing slack.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThemedOutlinedTextFieldTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setField(themeId: String) {
        composeTestRule.setContent {
            MycorrhizalTheme(themeId = themeId) {
                Box(Modifier.background(MaterialTheme.colorScheme.background).padding(24.dp)) {
                    ThemedOutlinedTextField(
                        value = "",
                        onValueChange = {},
                        label = { Text("Name") },
                        modifier = Modifier.width(240.dp)
                    )
                }
            }
        }
    }

    /** The outline's thickness at the field's left edge, vertical centre. */
    private fun leftEdgeRun(color: Color): Int {
        val bounds = composeTestRule.onNode(hasSetTextAction()).fetchSemanticsNode().boundsInRoot
        val map = composeTestRule.onRoot().captureToImage().toPixelMap()
        val searchPx = with(composeTestRule.density) { 4.dp.toPx() }.roundToInt()
        return PixelProbe.runLength(
            map,
            startX = bounds.left.toInt(),
            y = bounds.center.y.roundToInt(),
            step = 1,
            searchPx = searchPx,
            color = color
        )
    }

    private fun assertRun(label: String, run: Int, widthDp: Int) {
        val expected = with(composeTestRule.density) { widthDp.dp.toPx() }.roundToInt()
        assertTrue(
            "$label outline is $run px, expected $expected +/- 1 (${widthDp}dp)",
            run in (expected - 1)..(expected + 1)
        )
    }

    private fun assertUnfocused(themeId: String) {
        setField(themeId)
        val palette = GeneratedThemes.getValue(themeId)
        assertRun(
            "$themeId unfocused",
            leftEdgeRun(palette.light.borderStrong),
            palette.borderWidth
        )
    }

    private fun assertFocused(themeId: String) {
        setField(themeId)
        composeTestRule.onNode(hasSetTextAction()).requestFocus()
        composeTestRule.waitForIdle()
        val palette = GeneratedThemes.getValue(themeId)
        assertRun(
            "$themeId focused",
            leftEdgeRun(palette.light.primaryMain),
            palette.focusRingWidth
        )
    }

    @Test
    fun `high-contrast unfocused outline is 2dp`() = assertUnfocused("high-contrast")

    @Test
    fun `mycorrhizal unfocused outline stays 1dp`() = assertUnfocused("mycorrhizal")

    @Test
    fun `high-contrast focused outline is 3dp`() = assertFocused("high-contrast")

    @Test
    fun `mycorrhizal focused outline stays 2dp`() = assertFocused("mycorrhizal")
}
