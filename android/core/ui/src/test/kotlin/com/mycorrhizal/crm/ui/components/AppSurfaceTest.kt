package com.mycorrhizal.crm.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.ui.theme.GeneratedThemes
import com.mycorrhizal.crm.ui.theme.LocalWarningColors
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import com.mycorrhizal.crm.ui.theme.ThemeColors
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #3109 (web #3047 parity): cards and in-page panels are outlined, not filled-and-shadowed.
 * [AppCard] is an outlined card on `surfaceContainerLow` with a 20dp corner and an
 * `outlineVariant` border at the theme's `borderWidth` (2dp in the high-contrast tier, #3107);
 * [AppSurface] is a 10dp bounded block, `surfaceContainer` (Panel) or `surfaceContainerLowest`
 * (Inset), with the same border and 12dp inner padding.
 *
 * Pixels are read over a magenta page so no theme colour can be mistaken for "outside".
 * xxhdpi so 1dp = 3px: 1dp and 2dp borders are 3px apart, and a 10dp corner (arc 2.9dp in
 * along the diagonal) is distinguishable from a 20dp one (5.9dp).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppSurfaceTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var inputModeManager: InputModeManager

    private fun light(themeId: String): ThemeColors = GeneratedThemes.getValue(themeId).light

    private fun show(themeId: String, content: @androidx.compose.runtime.Composable () -> Unit) {
        composeTestRule.setContent {
            inputModeManager = LocalInputModeManager.current
            MycorrhizalTheme(themeId = themeId) {
                Box(Modifier.background(PAGE).padding(24.dp)) { content() }
            }
        }
        composeTestRule.waitForIdle()
    }

    private fun bounds(tag: String): Rect =
        composeTestRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    private fun rootMap(): PixelMap = composeTestRule.onRoot().captureToImage().toPixelMap()

    private fun px(dp: Dp): Int = with(composeTestRule.density) { dp.toPx() }.roundToInt()

    /** The run of [color] entering the element from its left edge, at its vertical centre. */
    private fun leftEdgeRun(map: PixelMap, b: Rect, color: Color): Int = PixelProbe.runLength(
        map,
        startX = b.left.toInt(),
        y = b.center.y.roundToInt(),
        step = 1,
        searchPx = px(1.dp),
        color = color
    )

    private fun assertRun(label: String, run: Int, expectedDp: Dp) {
        val expected = px(expectedDp)
        assertTrue(
            "$label: run is $run px, expected $expected +/- 1 ($expectedDp)",
            run in (expected - 1)..(expected + 1)
        )
    }

    /** The pixel [dp] in from the element's top-left corner along the diagonal. */
    private fun diagonal(map: PixelMap, b: Rect, dp: Dp): Color =
        map[b.left.roundToInt() + px(dp), b.top.roundToInt() + px(dp)]

    private fun centre(map: PixelMap, b: Rect): Color =
        map[b.center.x.roundToInt(), b.center.y.roundToInt()]

    // --- AppCard ------------------------------------------------------------------------------

    private fun showCard(themeId: String) = show(themeId) {
        AppCard(modifier = Modifier.size(200.dp, 120.dp).testTag(CARD)) {}
    }

    private fun assertCardBorder(themeId: String) {
        val c = light(themeId)
        assertNotEquals("harness: border differs from fill", c.borderSubtle, c.surfaceDefault)
        showCard(themeId)
        val map = rootMap()
        val b = bounds(CARD)
        assertRun(
            "$themeId AppCard outlineVariant border",
            leftEdgeRun(map, b, c.borderSubtle),
            GeneratedThemes.getValue(themeId).borderWidth.dp
        )
    }

    @Test
    fun `AppCard draws a 1dp outlineVariant border under the default theme`() =
        assertCardBorder("mycorrhizal")

    @Test
    fun `AppCard border follows borderWidth, 2dp under high contrast`() =
        assertCardBorder("high-contrast")

    @Test
    fun `AppCard fills with surfaceContainerLow`() {
        showCard("mycorrhizal")
        val got = centre(rootMap(), bounds(CARD))
        assertTrue(
            "AppCard centre is $got, expected surfaceContainerLow ${light(
                "mycorrhizal"
            ).surfaceDefault}",
            PixelProbe.matchesFill(got, light("mycorrhizal").surfaceDefault)
        )
    }

    @Test
    fun `AppCard has a 20dp corner`() {
        showCard("mycorrhizal")
        val map = rootMap()
        val b = bounds(CARD)
        // A 20dp arc crosses the diagonal 5.9dp in; a 10dp arc 2.9dp in.
        assertTrue(
            "4dp in along the diagonal must still be outside a 20dp corner (page shows through)",
            PixelProbe.matches(diagonal(map, b, 4.dp), PAGE)
        )
        assertFalse(
            "8dp in along the diagonal must be inside the card",
            PixelProbe.matches(diagonal(map, b, 8.dp), PAGE)
        )
    }

    @Test
    fun `AppCard keeps a caller's accent border and container at the theme border width`() {
        // DashboardScreen's overdue/today cards and the tinted cards elsewhere pass their own
        // colours; the width still comes from the theme.
        val themeId = "high-contrast"
        var accent = Color.Unspecified
        var fill = Color.Unspecified
        show(themeId) {
            accent = LocalWarningColors.current.foreground
            fill = MaterialTheme.colorScheme.tertiaryContainer
            AppCard(
                modifier = Modifier.size(200.dp, 120.dp).testTag(CARD),
                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                borderColor = LocalWarningColors.current.foreground
            ) {}
        }
        val map = rootMap()
        val b = bounds(CARD)
        assertRun("accent border", leftEdgeRun(map, b, accent), 2.dp)
        assertTrue("caller's container colour", PixelProbe.matchesFill(centre(map, b), fill))
    }

    @Test
    fun `clickable AppCard is clickable and draws the focus ring under keyboard focus`() {
        // FocusRingCoverageTest's scan matches `Card(` but not `AppCard(`, so after the #3109
        // replacement the ring must come from AppCard itself.
        var clicks = 0
        show("mycorrhizal") {
            AppCard(
                onClick = { clicks++ },
                modifier = Modifier.size(200.dp, 120.dp).testTag(CARD)
            ) {}
        }
        val card = composeTestRule.onNodeWithTag(CARD)
        card.assert(hasClickAction()).performClick()
        composeTestRule.runOnIdle { assertEquals(1, clicks) }

        @OptIn(ExperimentalComposeUiApi::class)
        composeTestRule.runOnIdle { inputModeManager.requestInputMode(InputMode.Keyboard) }
        card.requestFocus()
        composeTestRule.waitForIdle()
        val b = bounds(CARD)
        val image = composeTestRule.onRoot().captureToImage()
        val ring = light("mycorrhizal").focusRing
        val band = with(composeTestRule.density) { 10.dp.toPx() }
        val pixels = PixelProbe.countInBand(image, b, band, ring)
        assertTrue(
            "expected focus-ring pixels around the ${b.width}px card, found $pixels",
            pixels >= 2 * b.width.roundToInt()
        )
    }

    // --- AppSurface ---------------------------------------------------------------------------

    private fun showSurface(themeId: String, variant: SurfaceVariant) = show(themeId) {
        AppSurface(modifier = Modifier.size(200.dp, 120.dp).testTag(SURFACE), variant = variant) {
            Box(Modifier.fillMaxSize().testTag(CHILD))
        }
    }

    @Test
    fun `AppSurface Inset fills with surfaceContainerLowest`() {
        val c = light("mycorrhizal")
        assertNotEquals("harness: sunken differs from raised", c.surfaceSunken, c.surfaceRaised)
        showSurface("mycorrhizal", SurfaceVariant.Inset)
        val got = centre(rootMap(), bounds(SURFACE))
        assertTrue(
            "Inset centre is $got, expected surface.sunken ${c.surfaceSunken}",
            PixelProbe.matchesFill(got, c.surfaceSunken)
        )
    }

    @Test
    fun `AppSurface Panel is the default and fills with surfaceContainer`() {
        val c = light("mycorrhizal")
        show("mycorrhizal") {
            AppSurface(modifier = Modifier.size(200.dp, 120.dp).testTag(SURFACE)) {}
        }
        val got = centre(rootMap(), bounds(SURFACE))
        assertTrue(
            "Panel centre is $got, expected surface.raised ${c.surfaceRaised}",
            PixelProbe.matchesFill(got, c.surfaceRaised)
        )
    }

    @Test
    fun `AppSurface has a 10dp corner and a borderWidth outlineVariant border`() {
        val themeId = "high-contrast"
        val c = light(themeId)
        showSurface(themeId, SurfaceVariant.Inset)
        val map = rootMap()
        val b = bounds(SURFACE)
        assertRun("AppSurface border", leftEdgeRun(map, b, c.borderSubtle), 2.dp)
        assertTrue(
            "1.5dp in along the diagonal is outside a 10dp corner",
            PixelProbe.matches(diagonal(map, b, 1.5.dp), PAGE)
        )
        assertFalse(
            "4.5dp in along the diagonal is inside a 10dp corner (a 20dp one would not be)",
            PixelProbe.matches(diagonal(map, b, 4.5.dp), PAGE)
        )
    }

    @Test
    fun `AppSurface pads its content by 12dp`() {
        showSurface("mycorrhizal", SurfaceVariant.Panel)
        val outer = bounds(SURFACE)
        val inner = bounds(CHILD)
        val pad = px(12.dp).toFloat()
        listOf(
            "left" to inner.left - outer.left,
            "top" to inner.top - outer.top,
            "right" to outer.right - inner.right,
            "bottom" to outer.bottom - inner.bottom
        ).forEach { (side, inset) ->
            assertEquals("$side inset", pad, inset, 1f)
        }
    }

    private companion object {
        val PAGE = Color(0xFFFF00FF)
        const val CARD = "card"
        const val SURFACE = "surface"
        const val CHILD = "child"
    }
}
