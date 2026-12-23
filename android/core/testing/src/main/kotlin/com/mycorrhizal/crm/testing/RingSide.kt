package com.mycorrhizal.crm.testing

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import org.junit.Assert.assertEquals

enum class RingSide { Left, Top, Right, Bottom }

/**
 * The sides of [bounds] that have a focus ring of [color] just outside them (#3108), sampled at
 * the middle of each edge. A side is missing when a parent clips the ring or nothing draws it,
 * so a screen test can assert all four.
 */
fun focusRingSides(
    image: ImageBitmap,
    bounds: Rect,
    density: Density,
    color: Color
): Set<RingSide> {
    val map = image.toPixelMap()
    val reach = with(density) { 1.dp.toPx().toInt()..5.dp.toPx().toInt() }
    fun ringAt(point: (Int) -> Offset) = reach.any { distance ->
        val p = point(distance)
        val x = p.x.toInt()
        val y = p.y.toInt()
        x in 0 until map.width && y in 0 until map.height && map[x, y].isCloseTo(color)
    }
    return RingSide.entries.filterTo(mutableSetOf()) { side ->
        when (side) {
            RingSide.Left -> ringAt { Offset(bounds.left - it, bounds.center.y) }
            RingSide.Top -> ringAt { Offset(bounds.center.x, bounds.top - it) }
            RingSide.Right -> ringAt { Offset(bounds.right - 1 + it, bounds.center.y) }
            RingSide.Bottom -> ringAt { Offset(bounds.center.x, bounds.bottom - 1 + it) }
        }
    }
}

/**
 * Focuses the clickable node matching [control] as a keyboard would and asserts that a focus ring
 * of [color] shows on all four sides, so no parent clips it. [inputModeManager] is the
 * `LocalInputModeManager` of the window the control is in; a dialog has its own.
 */
@OptIn(ExperimentalComposeUiApi::class)
fun ComposeContentTestRule.assertFocusRingOnAllSides(
    control: SemanticsMatcher,
    inputModeManager: InputModeManager,
    color: Color
) {
    runOnIdle { inputModeManager.requestInputMode(InputMode.Keyboard) }
    val node = onNode(control and hasClickAction())
    node.requestFocus()
    waitForIdle()
    node.assertIsFocused()
    val sides = focusRingSides(
        image = onNode(isRoot() and hasAnyDescendant(control and hasClickAction()))
            .captureToImage(),
        bounds = node.fetchSemanticsNode().boundsInRoot,
        density = density,
        color = color
    )
    assertEquals("ring sides of ${control.description}", RingSide.entries.toSet(), sides)
}

private const val TOLERANCE = 0.06f

private fun Color.isCloseTo(other: Color): Boolean = abs(red - other.red) <= TOLERANCE &&
    abs(green - other.green) <= TOLERANCE &&
    abs(blue - other.blue) <= TOLERANCE
