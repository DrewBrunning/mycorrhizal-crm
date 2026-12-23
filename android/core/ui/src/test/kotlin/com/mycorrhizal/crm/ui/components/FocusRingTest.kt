package com.mycorrhizal.crm.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.ui.theme.GeneratedThemes
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #3108: a keyboard/D-pad focused control shows a ring in the theme's `focus.ring` colour,
 * `focusRingWidth` wide (#3107), outside the control. Compose M3 alone only shows a 10% state
 * layer (~1.2:1), which hardware-keyboard and switch-access users cannot see.
 *
 * xxhdpi so 1dp = 3px: widths 2dp and 3dp land 3px apart, beyond any anti-aliasing slack.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FocusRingTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var inputModeManager: InputModeManager

    private fun ringColor(themeId: String): Color = GeneratedThemes.getValue(
        themeId
    ).light.focusRing

    private fun setButton(themeId: String) {
        composeTestRule.setContent {
            inputModeManager = LocalInputModeManager.current
            MycorrhizalTheme(themeId = themeId) {
                Box(Modifier.background(MaterialTheme.colorScheme.background).padding(24.dp)) {
                    Button(onClick = {}, modifier = Modifier.focusRing()) { Text("Save") }
                }
            }
        }
    }

    private fun button(): SemanticsNodeInteraction =
        composeTestRule.onNode(hasClickAction() and hasText("Save"))

    @OptIn(ExperimentalComposeUiApi::class)
    private fun keyboardFocus() {
        composeTestRule.runOnIdle { inputModeManager.requestInputMode(InputMode.Keyboard) }
        composeTestRule.runOnIdle {
            assertEquals(
                "harness: keyboard input mode",
                InputMode.Keyboard,
                inputModeManager.inputMode
            )
        }
        button().requestFocus()
        composeTestRule.waitForIdle()
    }

    /** Ring-colour pixels outside the button but within outset + width + touch-target slack. */
    private fun ringPixels(themeId: String): Int {
        val bounds = button().fetchSemanticsNode().boundsInRoot
        val bandPx = with(composeTestRule.density) { BAND.toPx() }
        val image = composeTestRule.onRoot().captureToImage()
        return PixelProbe.countInBand(image, bounds, bandPx, ringColor(themeId))
    }

    @Test
    fun `no ring before focus`() {
        setButton("mycorrhizal")
        assertEquals(0, ringPixels("mycorrhizal"))
    }

    @Test
    fun `keyboard focus draws the focus ring colour around the button`() {
        setButton("mycorrhizal")
        keyboardFocus()
        val bounds = button().fetchSemanticsNode().boundsInRoot
        val pixels = ringPixels("mycorrhizal")
        // A ring at least 1px wide on all four sides has >= 2 * (w + h) pixels; require the
        // top and bottom edges' worth so stray matches cannot satisfy it.
        assertTrue(
            "expected ring pixels around ${bounds.width}px-wide button, found $pixels",
            pixels >= 2 * bounds.width.roundToInt()
        )
    }

    @Test
    fun `keyboard focus draws the ring on a clickable Text when focusRing comes first`() {
        composeTestRule.setContent {
            inputModeManager = LocalInputModeManager.current
            MycorrhizalTheme(themeId = "mycorrhizal") {
                Box(Modifier.background(MaterialTheme.colorScheme.background).padding(24.dp)) {
                    Text("Save", Modifier.focusRing().clickable {}.padding(16.dp))
                }
            }
        }
        assertEquals("no ring before focus", 0, ringPixels("mycorrhizal"))
        keyboardFocus()
        val width = button().fetchSemanticsNode().boundsInRoot.width.roundToInt()
        val pixels = ringPixels("mycorrhizal")
        assertTrue("expected a ring around the text, found $pixels", pixels >= 2 * width)
    }

    @Test
    fun `focusing a button inside a clickable card rings only the button`() {
        composeTestRule.setContent {
            inputModeManager = LocalInputModeManager.current
            MycorrhizalTheme(themeId = "mycorrhizal") {
                Box(Modifier.background(MaterialTheme.colorScheme.background).padding(24.dp)) {
                    Box(Modifier.testTag(TARGET).focusRing().clickable {}.padding(24.dp)) {
                        Button(onClick = {}, modifier = Modifier.focusRing()) { Text("Save") }
                    }
                }
            }
        }
        keyboardFocus()
        val card = composeTestRule.onNodeWithTag(TARGET).fetchSemanticsNode().boundsInRoot
        val bandPx = with(composeTestRule.density) { BAND.toPx() }
        val image = composeTestRule.onRoot().captureToImage()
        assertTrue("the button has its ring", ringPixels("mycorrhizal") > 0)
        assertEquals(
            "the card around it has none",
            0,
            PixelProbe.countInBand(image, card, bandPx, ringColor("mycorrhizal"))
        )
    }

    /** Ring pixels in a [BAND] outside each side of the target, and just inside its top edge. */
    private fun placedRing(placement: FocusRingPlacement): Map<String, Boolean> {
        composeTestRule.setContent {
            inputModeManager = LocalInputModeManager.current
            MycorrhizalTheme(themeId = "mycorrhizal") {
                Box(Modifier.background(MaterialTheme.colorScheme.background).padding(24.dp)) {
                    Text("Save", Modifier.focusRing(placement = placement).clickable {}.size(96.dp))
                }
            }
        }
        keyboardFocus()
        val b = button().fetchSemanticsNode().boundsInRoot
        val map = composeTestRule.onRoot().captureToImage().toPixelMap()
        fun ringAt(dx: Int, dy: Int, distance: Int): Boolean {
            val x = (if (dx < 0) b.left else b.right - 1).toInt() + dx * distance
            val y = (if (dy < 0) b.top else b.bottom - 1).toInt() + dy * distance
            return PixelProbe.matches(
                map[if (dx == 0) b.center.x.toInt() else x, if (dy == 0) b.center.y.toInt() else y],
                ringColor("mycorrhizal")
            )
        }
        // xxhdpi: the outside band is 6..12px out, the inside one 0..6px in; sample the middles.
        return mapOf(
            "left out" to ringAt(-1, 0, 9),
            "right out" to ringAt(1, 0, 9),
            "top out" to ringAt(0, -1, 9),
            "bottom out" to ringAt(0, 1, 9),
            "left in" to ringAt(-1, 0, -3),
            "right in" to ringAt(1, 0, -3),
            "top in" to ringAt(0, -1, -3),
            "bottom in" to ringAt(0, 1, -3)
        )
    }

    private fun Map<String, Boolean>.drawn() = filterValues { it }.keys

    @Test
    fun `the default placement draws outside the element`() = assertEquals(
        setOf("left out", "right out", "top out", "bottom out"),
        placedRing(FocusRingPlacement.Outside).drawn()
    )

    @Test
    fun `the inside placement stays within the element`() = assertEquals(
        setOf("left in", "right in", "top in", "bottom in"),
        placedRing(FocusRingPlacement.Inside).drawn()
    )

    @Test
    fun `the row placement is outside at the sides and inside at the top and bottom`() =
        assertEquals(
            setOf("left out", "right out", "top in", "bottom in"),
            placedRing(FocusRingPlacement.Row).drawn()
        )

    @Test
    fun `a focused element redraws its ring when the placement changes`() {
        var placement by mutableStateOf(FocusRingPlacement.Inside)
        composeTestRule.setContent {
            inputModeManager = LocalInputModeManager.current
            MycorrhizalTheme(themeId = "mycorrhizal") {
                Box(Modifier.background(MaterialTheme.colorScheme.background).padding(24.dp)) {
                    Text("Save", Modifier.focusRing(placement = placement).clickable {}.size(96.dp))
                }
            }
        }
        keyboardFocus()
        assertEquals("inside: nothing around it", 0, ringPixels("mycorrhizal"))
        composeTestRule.runOnIdle { placement = FocusRingPlacement.Outside }
        assertTrue("outside: a ring around it", ringPixels("mycorrhizal") > 0)
    }

    @Test
    fun `programmatic focus in touch mode draws no ring`() {
        // ScreenTitle and error fields move focus in code on touch devices; that is not
        // keyboard navigation and must not draw a ring. A focusable() box accepts focus in
        // touch mode (a clickable Button does not), so the keyboard-mode check is what's tested.
        val requester = FocusRequester()
        var focused = false
        composeTestRule.setContent {
            inputModeManager = LocalInputModeManager.current
            MycorrhizalTheme(themeId = "mycorrhizal") {
                Box(Modifier.background(MaterialTheme.colorScheme.background).padding(24.dp)) {
                    Box(
                        Modifier
                            .size(80.dp, 40.dp)
                            .testTag(TARGET)
                            .focusRing()
                            .focusRequester(requester)
                            .onFocusChanged { focused = it.isFocused }
                            .focusable()
                    )
                }
            }
        }
        composeTestRule.runOnIdle {
            assertEquals("harness: touch input mode", InputMode.Touch, inputModeManager.inputMode)
            requester.requestFocus()
        }
        composeTestRule.runOnIdle { assertTrue("harness: target focused", focused) }
        val bounds = composeTestRule.onNodeWithTag(TARGET).fetchSemanticsNode().boundsInRoot
        val bandPx = with(composeTestRule.density) { BAND.toPx() }
        val image = composeTestRule.onRoot().captureToImage()
        assertEquals(0, PixelProbe.countInBand(image, bounds, bandPx, ringColor("mycorrhizal")))
    }

    /** Length of the ring's horizontal run left of the button, at its vertical centre. */
    private fun ringRunLeftOfButton(themeId: String): Int {
        val bounds = button().fetchSemanticsNode().boundsInRoot
        val map = composeTestRule.onRoot().captureToImage().toPixelMap()
        val searchPx = with(composeTestRule.density) { BAND.toPx() }.roundToInt()
        return PixelProbe.runLength(
            map,
            startX = bounds.left.toInt() - 1,
            y = bounds.center.y.roundToInt(),
            step = -1,
            searchPx = searchPx,
            color = ringColor(themeId)
        )
    }

    private fun assertRingWidth(themeId: String) {
        setButton(themeId)
        keyboardFocus()
        val run = ringRunLeftOfButton(themeId)
        val expected = with(composeTestRule.density) {
            GeneratedThemes.getValue(themeId).focusRingWidth.dp.toPx()
        }.roundToInt()
        assertTrue(
            "$themeId ring run $run px, expected $expected +/- 1",
            run in (expected - 1)..(expected + 1)
        )
    }

    @Test
    fun `mycorrhizal ring is its 2dp focusRingWidth`() = assertRingWidth("mycorrhizal")

    @Test
    fun `high-contrast ring is its 3dp focusRingWidth`() = assertRingWidth("high-contrast")

    private companion object {
        /** 2dp outset + up to 3dp width + 4dp touch-target slack (48dp target, 40dp button) + 1dp. */
        val BAND = 10.dp
        const val TARGET = "target"
    }
}
