package com.mycorrhizal.crm.testing

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.abs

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

private const val TOLERANCE = 0.06f

private fun Color.isCloseTo(other: Color): Boolean = abs(red - other.red) <= TOLERANCE &&
    abs(green - other.green) <= TOLERANCE &&
    abs(blue - other.blue) <= TOLERANCE
