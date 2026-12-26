package com.mycorrhizal.crm.ui.components

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.IntState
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
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import com.mycorrhizal.crm.ui.theme.LocalFocusRingColor
import com.mycorrhizal.crm.ui.theme.LocalThemeMetrics

private val RING_OUTSET = 2.dp

/** Where [focusRing] draws relative to the element's bounds. */
enum class FocusRingPlacement {
    /** Around the element, 2dp away. The default, for anything with free space around it. */
    Outside,

    /**
     * Within the bounds, for an edge-to-edge row or list item with its own horizontal padding:
     * outside, the screen edge would cut the ring off and the next row could cover it.
     */
    Inside,

    /**
     * Outside at the sides, inside at the top and bottom, for a list or dialog row whose content
     * starts at its edge: a ring inside would cross the text, and one above the first row would
     * be cut off by the scrolling list. Needs a few dp of vertical room in the row.
     */
    Row
}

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
 * the outset plus the ring width; otherwise pick another [FocusRingPlacement].
 * `FocusRingCoverageTest` checks the focus-target order, and that no control lacks a ring.
 *
 * Chain it inline on the call: `FocusRingCoverageTest` scans for `.focusRing(`.
 */
fun Modifier.focusRing(
    shape: Shape = RoundedCornerShape(
        10.dp
    ),
    placement: FocusRingPlacement = FocusRingPlacement.Outside
): Modifier = this.then(FocusRingElement(shape, placement, DpSize.Unspecified))

/**
 * [focusRing] for a Material3 button (#4017): `Button`, `OutlinedButton`, `TextButton`,
 * `FilledTonalButton` and `ElevatedButton` are pills, so their ring is one too. A button given
 * its own `shape =` passes that shape to [focusRing] instead. `FocusRingCoverageTest` requires
 * one or the other on every button.
 */
fun Modifier.buttonFocusRing(): Modifier = focusRing(CircleShape)

/**
 * [focusRing] for a `DropdownMenuItem` (#4018): the item fills the menu's width, so the ring is
 * drawn inside it, with the menu's own 4dp corners. Outside, the menu surface would cut it off.
 */
fun Modifier.menuItemFocusRing(): Modifier =
    focusRing(RoundedCornerShape(4.dp), FocusRingPlacement.Inside)

/**
 * A Material3 toggle whose layout is a 48dp touch target with a smaller control drawn in its
 * centre (#4016). The caller's modifier sits outside that target, so a plain [focusRing] would
 * ring the empty space; pass one of these and the ring hugs the control instead.
 * `FocusRingCoverageTest` requires it on every focusable toggle.
 */
enum class FocusRingControl(internal val visibleSize: DpSize, internal val shape: Shape) {
    /** Material3's 24dp box (20dp drawn plus its 2dp padding). */
    CHECKBOX(DpSize(24.dp, 24.dp), RoundedCornerShape(6.dp)),

    /** Material3's 24dp circle (20dp drawn plus its 2dp padding). */
    RADIO_BUTTON(DpSize(24.dp, 24.dp), CircleShape),

    /** Material3's 52 by 32dp switch track. */
    SWITCH(DpSize(52.dp, 32.dp), CircleShape)
}

/**
 * [focusRing] 2dp outside the visible part of a toggle [control], centred in the element. The
 * focus target and the 48dp touch target are unchanged; only the drawing is smaller.
 */
fun Modifier.focusRing(control: FocusRingControl): Modifier = this.then(
    FocusRingElement(control.shape, FocusRingPlacement.Outside, control.visibleSize)
)

/**
 * [focusRing] around only the top [heightPx] of the element, full width, for a field whose helper
 * or error line is inside the focused element but must stay outside the ring (#4015). 0 (not
 * measured yet) means the whole element.
 */
internal fun Modifier.focusRing(heightPx: IntState): Modifier = this.then(
    FocusRingElement(
        RoundedCornerShape(10.dp),
        FocusRingPlacement.Outside,
        DpSize.Unspecified,
        heightPx
    )
)

private data class FocusRingElement(
    val shape: Shape,
    val placement: FocusRingPlacement,
    val visibleSize: DpSize,
    val topHeightPx: IntState? = null
) : ModifierNodeElement<FocusRingNode>() {
    override fun create() = FocusRingNode(shape, placement, visibleSize, topHeightPx)

    override fun update(node: FocusRingNode) {
        node.shape = shape
        node.placement = placement
        node.visibleSize = visibleSize
        node.topHeightPx = topHeightPx
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "focusRing"
        properties["shape"] = shape
        properties["placement"] = placement
        properties["visibleSize"] = visibleSize
    }
}

private class FocusRingNode(
    var shape: Shape,
    var placement: FocusRingPlacement,
    var visibleSize: DpSize,
    var topHeightPx: IntState?
) : Modifier.Node(),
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
            // A stroke is centred on its path. Outside: inflate by the outset plus half the stroke
            // so the band's inner edge sits exactly RING_OUTSET beyond the element. Inside:
            // shrink by half the stroke so its outer edge is the element's own edge.
            val outside = RING_OUTSET.toPx() + stroke / 2
            val inside = -stroke / 2
            val dx = if (placement == FocusRingPlacement.Inside) inside else outside
            val dy = if (placement == FocusRingPlacement.Outside) outside else inside
            // A toggle control is drawn in the centre of a larger touch target, a field (#4015)
            // at the top of one that also holds its supporting text. Read here so a new field
            // height redraws.
            val topHeight = topHeightPx?.intValue?.takeIf { it > 0 }
            val hugged = when {
                topHeight != null -> Size(size.width, topHeight.toFloat())
                visibleSize.isSpecified -> visibleSize.toSize()
                else -> size
            }
            val ringSize = Size(hugged.width + 2 * dx, hugged.height + 2 * dy)
            val top = if (topHeight != null) 0f else (size.height - hugged.height) / 2
            translate((size.width - hugged.width) / 2 - dx, top - dy) {
                drawOutline(
                    outline = shape.createOutline(ringSize, layoutDirection, this),
                    color = color,
                    style = Stroke(stroke)
                )
            }
        }
    }
}
