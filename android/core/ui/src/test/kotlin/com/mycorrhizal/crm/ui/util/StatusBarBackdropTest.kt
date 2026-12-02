package com.mycorrhizal.crm.ui.util

import androidx.compose.ui.graphics.Color
import com.mycorrhizal.crm.ui.theme.brandBarColorsFor
import com.mycorrhizal.crm.ui.theme.themeColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #3114: what sits behind the status bar on the contact detail screen depends on the API level.
 * API 35+ is edge-to-edge and `Window.statusBarColor` does nothing, so it is the screen's own
 * top bar: transparent over the page surface while the header is expanded, the brand colour once
 * collapsed. API 34 and below paint the window's brand strip in both states. The icon tone must
 * follow that colour, never the theme mode.
 */
class StatusBarBackdropTest {

    private fun surface(theme: String, dark: Boolean): Color = themeColors(
        theme,
        dark
    ).backgroundDefault

    private val themes = listOf("mycorrhizal", "professional", "high-contrast")

    @Test
    fun `edge to edge backdrop is the page surface while expanded and the brand colour when collapsed`() {
        for (theme in themes) {
            for (dark in listOf(false, true)) {
                val s = surface(theme, dark)
                val brand = brandBarColorsFor(theme).container
                assertEquals("$theme dark=$dark expanded", s, statusBarBackdrop(35, true, s, brand))
                assertEquals(
                    "$theme dark=$dark expanded api37",
                    s,
                    statusBarBackdrop(37, true, s, brand)
                )
                assertEquals(
                    "$theme dark=$dark collapsed",
                    brand,
                    statusBarBackdrop(35, false, s, brand)
                )
            }
        }
    }

    @Test
    fun `before edge to edge the brand strip is behind the bar in both states`() {
        for (theme in themes) {
            for (dark in listOf(false, true)) {
                val s = surface(theme, dark)
                val brand = brandBarColorsFor(theme).container
                for (api in listOf(26, 33, 34)) {
                    assertEquals(brand, statusBarBackdrop(api, true, s, brand))
                    assertEquals(brand, statusBarBackdrop(api, false, s, brand))
                }
            }
        }
    }

    @Test
    fun `expanded light mode on API 35 plus gets dark icons over the light page surface`() {
        for (theme in listOf("mycorrhizal", "professional")) {
            val s = surface(theme, dark = false)
            val brand = brandBarColorsFor(theme).container
            assertTrue(theme, systemBarNeedsDarkIcons(statusBarBackdrop(37, true, s, brand)))
            // The same state on API 33 sits on the dark-green brand strip: light icons.
            assertFalse(theme, systemBarNeedsDarkIcons(statusBarBackdrop(33, true, s, brand)))
        }
    }

    @Test
    fun `expanded dark mode gets light icons over the dark page surface on every API`() {
        for (theme in listOf("mycorrhizal", "professional")) {
            val s = surface(theme, dark = true)
            val brand = brandBarColorsFor(theme).container
            for (api in listOf(33, 35, 37)) {
                assertFalse(
                    "$theme api=$api",
                    systemBarNeedsDarkIcons(statusBarBackdrop(api, true, s, brand))
                )
            }
        }
    }
}
