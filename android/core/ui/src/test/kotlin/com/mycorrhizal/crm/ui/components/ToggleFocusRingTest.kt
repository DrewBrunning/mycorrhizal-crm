package com.mycorrhizal.crm.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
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
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.ui.theme.GeneratedThemes
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import kotlin.math.floor
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #4016: Material3's Checkbox, RadioButton and Switch take a 48dp touch target and draw a smaller
 * control in its centre, and the caller's modifier sits outside that target. Their ring must hug
 * the visible control, not the target.
 *
 * xxhdpi so 1dp = 3px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToggleFocusRingTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var inputModeManager: InputModeManager

    /**
     * Distance in dp from each side of the [visible] box (centred on the control) to the ring,
     * walking outwards along the centre line.
     */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun ringGaps(
        visible: DpSize,
        content: @Composable (Modifier) -> Unit
    ): Map<String, Float> {
        composeTestRule.setContent {
            inputModeManager = LocalInputModeManager.current
            MycorrhizalTheme(themeId = THEME) {
                Box(Modifier.background(MaterialTheme.colorScheme.background).padding(24.dp)) {
                    content(Modifier.testTag(TARGET))
                }
            }
        }
        composeTestRule.runOnIdle { inputModeManager.requestInputMode(InputMode.Keyboard) }
        val node = composeTestRule.onNodeWithTag(TARGET)
        node.requestFocus()
        // The control, not only its ring, must stay the focus target.
        node.assertIsFocused()

        val center = node.fetchSemanticsNode().boundsInRoot.center
        val color = GeneratedThemes.getValue(THEME).light.focusRing
        val map = composeTestRule.onRoot().captureToImage().toPixelMap()
        val density = composeTestRule.density.density
        val halfWidth = visible.width.value * density / 2
        val halfHeight = visible.height.value * density / 2
        val cx = floor(center.x).toInt()
        val cy = floor(center.y).toInt()

        fun gap(edge: Float, dx: Int, dy: Int): Float {
            val startX = if (dx == 0) cx else floor(center.x + dx * edge).toInt()
            val startY = if (dy == 0) cy else floor(center.y + dy * edge).toInt()
            for (i in 0..(SEARCH_DP * density).toInt()) {
                val x = startX + dx * i
                val y = startY + dy * i
                if (x !in 0 until map.width || y !in 0 until map.height) break
                if (PixelProbe.matches(map[x, y], color)) return i / density
            }
            return Float.NaN
        }
        return mapOf(
            "left" to gap(halfWidth, -1, 0),
            "right" to gap(halfWidth, 1, 0),
            "top" to gap(halfHeight, 0, -1),
            "bottom" to gap(halfHeight, 0, 1)
        )
    }

    private fun assertHugs(visible: DpSize, content: @Composable (Modifier) -> Unit) {
        val gaps = ringGaps(visible, content)
        assertTrue(
            "ring should be 1..5dp from the visible control, gaps in dp: $gaps",
            gaps.values.all { it in MIN_GAP_DP..MAX_GAP_DP }
        )
    }

    // Unchecked and unselected: a checked control is filled in a colour close to the ring's.
    @Test
    fun `checkbox ring hugs its 24dp box`() = assertHugs(DpSize(24.dp, 24.dp)) {
        Checkbox(
            checked = false,
            onCheckedChange = {},
            modifier = it.focusRing(FocusRingControl.CHECKBOX)
        )
    }

    @Test
    fun `radio button ring hugs its 24dp circle`() = assertHugs(DpSize(24.dp, 24.dp)) {
        RadioButton(
            selected = false,
            onClick = {},
            modifier = it.focusRing(FocusRingControl.RADIO_BUTTON)
        )
    }

    @Test
    fun `switch ring hugs its 52 by 32dp track`() = assertHugs(DpSize(52.dp, 32.dp)) {
        Switch(
            checked = false,
            onCheckedChange = {},
            modifier = it.focusRing(FocusRingControl.SWITCH)
        )
    }

    private companion object {
        const val THEME = "mycorrhizal"
        const val TARGET = "target"
        const val MIN_GAP_DP = 1f
        const val MAX_GAP_DP = 5f
        const val SEARCH_DP = 20
    }
}
