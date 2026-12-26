package com.mycorrhizal.crm.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #4017: Material3 buttons are pills, so their ring must be one too. A rounded rectangle with a
 * small radius stands further from the button at its corners than along its edges.
 *
 * xxhdpi so 1dp = 3px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ButtonFocusRingTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var inputModeManager: InputModeManager

    /**
     * The gap in dp from the 40dp pill to the ring, at the middle of its top edge and at 45
     * degrees on its rounded start end.
     */
    @OptIn(ExperimentalComposeUiApi::class)
    private fun assertPillRing(content: @Composable (Modifier) -> Unit) {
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
        node.assertIsFocused()

        val bounds = node.fetchSemanticsNode().boundsInRoot
        val color = GeneratedThemes.getValue(THEME).light.focusRing
        val map = composeTestRule.onRoot().captureToImage().toPixelMap()
        val density = composeTestRule.density.density
        val radius = PILL_RADIUS_DP * density

        // Walks from the pill's edge, [radius] from (x, y) along (dx, dy), to the ring.
        fun gap(x: Float, y: Float, dx: Float, dy: Float): Float {
            for (i in 1..(SEARCH_DP * density).toInt()) {
                val px = floor(x + dx * (radius + i)).toInt()
                val py = floor(y + dy * (radius + i)).toInt()
                if (PixelProbe.matches(map[px, py], color)) return i / density
            }
            return Float.NaN
        }
        val diagonal = -1f / sqrt(2f)
        val top = gap(bounds.center.x, bounds.center.y, 0f, -1f)
        val corner = gap(bounds.left + radius, bounds.center.y, diagonal, diagonal)
        assertTrue(
            "corner gap should not exceed the top gap: top=${top}dp corner=${corner}dp",
            corner >= MIN_GAP_DP && corner <= top
        )
    }

    @Test
    fun `button ring is a pill`() = assertPillRing {
        Button(onClick = {}, modifier = it.buttonFocusRing()) { Text(LABEL) }
    }

    @Test
    fun `outlined button ring is a pill`() = assertPillRing {
        OutlinedButton(onClick = {}, modifier = it.buttonFocusRing()) { Text(LABEL) }
    }

    @Test
    fun `text button ring is a pill`() = assertPillRing {
        TextButton(onClick = {}, modifier = it.buttonFocusRing()) { Text(LABEL) }
    }

    @Test
    fun `filled tonal button ring is a pill`() = assertPillRing {
        FilledTonalButton(onClick = {}, modifier = it.buttonFocusRing()) { Text(LABEL) }
    }

    private companion object {
        const val THEME = "mycorrhizal"
        const val TARGET = "target"
        const val LABEL = "Save changes"
        const val PILL_RADIUS_DP = 20
        const val MIN_GAP_DP = 1f
        const val SEARCH_DP = 20
    }
}
