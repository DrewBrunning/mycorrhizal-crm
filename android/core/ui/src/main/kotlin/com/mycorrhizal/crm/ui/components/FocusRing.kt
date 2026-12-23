package com.mycorrhizal.crm.ui.components

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.ui.theme.LocalFocusRingColor
import com.mycorrhizal.crm.ui.theme.LocalThemeMetrics

private val RING_OUTSET = 2.dp

/**
 * Keyboard / D-pad focus ring (#3108), web parity for `focus.ring`: M3 only shows
 * focus as a ~1.2:1 state layer. Draws a `focusRingWidth` stroke in
 * [LocalFocusRingColor] just outside the element (a 2dp outset), only while it has
 * focus AND the last input was a key event. The input mode is read at draw time, so
 * a tap (or any return to touch) removes the ring without a focus change. A focused
 * child does not count: a button inside a clickable card rings only the button.
 *
 * Order matters. Chain it BEFORE the modifier that makes the element focusable
 * (`clickable`, `combinedClickable`, `selectable`, `toggleable`, `focusable`): a focus
 * observer only sees focus targets that follow it, so `clickable {}.focusRing()` never
 * draws. Chain it before the element's own `clip` too, which would cut the ring off:
 * `Modifier.focusRing(shape).clip(shape).clickable {}`. A clipping parent needs room for
 * the outset plus the ring width. `FocusRingCoverageTest` checks the focus-target order.
 *
 * Chain it inline on the call: `FocusRingCoverageTest` scans for `.focusRing(`.
 */
fun Modifier.focusRing(
    shape: Shape = RoundedCornerShape(
        10.dp
    )
): Modifier = this.then(FocusRingElement(shape))

private data class FocusRingElement(val shape: Shape) : ModifierNodeElement<FocusRingNode>() {
    override fun create() = FocusRingNode(shape)

    override fun update(node: FocusRingNode) {
        node.shape = shape
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "focusRing"
        properties["shape"] = shape
    }
}

private class FocusRingNode(var shape: Shape) :
    Modifier.Node(),
    FocusEventModifierNode,
    DrawModifierNode,
    CompositionLocalConsumerModifierNode {
    private var focused = false

    override fun onFocusEvent(focusState: FocusState) {
        if (focused != focusState.isFocused) {
            focused = focusState.isFocused
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (focused && currentValueOf(LocalInputModeManager).inputMode == InputMode.Keyboard) {
            val stroke = currentValueOf(LocalThemeMetrics).focusRingWidth.toPx()
            val color = currentValueOf(LocalFocusRingColor)
            // A stroke is centred on its path: inflate by the outset plus half the stroke so
            // the band's inner edge sits exactly RING_OUTSET beyond the element.
            val inflate = RING_OUTSET.toPx() + stroke / 2
            val ringSize = Size(size.width + 2 * inflate, size.height + 2 * inflate)
            translate(-inflate, -inflate) {
                drawOutline(
                    outline = shape.createOutline(ringSize, layoutDirection, this),
                    color = color,
                    style = Stroke(stroke)
                )
            }
        }
    }
}
