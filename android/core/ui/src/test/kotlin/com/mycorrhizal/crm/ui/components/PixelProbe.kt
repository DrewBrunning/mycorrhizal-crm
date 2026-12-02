package com.mycorrhizal.crm.ui.components

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pixel helpers for the #3107/#3108 rendering tests. A pixel "matches" a colour when each
 * channel is within [TOLERANCE] of it, so anti-aliased edge pixels (partial coverage) are not
 * counted and solid stroke pixels are.
 */
internal object PixelProbe {
    private const val TOLERANCE = 0.06f

    fun matches(actual: Color, expected: Color): Boolean =
        abs(actual.red - expected.red) <= TOLERANCE &&
            abs(actual.green - expected.green) <= TOLERANCE &&
            abs(actual.blue - expected.blue) <= TOLERANCE &&
            actual.alpha >= 1f - TOLERANCE

    /**
     * A solid fill (no anti-aliasing) matches only within 2/255 per channel, tight enough to tell
     * a theme's `action.selected` from its `action.hover` (as little as 9/255 apart).
     */
    fun matchesFill(actual: Color, expected: Color): Boolean =
        abs(actual.red - expected.red) <= FILL_TOLERANCE &&
            abs(actual.green - expected.green) <= FILL_TOLERANCE &&
            abs(actual.blue - expected.blue) <= FILL_TOLERANCE &&
            actual.alpha >= 1f - FILL_TOLERANCE

    private const val FILL_TOLERANCE = 2.5f / 255f

    /**
     * Pixels of [color] in the band around [bounds]: outside [bounds] itself but within [bandPx]
     * of it. The element's own fill is excluded, so a theme whose focus ring equals its primary
     * colour (most of them) cannot satisfy this with a filled button's background.
     */
    fun countInBand(image: ImageBitmap, bounds: Rect, bandPx: Float, color: Color): Int {
        val map = image.toPixelMap()
        val outer = bounds.inflate(bandPx)
        var count = 0
        for (y in outer.top.toInt().coerceAtLeast(
            0
        ) until outer.bottom.roundToInt().coerceAtMost(map.height)) {
            for (x in outer.left.toInt().coerceAtLeast(
                0
            ) until outer.right.roundToInt().coerceAtMost(map.width)) {
                val inside =
                    x >= bounds.left && x < bounds.right && y >= bounds.top && y < bounds.bottom
                if (!inside && matches(map[x, y], color)) count++
            }
        }
        return count
    }

    /**
     * Walking from ([startX], [y]) in direction [step] (+1 right, -1 left) for at most
     * [searchPx] pixels, the length of the first unbroken run of [color]. 0 when none is found.
     */
    fun runLength(map: PixelMap, startX: Int, y: Int, step: Int, searchPx: Int, color: Color): Int {
        var x = startX
        var walked = 0
        while (walked < searchPx && x in 0 until map.width && !matches(map[x, y], color)) {
            x += step
            walked++
        }
        var run = 0
        while (x in 0 until map.width && matches(map[x, y], color)) {
            run++
            x += step
        }
        return run
    }
}
