package com.mycorrhizal.crm.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.ui.theme.GeneratedThemes
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #4015: the keyboard focus ring of a [LabelledDropdown] sits 2dp outside the outlined field
 * only, not around the helper or error line under it.
 *
 * xxhdpi so 1dp = 3px: the 2dp outset plus the 2dp stroke reach 12px past the field.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LabelledDropdownFocusRingTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var inputModeManager: InputModeManager

    private var helper by mutableStateOf<String?>(null)
    private var error by mutableStateOf<String?>(null)

    @OptIn(ExperimentalComposeUiApi::class)
    private fun focusDropdown() {
        composeTestRule.setContent {
            inputModeManager = LocalInputModeManager.current
            MycorrhizalTheme(themeId = THEME) {
                Box(Modifier.background(MaterialTheme.colorScheme.background).padding(24.dp)) {
                    LabelledDropdown(
                        label = "Month",
                        valueText = "May",
                        options = listOf(DropdownOption(5, "May")),
                        onSelect = {},
                        modifier = Modifier.testTag(FIELD),
                        helperText = helper,
                        errorText = error
                    )
                }
            }
        }
        composeTestRule.runOnIdle { inputModeManager.requestInputMode(InputMode.Keyboard) }
        composeTestRule.onNodeWithTag(FIELD).requestFocus()
        composeTestRule.waitForIdle()
    }

    /** The bounding box of every focus-ring-coloured pixel. */
    private fun ringBounds(): Rect {
        val color = GeneratedThemes.getValue(THEME).light.focusRing
        val map = composeTestRule.onRoot().captureToImage().toPixelMap()
        val xs = mutableListOf<Int>()
        val ys = mutableListOf<Int>()
        for (y in 0 until map.height) {
            for (x in 0 until map.width) {
                if (PixelProbe.matches(map[x, y], color)) {
                    xs += x
                    ys += y
                }
            }
        }
        return Rect(
            xs.min().toFloat(),
            ys.min().toFloat(),
            xs.max() + 1f,
            ys.max() + 1f
        )
    }

    private fun assertRingHugsField() {
        val node = composeTestRule.onNodeWithTag(FIELD).fetchSemanticsNode().boundsInRoot
        val ring = ringBounds()
        val (fieldHeight, reach) = with(composeTestRule.density) {
            OutlinedTextFieldDefaults.MinHeight.toPx() to RING_REACH.toPx()
        }
        assertEquals("left", node.left - reach, ring.left, SLACK_PX)
        assertEquals("right", node.right + reach, ring.right, SLACK_PX)
        assertEquals("top", node.top - reach, ring.top, SLACK_PX)
        assertEquals("bottom", node.top + fieldHeight + reach, ring.bottom, SLACK_PX)
    }

    @Test
    fun `ring hugs a field with nothing under it`() {
        focusDropdown()
        assertRingHugsField()
    }

    @Test
    fun `ring excludes the helper text`() {
        helper = "Some helper text"
        focusDropdown()
        assertRingHugsField()
    }

    @Test
    fun `ring excludes the error message`() {
        error = "Bad value"
        focusDropdown()
        assertRingHugsField()
    }

    @Test
    fun `ring stays on the field when an error appears while it has focus`() {
        focusDropdown()
        composeTestRule.runOnIdle { error = "Bad value" }
        composeTestRule.waitForIdle()
        assertRingHugsField()
    }

    private companion object {
        const val FIELD = "field"
        const val THEME = "mycorrhizal"
        const val SLACK_PX = 1f
        val RING_REACH = 4.dp
    }
}
